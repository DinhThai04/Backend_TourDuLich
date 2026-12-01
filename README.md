# SGU Tour — Backend

[![Java](https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.2%20%2F%203.5-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Architecture](https://img.shields.io/badge/Architecture-5%20Microservices%20%2B%201%20MySQL%208.4-0A66C2)](#kiến-trúc-5-service)
[![Docker Compose](https://img.shields.io/badge/Docker-Compose%20(%3C%206%20GB%20RAM)-2496ED?logo=docker&logoColor=white)](docker-compose.yml)

## Giới thiệu

SGU Tour là hệ thống đặt tour du lịch tại Việt Nam, cung cấp trọn vẹn nghiệp vụ từ quản lý danh mục, tìm kiếm, giữ chỗ có thời hạn, thanh toán trực tuyến (VNPay / MoMo), phát hành hóa đơn, dời lịch / hoàn tiền, thông báo email & realtime đến báo cáo vận hành và trợ lý AI.

Hệ thống vận hành trên kiến trúc **5 Microservices theo Bounded Context (DDD) + 1 MySQL 8.4 (3 schema & 3 user cô lập)** kết hợp **Redis**, **RabbitMQ (Management UI + Prometheus)** và **Observability 3 trụ cột** (**Prometheus + Grafana**, **Zipkin**, **Loki + Promtail**) trong **1 stack Docker Compose duy nhất (< 6 GB RAM)** — không cần Elasticsearch và không cần n8n.

### Năng lực cốt lõi

- **Cô lập dữ liệu (Logical Database-per-Service):** 1 container MySQL 8.4 chứa 3 schema độc lập (`sgu_auth`, `sgu_catalog`, `sgu_order`) với 3 tài khoản least-privilege (`sgu_auth_user`, `sgu_catalog_user`, `sgu_order_user`), tuyệt đối 0 cross-schema SQL.
- **High Availability (HA) thực tế:** `catalog-service` chạy **2 replica** (`deploy.replicas: 2`) với ShedLock trên Redis và load balancing qua Docker DNS + `api_gateway` (demo Zero-Downtime bằng cách dừng 1 replica).
- **Bảo mật Fail-Closed:** JWT HS256/HS512 đồng bộ, kiểm tra phiên/thu hồi token qua `/internal/auth/sessions/validate`, toàn bộ `/internal/**` được bảo vệ bởi `X-Internal-*-Key`.
- **Event-Driven & Distributed Lock:** RabbitMQ cho sự kiện xuyên service + DLQ; Redis cho cache, rate-limit và ShedLock (`@Scheduled` thay thế hoàn toàn n8n cron); tìm kiếm dùng MySQL `FULLTEXT` + Redis (thay Elasticsearch).
- **Full Observability:** Mọi service đều expose `/actuator/health` & `/actuator/prometheus` và gắn `traceId`/`spanId` (Micrometer Tracing + Brave/Zipkin), đồng bộ xuyên suốt giữa Grafana, Prometheus, Loki và Zipkin.

---

## Kiến trúc 5 Service

```text
                       ┌─────────────────────────────┐
                       │   Frontend (React + Nginx)  │  (:80)
                       └──────────────┬──────────────┘
                                      │ HTTP / WS
                                      ▼
                       ┌─────────────────────────────┐
                       │     api_gateway (:8888)     │ ◄── Redis (:6379)
                       └──────────────┬──────────────┘
        ┌──────────────────┬──────────┴──────────┬──────────────────┐
        ▼                  ▼                     ▼                  ▼
┌───────────────┐  ┌──────────────────┐  ┌──────────────────┐  ┌───────────────┐
│ auth-service  │  │ catalog-service  │  │  order-service   │  │  ai-service   │
│ :8080 / :8099 │  │  :8082 (×2 HA)   │  │      :8081       │  │     :8091     │
│   sgu_auth    │  │   sgu_catalog    │  │    sgu_order     │  │  (Stateless)  │
└───────┬───────┘  └────────┬─────────┘  └────────┬─────────┘  └───────────────┘
        │                   │                     │
        └───────────────────┴──────────┬──────────┘
                                       ▼
          ┌────────────────────────────────────────────────────────┐
          │  MySQL 8.4 (3 schemas) · RabbitMQ (:5672/:15672)       │
          │  Observability: Prometheus · Grafana · Zipkin · Loki   │
          └────────────────────────────────────────────────────────┘
```

---

## Danh sách Services, Cổng & Tài nguyên (< 6 GB RAM)

### 5 Microservices hợp nhất

| Module | Service Compose | Cổng nội bộ / Host | Database / User | Memory Limit | Chức năng chính |
|---|---|---|---|---|---|
| `api_gateway` | `api_gateway` *(alias `api-gateway`)* | `8888` (`:8888`) | *(Redis)* | `384 MB` | Định tuyến `/api/v1/**`, rate limiting, auth introspection cache |
| `auth_service` | `auth-service` | `8080` `/auth`, `8099` (`127.0.0.1:8099`) | `sgu_auth` / `sgu_auth_user` | `512 MB` | Tài khoản, JWT, Google OAuth, RBAC, đánh giá, Socket.IO |
| `catalog_service` | `catalog-service` (**×2 replicas**) | `8082` *(internal DNS LB)* | `sgu_catalog` / `sgu_catalog_user` | `2 × 576 MB` | Gộp Tour, Pricing, File (Cloudinary), Search (MySQL FULLTEXT + Redis) |
| `order_service` | `order-service` | `8081` *(internal)* | `sgu_order` / `sgu_order_user` | `704 MB` | Gộp Booking, Payment (VNPay/MoMo), Invoice, Notification (SMTP + ShedLock), Reporting/Audit |
| `ai_service` | `ai-service` | `8091` `/ai` *(internal)* | *(Stateless)* | `448 MB` | Trợ lý AI tư vấn tour và tra cứu booking (Spring AI + Groq) |

### Hạ tầng & Observability

| Thành phần | Image | Cổng Host (mặc định) | Memory Limit | Vai trò |
|---|---|---|---|---|
| `frontend` | `sgu-tour/frontend` (Nginx) | `http://localhost` (`:80`) | `64 MB` | Giao diện React + reverse proxy `/api` & `/socket.io` |
| `mysql` | `mysql:8.4` | `127.0.0.1:3307` | `896 MB` | 1 instance chứa 3 schema (`--innodb-buffer-pool-size=512M`) |
| `redis` | `redis:7.2-alpine` | `127.0.0.1:6379` | `256 MB` | Cache, Rate Limit, ShedLock (`--maxmemory 128mb`) |
| `rabbitmq` | `rabbitmq:3.13-management-alpine` | `127.0.0.1:5672`, UI `http://127.0.0.1:15672` | `384 MB` | Event-Driven xuyên service, DLQ, Management UI & metrics |
| `grafana` | `grafana/grafana:11.2.2` | `http://127.0.0.1:3000` | `256 MB` | Dashboard tổng quan SGU Tour (auto-provisioned Prometheus, Loki, Zipkin) |
| `prometheus` | `prom/prometheus:v2.54.1` | `http://127.0.0.1:9090` | `192 MB` | Thu thập metrics `/actuator/prometheus` của 5 service + RabbitMQ |
| `zipkin` | `openzipkin/zipkin-slim:3.4` | `http://127.0.0.1:9411` | `256 MB` | Distributed tracing xuyên suốt Gateway → Auth / Catalog / Order / AI |
| `loki` + `promtail` | `grafana/loki` & `promtail:3.1.1` | `http://127.0.0.1:3100` | `192 + 128 MB` | Thu thập log Docker theo nhãn `service` & `traceId` |

> Tổng giới hạn container toàn stack: **~5.69 GB** (RAM thực tế RSS **~4.8 – 5.3 GB**, vận hành ổn định trên VPS 8 GB RAM).

---

## Khởi chạy nhanh (Docker Compose)

### 1. Chuẩn bị mã nguồn

Clone cả 2 repository ngang cấp nhau:

```text
Project/
├── Backend_TourDuLich/
└── Frontend_TourDuLich/
```

### 2. Cấu hình biến môi trường

```bash
cd Backend_TourDuLich
cp .env.example .env
# Mở .env và thay toàn bộ các giá trị CHANGE_ME_* bằng chuỗi ngẫu nhiên:
#   openssl rand -hex 32   (tối thiểu 64 byte cho JWT_SIGNER_KEY)
```

> **Lưu ý bảo mật:** Tuyệt đối không commit file `.env`.

### 3. Khởi chạy toàn bộ stack

```bash
docker compose up -d --build
docker compose ps
```

Kiểm tra tài nguyên RAM thực tế:

```bash
docker stats --no-stream
```

### 4. Địa chỉ truy cập

- **Website:** `http://localhost`
- **API Gateway:** `http://localhost:8888/api/v1`
- **Grafana (Metrics + Logs + Traces):** `http://127.0.0.1:3000` (user/pass trong `.env`)
- **Prometheus:** `http://127.0.0.1:9090`
- **Zipkin Tracing:** `http://127.0.0.1:9411`
- **RabbitMQ Management UI:** `http://127.0.0.1:15672` (`sgu_app` / `RABBITMQ_PASSWORD`)
- **MySQL 8.4 (Host):** `127.0.0.1:3307` (`sgu_auth`, `sgu_catalog`, `sgu_order`)

### 5. Demo High Availability (Zero-Downtime)

```bash
# Dừng 1 trong 2 replica của catalog-service — website và API tìm kiếm/xem tour vẫn hoạt động bình thường
docker stop sgu-tour-catalog-service-2
# Khởi động lại replica
docker start sgu-tour-catalog-service-2
```

### 6. Dừng hệ thống

```bash
docker compose down      # giữ lại dữ liệu MySQL/Grafana/Prometheus
docker compose down -v   # xóa toàn bộ volume (khởi tạo lại seed từ đầu)
```

---

## Tài khoản trình diễn

Các tài khoản sau được tạo sẵn trong `data_seed/consolidated/01_sgu_auth.sql`:

| Vai trò | Email | Mật khẩu |
|---|---|---|
| Admin | `admin@example.com` | `admin123` |
| Khách hàng | `user1@gmail.com` | `user12345` |

### Dữ liệu demo Module Hướng dẫn viên (HDV) & Điều hành (`seed-hdv-demo.sql`)

Chạy script idempotent để nạp 3 HDV (thẻ hợp lệ, thẻ sắp hết hạn 20 ngày, nghỉ phép `ON_LEAVE`), 1 Điều hành viên và 6 lịch khởi hành mẫu (`SCHEDULED`, `BOARDING`, `IN_PROGRESS`, `AWAITING_CLOSEOUT`, `COMPLETED`, `DECLINED`):

```bash
docker exec -i sgu-tour-mysql mysql -u root -p"$MYSQL_ROOT_PASSWORD" < data_seed/seed-hdv-demo.sql
```

| Vai trò | Email | Mật khẩu | Ghi chú kịch bản |
|---|---|---|---|
| Điều hành viên | `dieu.hanh@sgu-tour.example` | `user12345` | Có 4 quyền vận hành (`GUIDES_READ`, `GUIDES_MANAGE`, `DEPARTURES_OPERATE`, `TRIP_REPORTS_REVIEW`), không có quyền tài chính/RBAC |
| Hướng dẫn viên (`HDV-0001`) | `hdv.an@sgu-tour.example` | `user12345` | `ACTIVE`, thẻ quốc tế còn hạn 365 ngày; phụ trách chuyến `BOARDING`, `IN_PROGRESS`, `COMPLETED` |
| Hướng dẫn viên (`HDV-0002`) | `hdv.binh@sgu-tour.example` | `user12345` | `ACTIVE`, thẻ nội địa sắp hết hạn (20 ngày); có 1 chuyến `AWAITING_CLOSEOUT` (`SUBMITTED`) và 1 chuyến `DECLINED` |
| Hướng dẫn viên (`HDV-0003`) | `hdv.chi@sgu-tour.example` | `user12345` | `ON_LEAVE` kèm khoảng lịch bận 7 ngày |

---

## Module Hướng dẫn viên (HDV) & Điều hành chuyến

### 1. Sơ đồ trạng thái vận hành chuyến & phân công HDV

```mermaid
stateDiagram-v2
    [*] --> DRAFT
    DRAFT --> OPEN : Mở bán (đủ điểm đón)
    OPEN --> SCHEDULED : Trước giờ đi > 90p
    SCHEDULED --> BOARDING : Trong [T-90p, T)
    BOARDING --> OVERDUE_UNCONFIRMED : Quá giờ đi chưa xác nhận
    BOARDING --> IN_PROGRESS : POST confirm-departure
    OVERDUE_UNCONFIRMED --> IN_PROGRESS : POST confirm-departure (kèm lý do)
    IN_PROGRESS --> AWAITING_CLOSEOUT : Quá giờ về
    AWAITING_CLOSEOUT --> COMPLETED : Admin/Điều hành chốt chuyến
```

```mermaid
stateDiagram-v2
    [*] --> ASSIGNED : Điều hành phân công HDV
    ASSIGNED --> ACKNOWLEDGED : HDV xác nhận nhận lịch
    ASSIGNED --> DECLINED : HDV từ chối (bắt buộc lý do)
    DECLINED --> ASSIGNED : Điều hành phân công HDV khác
```

### 2. Ma trận phân quyền RBAC (HDV & Điều hành)

| Vai trò | `GUIDES_READ` | `GUIDES_MANAGE` | `DEPARTURES_OPERATE` | `TRIP_REPORTS_REVIEW` | `TOUR_GUIDE_OPERATE` | Tài chính / RBAC |
|---|:---:|:---:|:---:|:---:|:---:|:---:|
| `admin` (`SGU_SUPER_ADMIN`) | Có | Có | Có | Có | Có | Toàn quyền |
| `Điều hành viên` | Có | Có | Có | Có | Không | Không |
| `Hướng dẫn viên` | Không | Không | Không | Không | Có (chỉ chuyến được gán) | Không |
| `Khách Hàng` | Không | Không | Không | Không | Không | Không |

### 3. Danh sách API mới của Module HDV & Điều hành

| Gateway Path | Method | Service đích | Quyền yêu cầu |
|---|---|---|---|
| `/api/v1/auth/users/tour-guides` | `GET` / `POST` | `auth-service:8080` | `GUIDES_READ` / `GUIDES_MANAGE` |
| `/api/v1/auth/users/tour-guides/{userId}` & `/status` | `GET` / `PUT` / `PATCH` | `auth-service:8080` | `GUIDES_READ` / `GUIDES_MANAGE` |
| `/api/v1/auth/users/tour-guides/me` & `/me/unavailability/**` | `GET` / `PUT` / `POST` / `DELETE` | `auth-service:8080` | `TOUR_GUIDE_OPERATE` |
| `/api/v1/operations/departures/assigned/summary` | `GET` | `order-service:8081` | `TOUR_GUIDE_OPERATE` |
| `/api/v1/operations/departures/{id}/manifest/guide/acknowledge` & `/decline` | `POST` | `order-service:8081` | HDV được gán |
| `/api/v1/operations/guides/schedule` & `/stats` | `GET` | `order-service:8081` | `DEPARTURES_OPERATE` / `GUIDES_READ` |
| `/api/v1/operations/departures/{id}/manifest/incidents` & `/{incidentId}` | `GET` / `POST` / `PATCH` | `order-service:8081` | HDV được gán / `DEPARTURES_OPERATE` |
| `/api/v1/operations/departures/{id}/manifest/qr-resolve` | `POST` | `order-service:8081` | HDV được gán / `DEPARTURES_OPERATE` |
| `/api/v1/operations/departures/{id}/manifest/passengers/batch` | `PUT` | `order-service:8081` | HDV được gán / `DEPARTURES_OPERATE` |
| `/api/v1/operations/departures/{id}/manifest/export?format=csv` | `GET` | `order-service:8081` | HDV được gán / `DEPARTURES_OPERATE` |
| `/api/v1/booking/notifications/**` | `GET` / `POST` | `order-service:8081` | Người dùng đăng nhập |
| `/api/v1/booking/bookings/{id}/ticket-token` | `GET` | `order-service:8081` | Chủ booking (`CONFIRMED`) |

---

## Kiểm thử & CI

Root `pom.xml` là Maven multi-module aggregator cho cả 5 service hợp nhất (`api_gateway`, `auth_service`, `catalog_service`, `order_service`, `ai_service`).

```bash
# Chạy toàn bộ unit & integration tests của 5 service bằng 1 lệnh duy nhất
mvn -B test

# Hoặc chạy qua Docker Maven (không cần cài JDK/Maven trên máy host)
docker run --rm -v "$PWD:/workspace" -w /workspace maven:3.9-eclipse-temurin-21-alpine mvn -B test

# Chạy riêng 1 module
mvn -B -pl order_service test

# Kiểm tra cú pháp Docker Compose (không khởi động container)
docker compose --env-file .env.example config -q
```

CI tại [backend-ci.yml](.github/workflows/backend-ci.yml) tự động chạy `mvn -B test`, đóng gói boot JAR, kiểm tra `docker compose config`, và xác minh khởi tạo sạch 3 schema + phân quyền least-privilege trên MySQL 8.4.

---

## Tài liệu tham khảo

- [Cấu hình cục bộ](.local/README.md)
- [Hướng dẫn stack kiểm thử hợp nhất](docs/CONSOLIDATED.md)
- [Kiến trúc và cấu hình hệ thống](docs/PROJECT.md)
- [Docker và dữ liệu](docs/DOCKER.md)
- [Schema và dữ liệu mẫu](data_seed/README.md)
- [AI service](ai_service/README.md)
