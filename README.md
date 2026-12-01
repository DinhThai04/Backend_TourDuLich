# SGU Tour — Backend

[![Java](https://img.shields.io/badge/Java-21%20LTS-ED8B00?logo=openjdk&logoColor=white)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5.16-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Spring Cloud](https://img.shields.io/badge/Spring%20Cloud-2025.0.3-6DB33F?logo=spring&logoColor=white)](https://spring.io/projects/spring-cloud)
[![MySQL](https://img.shields.io/badge/MySQL-8.4-4479A1?logo=mysql&logoColor=white)](https://www.mysql.com/)
[![Docker Compose](https://img.shields.io/badge/Docker-Compose-2496ED?logo=docker&logoColor=white)](docker-compose.yml)

**SGU Tour** là nền tảng đặt tour du lịch và điều hành chuyến đi tại Việt Nam, xây dựng theo kiến trúc **Microservices (DDD Bounded Context)** với Java 21 và Spring Boot 3.5. Hệ thống hỗ trợ trọn vẹn vòng đời nghiệp vụ cho 4 nhóm người dùng (**Khách hàng**, **Hướng dẫn viên**, **Điều hành viên**, **Quản trị viên**): tìm kiếm & giữ chỗ thời gian thực, thanh toán trực tuyến VNPay/MoMo, phát hành hóa đơn & email tự động, vận hành thực địa (điểm danh QR, tiến độ, sự cố, báo cáo), và trợ lý AI tư vấn tour.

---

## Điểm nổi bật về kiến trúc & kỹ thuật

- **5 Microservices tinh gọn theo Bounded Context:** Tách bạch rõ ràng trách nhiệm giữa `api_gateway`, `auth_service`, `catalog_service`, `order_service` và `ai_service`, quản lý tập trung qua Maven multi-module (`pom.xml`).
- **Logical Database-per-Service (MySQL 8.4):** 3 schema độc lập (`sgu_auth`, `sgu_catalog`, `sgu_order`) với 3 tài khoản phân quyền tối thiểu (*least-privilege*), đảm bảo không truy vấn chéo giữa các domain.
- **High Availability & Distributed Locking:** `catalog-service` vận hành chế độ đa bản sao (**2 replicas**) cân bằng tải qua Docker DNS & API Gateway; các tác vụ nền (`@Scheduled`) đồng bộ hóa bằng **ShedLock (Redis)**.
- **Bảo mật phiên hiện đại & Fail-Closed:** Xác thực JWT kết hợp **Refresh Token lưu trong `HttpOnly; SameSite=Lax` Cookie** (chống đọc token từ XSS), cơ chế xoay vòng phiên (`sessionEpoch`), phân quyền RBAC chi tiết và chống IDOR cho phân hệ HDV.
- **Event-Driven & Transactional Outbox:** Sử dụng **RabbitMQ** (kèm Outbox Pattern và DLQ) cho xử lý hóa đơn, thông báo email SMTP và nhật ký kiểm toán bất đồng bộ.
- **Observability 3 trụ cột:** Tích hợp đầy đủ **Metrics** (Prometheus + Grafana), **Distributed Tracing** (Micrometer Brave + Zipkin) và **Centralized Logging** (Loki + Promtail với structured metadata `traceId`).

---

## Kiến trúc hệ thống

```mermaid
flowchart LR
    FE["Frontend SPA\nReact + Nginx (:80)"] --> GW["API Gateway\nSpring Cloud Gateway (:8888)"]
    GW --> AUTH["auth-service\n:8080 / :8099 (Socket.IO)"]
    GW --> CAT["catalog-service ×2 HA\n:8082"]
    GW --> ORD["order-service\n:8081"]
    GW --> AI["ai-service\n:8091 (Stateless)"]

    AUTH --> DB_AUTH[("sgu_auth")]
    CAT --> DB_CAT[("sgu_catalog")]
    ORD --> DB_ORD[("sgu_order")]
    CAT & ORD --> INFRA["Redis · RabbitMQ"]
    GW & AUTH & CAT & ORD & AI -.-> OBS["Observability\nPrometheus · Grafana · Zipkin · Loki"]
```

### Danh sách Microservices

| Module | Cổng nội bộ | Cơ sở dữ liệu | Trách nhiệm chính |
|---|---|---|---|
| `api_gateway` | `8888` *(Actuator `:8889`)* | — | Định tuyến `/api/v1/**`, CORS, rate limiting, xác thực JWT & introspection cache |
| `auth_service` | `8080` `/auth`, `8099` (WS) | `sgu_auth` (`sgu_auth_user`) | Xác thực JWT + `HttpOnly` Cookie, Google OAuth, RBAC, hồ sơ HDV, đánh giá, Socket.IO |
| `catalog_service` | `8082` *(×2 replicas HA)* | `sgu_catalog` (`sgu_catalog_user`) | Quản lý tour, lịch trình, lịch khởi hành, bảng giá, hình ảnh (Cloudinary), tìm kiếm FULLTEXT + Redis |
| `order_service` | `8081` | `sgu_order` (`sgu_order_user`) | Đặt tour & giữ chỗ, thanh toán VNPay/MoMo, hóa đơn, vận hành chuyến/HDV, gửi email SMTP, báo cáo & audit |
| `ai_service` | `8091` `/ai` | *(Stateless)* | Trợ lý AI tư vấn tour, tra cứu chính sách & hỗ trợ đơn đặt chỗ (Spring AI + Groq) |

### Hạ tầng & Giám sát

| Thành phần | Công nghệ | Cổng mặc định | Vai trò |
|---|---|---|---|
| **Cơ sở dữ liệu** | MySQL 8.4 | `127.0.0.1:3307` | Lưu trữ 3 schema độc lập (`sgu_auth`, `sgu_catalog`, `sgu_order`) |
| **Cache & Lock** | Redis 7.2 | `127.0.0.1:6379` | Cache danh mục, khóa phân tán ShedLock |
| **Message Broker** | RabbitMQ 3.13 | `127.0.0.1:5672` / UI `:15672` | Giao tiếp sự kiện bất đồng bộ, Outbox & DLQ |
| **Metrics & Dashboard** | Prometheus + Grafana 11 | `127.0.0.1:9090` / `:3000` | Giám sát sức khỏe 5 service, JVM, HikariCP, RabbitMQ |
| **Tracing & Logs** | Zipkin + Loki + Promtail | `127.0.0.1:9411` / `:3100` | Truy vết phân tán và tập trung log gắn `traceId` |

---

## Khởi chạy nhanh

### Yêu cầu hệ thống
- **Docker Engine 24+** và **Docker Compose v2** (khuyến nghị máy có **≥ 6 GB RAM** trống khi chạy toàn bộ stack kèm Observability).
- *(Tùy chọn khi build cục bộ)* **JDK 21** và **Maven 3.9+**.

### 1. Chuẩn bị mã nguồn & cấu hình

Đặt 2 repository ngang cấp nhau:

```text
Project/
├── Backend_TourDuLich/
└── Frontend_TourDuLich/
```

Sao chép tệp biến môi trường mẫu và cập nhật các khóa bí mật:

```bash
cd Backend_TourDuLich
cp .env.example .env
# Thay thế các giá trị CHANGE_ME_* (khuyến nghị tạo khóa bằng: openssl rand -hex 32)
```

> **Bảo mật:** Không bao giờ commit tệp `.env` lên Git.

### 2. Khởi chạy toàn bộ hệ thống

```bash
docker compose up -d --build
docker compose ps
```

### 3. Địa chỉ truy cập

| Dịch vụ | Địa chỉ |
|---|---|
| **Website (Frontend)** | `http://localhost` |
| **API Gateway** | `http://localhost:8888/api/v1` |
| **Grafana Dashboard** | `http://127.0.0.1:3000` |
| **Prometheus** | `http://127.0.0.1:9090` |
| **Zipkin Tracing** | `http://127.0.0.1:9411` |
| **RabbitMQ Management** | `http://127.0.0.1:15672` |

### 4. Khởi tạo / Nạp lại CSDL (1 bước)

Hệ thống tự nạp dữ liệu khi khởi động MySQL lần đầu. Khi cần import thủ công hoặc reset sạch dữ liệu mẫu trên Docker/MySQL cục bộ, sử dụng script tự động trong `data_seed/`:

```bash
# Linux / macOS
./data_seed/import-db.sh --mode docker --source combined --reset

# Windows (PowerShell)
.\data_seed\import-db.ps1 -Mode docker -Source combined -Reset
```

Chi tiết schema, sơ đồ ERD và hướng dẫn import từng bước xem tại [data_seed/DATABASE.md](data_seed/DATABASE.md).

---

## Tài khoản trình diễn

Các tài khoản mẫu được tích hợp sẵn trong dữ liệu khởi tạo (`01_sgu_auth.sql` / `sgu_tour_all.sql`):

| Vai trò | Email | Mật khẩu | Ghi chú |
|---|---|---|---|
| **Quản trị viên (Admin)** | `admin@example.com` | `admin123` | Toàn quyền quản trị, tài chính & nhật ký hệ thống |
| **Điều hành viên** | `dieu.hanh@sgu-tour.example` | `user12345` | Vận hành chuyến, phân công HDV, duyệt báo cáo |
| **Hướng dẫn viên (`HDV-0001`)** | `hdv.an@sgu-tour.example` | `user12345` | Trạng thái `ACTIVE`, phụ trách các chuyến mẫu |
| **Hướng dẫn viên (`HDV-0002`)** | `hdv.binh@sgu-tour.example` | `user12345` | Trạng thái `ACTIVE`, thẻ hành nghề sắp hết hạn |
| **Hướng dẫn viên (`HDV-0003`)** | `hdv.chi@sgu-tour.example` | `user12345` | Trạng thái `ON_LEAVE` (kiểm chứng chặn phân công) |
| **Khách hàng** | `user1@gmail.com` | `user12345` | Đã có sẵn đơn đặt chỗ và hóa đơn mẫu |

---

## Kiểm thử & CI

Root `pom.xml` điều phối build và kiểm thử toàn bộ 5 module trong một lệnh:

```bash
# Chạy toàn bộ unit & integration tests (5 modules)
mvn -B test

# Chạy riêng một service
mvn -B -pl order_service test

# Kiểm tra cú pháp Docker Compose với .env.example
docker compose --env-file .env.example config -q
```

Workflow [backend-ci.yml](.github/workflows/backend-ci.yml) tự động chạy trên mọi push/PR với 4 job: build & test 5 module, đóng gói boot JAR, xác thực `docker-compose.yml` và kiểm chứng khởi tạo sạch 3 schema cùng cô lập quyền trên MySQL 8.4.

---

## Tài liệu kỹ thuật

- **Cơ sở dữ liệu, ERD & Hướng dẫn Import:** [data_seed/DATABASE.md](data_seed/DATABASE.md)
- **Module Hướng dẫn viên & Điều hành chuyến:** [docs/HDV-OPERATIONS.md](docs/HDV-OPERATIONS.md)
- **Trợ lý AI (`ai_service`):** [ai_service/README.md](ai_service/README.md)
- **Giao diện người dùng (Frontend):** [Frontend_TourDuLich](https://github.com/DinhThai04/Frontend_TourDuLich)
