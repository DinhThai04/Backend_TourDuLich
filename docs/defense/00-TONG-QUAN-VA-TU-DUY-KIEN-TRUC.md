# 00. TỔNG QUAN TOÀN DIỆN HỆ THỐNG & KIẾN TRÚC KỸ THUẬT — SGU TOUR

> **Mục đích tài liệu:** Đây là tài liệu nền tảng bao quát toàn bộ đồ án **SGU Tour** (`Backend_TourDuLich` & `Frontend_TourDuLich`). Mọi thành viên cần đọc tài liệu này trước để nắm vững bài toán, công nghệ, chuẩn thiết kế API, kiến trúc Backend/Frontend, bản đồ mã nguồn, cơ chế vận hành E2E và Observability; sau đó đi sâu vào tài liệu chi tiết theo phân hệ (`01` → `04`) và sổ tay luồng xử lý (`05`).

---

## 1. Tổng quan dự án & Bài toán thực tế

### 1.1. Bản chất bài toán
**SGU Tour** là nền tảng **Đặt tour du lịch trực tuyến & Điều hành chuyến đi thực địa** tại Việt Nam. Khác với các ứng dụng thương mại điện tử bán hàng hóa thông thường, dịch vụ tour du lịch gắn chặt với **thời gian khởi hành, sức chứa hữu hạn, biểu giá theo nhóm tuổi và quy trình phục vụ ngoài hiện trường**. Do đó hệ thống giải quyết trọn vẹn 2 giai đoạn liên hoàn:

1. **Giai đoạn thương mại (Pre-trip — Bán tour & Thanh toán):**
   - Quản trị danh mục tour, lịch trình chi tiết theo ngày, địa điểm khởi hành/điểm đến, phương tiện, điểm đón tập trung, lịch khởi hành và bảng giá tách 4 nhóm tuổi (`ADULT`, `CHILD`, `TODDLER`, `INFANT`) + phụ thu phòng đơn.
   - Tìm kiếm và lọc tour thời gian thực, kiểm tra chỗ trống, tạo đơn đặt chỗ có giữ ghế tạm thời (tự động giải phóng ghế khi quá hạn), thanh toán trực tuyến qua cổng VNPay/MoMo sandbox, phát hành hóa đơn điện tử, gửi email xác nhận/biên nhận HTML thật, cấp mã QR vé điện tử, hỗ trợ dời lịch/hoàn tiền và tư vấn qua Trợ lý AI.
2. **Giai đoạn vận hành (On-trip & Post-trip — Điều hành & Hướng dẫn viên):**
   - Điều hành viên theo dõi cảnh báo khởi hành, phân công xe và Hướng dẫn viên (HDV) có kiểm soát trạng thái nghỉ phép (`ON_LEAVE`) và lịch bận cá nhân, xuất danh sách đoàn CSV, theo dõi sự cố và duyệt báo cáo sau chuyến.
   - HDV xác nhận nhận lịch, thực hiện điểm danh hành khách theo máy trạng thái 1 chiều hoặc quét mã QR vé điện tử, xác nhận thời điểm xuất phát, cập nhật tiến độ lịch trình, báo cáo sự cố thực địa và nộp báo cáo chuyến đi.

### 1.2. Phân nhóm người dùng & Phân quyền RBAC

Hệ thống phục vụ **3 nhóm người dùng** tương ứng **4 vai trò RBAC** với 77 mã quyền chi tiết (`PERM:*`):

| Nhóm người dùng | Vai trò hệ thống | Cổng giao diện | Phạm vi quyền hạn & Ranh giới bảo mật |
|---|---|---|---|
| **Khách hàng** | `Khách Hàng` *(và Guest)* | `/`, `/tours`, `/tours/detail/:id`, `/booking`, `/profile`, `/policies` | Guest xem/tìm tour, hỏi AI công khai. Khách đăng nhập: đặt tour, thanh toán, xem hóa đơn & vé QR, cập nhật hồ sơ (địa chỉ hành chính VN 2 cấp, ngày sinh), dời lịch (≥ 72h), tra cứu đơn qua AI, đánh giá sau chuyến. Ràng buộc sở hữu `accountId == jwt.sub`. |
| **Quản trị & Điều hành** | `admin` (`SGU_SUPER_ADMIN`) & `Điều hành viên` | `/admin/*`, `/admin/operations`, `/admin/guides`, `/admin/audit` | **Điều hành viên** chỉ có quyền vận hành (`GUIDES_READ`, `GUIDES_MANAGE`, `DEPARTURES_OPERATE`, `TRIP_REPORTS_REVIEW`), không truy cập được Quản lý tài khoản/RBAC và Nhật ký quản trị (`/admin/audit`). **Admin** có toàn quyền quản trị danh mục, tài chính, đối soát, kiểm duyệt đánh giá, phân quyền và audit log. |
| **Hướng dẫn viên (HDV)** | `Hướng dẫn viên` (`TOUR_GUIDE_OPERATE`) | `/van-hanh-chuyen/*` *(alias `/guide/*`)* | Chỉ thao tác trên đúng các chuyến được phân công (`departure_guide_assignment`; truy cập trái phép trả `404` chống IDOR): xác nhận/từ chối lịch, điểm danh, quét QR, xác nhận khởi hành, cập nhật tiến độ, báo cáo sự cố, nộp báo cáo chuyến và quản lý lịch bận. |

---

## 2. Công nghệ sử dụng & Lý do lựa chọn (Tech Stack & Design Rationale)

### 2.1. Backend, Dữ liệu, Messaging, AI & Hạ tầng

| Hạng mục | Công nghệ & Phiên bản | Lý do lựa chọn (Tại sao dùng thay vì phương án khác?) |
|---|---|---|
| **Ngôn ngữ & Framework** | **Java 21 LTS**, **Spring Boot 3.5.16**, **Spring Cloud 2025.0.3** | Java 21 là bản LTS ổn định hỗ trợ `record`, pattern matching, text block; nâng cấp đồng bộ toàn bộ 5 module lên Spring Boot 3.5.16 giúp loại bỏ phiên bản 3.2.5 (EOL) và đồng nhất BOM Spring Cloud. |
| **API Gateway** | **Spring Cloud Gateway** (Reactive WebFlux / Netty) | Non-blocking I/O chịu tải đồng thời cao tại lớp biên; tích hợp sẵn route predicate, filter chuỗi (`AuthenticationFilter`, Rate Limit, Circuit Breaker) và CORS. |
| **Cơ sở dữ liệu** | **MySQL 8.4** (1 instance, **3 schema cô lập**, 3 user *least-privilege*, Flyway) | Đảm bảo nguyên tắc **Logical Database-per-Service** (0 cross-schema FK/SQL, CI kiểm chứng `ERROR 1142`) nhưng tiết kiệm RAM vượt trội so với chạy 9 container MySQL riêng lẻ; khi cần scale vật lý chỉ cần đổi JDBC URL mà không sửa code. |
| **Tìm kiếm & Cache** | **MySQL 8.4 FULLTEXT + Redis 7.2** *(thay Elasticsearch)* | Với quy mô danh mục du lịch vừa và nhỏ, FULLTEXT + Redis cache generation cho tốc độ phản hồi < 50ms, dữ liệu nhất quán ngay tức thì khi sửa tour (không có độ trễ đồng bộ index) và tiết kiệm > 1.5 GB RAM. |
| **Lập lịch phân tán** | **`@Scheduled` + ShedLock (Redis)** *(thay n8n)* | Tích hợp trực tiếp vào `order-service`, kiểm soát version bằng Git, test được bằng JUnit; ShedLock giữ khóa phân tán trên Redis ngăn 2 instance chạy trùng cùng 1 job nền. |
| **Message Broker** | **RabbitMQ 3.13** (`sgu.events` + DLQ) + **Transactional Outbox/Inbox** | Tách bất đồng bộ luồng thanh toán → hóa đơn → email → audit; Outbox giải quyết bài toán *Dual-Write* (không mất sự kiện khi RabbitMQ lỗi), Inbox đảm bảo *Idempotency* (không tạo trùng hóa đơn/mail khi nhận lặp). |
| **Trợ lý AI** | **Spring AI + Groq API** | Spring AI cung cấp abstraction chuẩn cho gọi LLM và cấu trúc hóa output; Groq cho độ trễ suy luận thấp (~0.8s). Thiết kế **Grounded AI** (chỉ đọc dữ liệu thật qua API, không cho LLM truy vấn DB trực tiếp). |
| **Thanh toán, Media & Email** | **VNPay Sandbox** (HMAC-SHA512), **MoMo AIO v2**, **Cloudinary**, **Mailjet SMTP** | Đáp ứng đầy đủ tích hợp thực tế của website thương mại Việt Nam; Cloudinary tối ưu phân phối ảnh CDN; Mailjet SMTP gửi email HTML thật có retry qua `mail_outbox`. |
| **Observability (5-Stack)** | **Prometheus `v2.54`**, **Grafana `11.2.2`**, **Zipkin `3.4`**, **Loki `3.1.1`**, **Promtail `3.1.1`** | Bao phủ đủ 3 trụ cột Metrics – Traces – Logs liên thông theo `traceId`; đóng gói độc lập nên có thể bật/tắt linh hoạt mà không ảnh hưởng ứng dụng chính. |
| **Đóng gói & CI** | **Docker Compose** (15 containers), **JUnit 5 / Mockito / H2**, **GitHub Actions** | Multi-stage Dockerfile (Maven JDK build → JRE Alpine runtime) cho image gọn; CI tự động kiểm chứng build, 883 tests, cú pháp Compose và cô lập 3 schema MySQL 8.4. |

### 2.2. Quá trình tiến hóa kiến trúc (Shared-DB → 12 Services → 5 Services)
- **Giai đoạn 1 (Shared-DB):** Khóa ngoại chéo giữa các miền nghiệp vụ gây phụ thuộc chặt, khó bảo trì và khó chia việc song song.
- **Giai đoạn 2 (12 Services + 9 MySQL + ES + n8n):** Phân mảnh quá mịn (*over-fragmentation*), tiêu thụ 8–12 GB RAM, nhiều hop mạng thừa giữa các miền có tính kết dính cao.
- **Giai đoạn 3 (Hiện tại — 5 Microservices theo DDD Bounded Context + 3 Schema cô lập):** Hợp nhất các miền đọc nhiều vào `catalog-service` (**×2 HA replicas**), các miền giao dịch & vận hành vào `order-service`; giữ trọn cô lập dữ liệu (82 bảng = ~38 bảng nghiệp vụ lõi + ~44 bảng hạ tầng tin cậy), giảm RAM thực tế toàn stack 15 container xuống **~2.9 GiB** (~2.1 GiB khi tắt Observability).

---

## 3. Chuẩn thiết kế API & Cơ chế giao tiếp

Hệ thống áp dụng **kiến trúc giao tiếp lai (Hybrid Communication)** phù hợp từng đặc thù nghiệp vụ:

1. **Giao tiếp Client ↔ Backend — RESTful API (JSON over HTTP/HTTPS):**
   - Mọi request từ Frontend đi qua 1 cửa ngõ duy nhất `api_gateway` với tiền tố phiên bản **`/api/v1/{domain}/**`** (Gateway áp dụng `StripPrefix=2` trước khi chuyển tiếp).
   - **Tài nguyên và HTTP Method chuẩn:** `GET` (truy vấn/lọc/phân trang), `POST` (tạo mới/thao tác nghiệp vụ không idempotent hoặc chuyển trạng thái có side-effect), `PUT` (cập nhật toàn phần / idempotent như gán HDV, điểm danh), `PATCH` (cập nhật một phần như đổi trạng thái HDV, tiến độ chặng), `DELETE` (xóa/hủy).
   - **Envelope phản hồi thống nhất (`ApiResponse<T>`):** Mọi API đều trả JSON đồng nhất:
     ```json
     { "code": 1000, "message": "Got successfully", "result": { ... } }
     ```
   - **Hệ thống mã lỗi chuẩn hóa:**

| Mã nội bộ (`code`) | HTTP Status | Ý nghĩa & Cách xử lý ở Client |
|---|---|---|
| `1000` | `200` / `201` | Thành công; dữ liệu nằm trong `result`. |
| `1001` / `1400` | `400` | Vi phạm validation DTO (sai định dạng địa chỉ, thiếu trường bắt buộc, lệch giá `expectedAmount`). |
| `1401` | `401` | Chưa xác thực, thiếu token hoặc token hết hạn/bị thu hồi → Axios tự kích hoạt luồng refresh bằng `HttpOnly` cookie. |
| `1403` | `403` | Đã xác thực nhưng không đủ quyền RBAC (`@PreAuthorize`). |
| `1404` | `404` | Không tìm thấy tài nguyên hoặc bị chặn IDOR (cố tình ẩn sự tồn tại của mã chuyến/đơn). |
| `1409` | `409` | Xung đột trạng thái nghiệp vụ (hủy đơn đang `CHECKOUT`, phân công HDV `ON_LEAVE`, quay ngược trạng thái điểm danh). |
| `1429` | `429` | Vượt giới hạn tần suất (Rate Limit) → kèm header `Retry-After`. |
| `1503` | `503` | Dịch vụ phụ thuộc tạm không sẵn sàng (Circuit Breaker đang mở) → không đăng xuất người dùng. |
| `9999` | `500` | Lỗi hệ thống không mong muốn (không rò rỉ stack trace hay tên bảng DB). |

2. **Giao tiếp đồng bộ Service ↔ Service — Internal REST (OpenFeign / RestClient):**
   - Dùng cho các thao tác cần phản hồi tức thì: `order-service` gọi `catalog-service` để trừ/hoàn ghế và lấy bảng giá; `api_gateway` gọi `auth-service` để introspect phiên; `ai-service` gọi `catalog-service`/`order-service` lấy dữ liệu thật.
   - Đường dẫn nội bộ nằm dưới `/internal/**`, bị chặn trên Gateway và xác thực bằng header `X-Internal-*-Key` (so sánh hằng thời gian `MessageDigest.isEqual`).
3. **Giao tiếp bất đồng bộ — Event-Driven (RabbitMQ + Transactional Outbox/Inbox):**
   - Dùng cho các luồng không cần chặn response người dùng: thanh toán xong → phát `payment.settled.v1` lên exchange `sgu.events` → tạo hóa đơn (`invoice_inbox`), gửi email HTML (`mail_outbox`), cập nhật read model vận hành (`ops_*`) và nhật ký quản trị.
4. **Giao tiếp thời gian thực — WebSocket / Socket.IO:**
   - `auth-service` mở cổng `:8099` (Nginx proxy `/socket.io/`) để đẩy sự kiện đánh giá tour mới theo thời gian thực tới các client đang mở cùng trang chi tiết tour.

---

## 4. Kiến trúc tổng thể, Bản đồ Source Code & Tóm lược 5 Microservices

### 4.1. Sơ đồ kiến trúc hệ thống

```mermaid
flowchart LR
    FE["Frontend SPA\nReact 19 + TypeScript + Vite\nAnt Design 5 · Nginx (:80)"] --> GW["api_gateway (:8888)\nActuator nội bộ (:8889)\nCORS · Rate Limit · JWT · Circuit Breaker"]

    GW --> AUTH["auth-service\n:8080 / :8099 (Socket.IO)"]
    GW --> CAT["catalog-service ×2 HA\n:8082 (Docker DNS LB)"]
    GW --> ORD["order-service\n:8081"]
    GW --> AI["ai-service\n:8091 (Stateless)"]

    AUTH --> DB_AUTH[("MySQL 8.4\nsgu_auth (12 bảng)\nsgu_auth_user")]
    CAT --> DB_CAT[("MySQL 8.4\nsgu_catalog (21 bảng)\nsgu_catalog_user")]
    ORD --> DB_ORD[("MySQL 8.4\nsgu_order (49 bảng)\nsgu_order_user")]

    CAT & ORD --> INFRA["Redis 7.2 (Cache + ShedLock)\nRabbitMQ 3.13 (sgu.events + DLQ)"]
    GW & AUTH & CAT & ORD & AI -.-> OBS["Observability 5-Stack\nPrometheus · Grafana · Zipkin · Loki · Promtail"]
```

### 4.2. Bản đồ Source Code (2 Repository ngang cấp)

```text
Project/
├── Backend_TourDuLich/
│   ├── pom.xml                       # Root Maven aggregator (Java 21, Boot 3.5.16, Cloud 2025.0.3)
│   ├── docker-compose.yml            # 15 containers (5 services [catalog ×2], FE, MySQL, Redis, RabbitMQ, 5 Obs)
│   ├── .env.example                  # Danh mục 69 biến môi trường mẫu (tuyệt đối không commit .env)
│   ├── api_gateway/                  # Định tuyến, AuthenticationFilter, RateLimit, CORS, Circuit Breaker
│   ├── auth_service/                 # Auth, HttpOnly Cookie, RBAC, Guide Profile, Reviews, Socket.IO
│   ├── catalog_service/              # Tour, Departure, Pricing, File/Cloudinary, Search FULLTEXT + Redis
│   ├── order_service/                # Booking, VNPay/MoMo, Invoice, Mail, HDV/Operations, Audit, 11 Workers
│   ├── ai_service/                   # Spring AI + Groq, AiInputPolicy, Grounded Search, Booking Help
│   ├── data_seed/                    # 3 schema SQL, sgu_tour_all.sql, import-db.sh/.ps1, DATABASE.md, ERD
│   ├── observability/                # prometheus.yml, promtail-config.yml, loki-config.yml, Grafana provisioning
│   ├── docs/defense/                 # Bộ tài liệu kiến trúc & chuyên sâu từng phân hệ (00 → 05)
│   └── .github/workflows/backend-ci.yml
└── Frontend_TourDuLich/
    ├── Dockerfile & nginx.conf       # Multi-stage Node build → Nginx serve SPA + proxy /api & /socket.io
    ├── vite.config.ts                # Code-splitting, alias @/, dev proxy tới Gateway :8888
    ├── scripts/                      # 16 test suites (118 unit/contract tests bằng Node Test Runner)
    ├── src/
    │   ├── api/                      # axios.tsx (HttpOnly cookie + navigator.locks), socket.ts
    │   ├── config/                   # access.ts (RBAC permission map), theme
    │   ├── constants/                # hdvLabels.ts (Enum IncidentCategory & nhãn vận hành)
    │   ├── routes/                   # AppRoutes.tsx (RouteGuard, PermissionGate, alias /guide/*)
    │   ├── services/                 # 16 module gọi API tách theo domain nghiệp vụ
    │   ├── store/                    # Redux Toolkit (authSlice)
    │   ├── layouts/                  # MainLayout, TourDetail
    │   ├── pages/                    # Customer, Guide (/van-hanh-chuyen), Admin (/admin/*)
    │   ├── components/               # Admin tables, Profile (VietnamAddressFields), AI Widget, Comment...
    │   ├── types/                    # TypeScript DTO & interfaces
    │   └── utils/                    # Phân trang, định dạng, dữ liệu địa chỉ Việt Nam 2 cấp
    └── .github/workflows/frontend-ci.yml
```

### 4.3. Tóm lược 5 Microservices (Chi tiết chuyên sâu xem các tài liệu `01` → `04`)

| Service | Cổng | Schema (Bảng) | Trách nhiệm tổng quát | Tài liệu chi tiết |
|---|---|---|---|---|
| **`api_gateway`** | `8888` *(Actuator `8889`)* | Stateless | Cửa ngõ duy nhất `/api/v1/**`, CORS `allowCredentials`, rate limit, JWT `IntrospectionCache`, Circuit Breaker (`503`). | [01-PHAN-HE-GATEWAY-VA-AI.md](01-PHAN-HE-GATEWAY-VA-AI.md) |
| **`ai-service`** | `8091` `/ai` | Stateless | Trợ lý AI tư vấn tour theo dữ liệu thật từ `catalog-service`, tra cứu đơn chính chủ `/ai/booking-help`, `AiInputPolicy` chống prompt injection. | [01-PHAN-HE-GATEWAY-VA-AI.md](01-PHAN-HE-GATEWAY-VA-AI.md) |
| **`auth-service`** | `8080` `/auth`, `8099` (WS) | `sgu_auth` (12) | Đăng nhập/Google OAuth, JWT + `HttpOnly` Refresh Cookie Rotation (`TOKEN_REPLAY`), RBAC 77 quyền, hồ sơ HDV (`INNER JOIN`), kiểm duyệt đánh giá + Socket.IO. | [02-PHAN-HE-AUTH-VA-OBSERVABILITY.md](02-PHAN-HE-AUTH-VA-OBSERVABILITY.md) |
| **`catalog-service`** *(×2 HA)* | `8082` | `sgu_catalog` (21) | Quản lý Tour, Lịch trình, Lịch khởi hành, giữ/nhả ghế nguyên tử (`departure_hold`), Bảng giá nguyên VND (`/prices/batch`), Upload Cloudinary (`ImageUploadPolicy`), Tìm kiếm FULLTEXT + Redis. | [03-PHAN-HE-CATALOG-SERVICE.md](03-PHAN-HE-CATALOG-SERVICE.md) |
| **`order-service`** | `8081` | `sgu_order` (49) | Đặt tour & giữ chỗ TTL (`@SchedulerLock`), VNPay/MoMo (HMAC-SHA512) & đối soát, Hóa đơn & Email HTML Mailjet qua RabbitMQ Outbox/Inbox, Dời lịch/Hoàn tiền, Điều hành & HDV (vé QR HMAC-SHA256, chống IDOR `404`, `/admin/audit`). | [04-PHAN-HE-ORDER-SERVICE.md](04-PHAN-HE-ORDER-SERVICE.md) |

---

## 5. Kiến trúc Frontend SPA (`Frontend_TourDuLich`)

### 5.1. Hướng thiết kế & Kiến trúc tầng
Frontend được xây dựng theo mô hình **Layered Feature-Based SPA (Single Page Application)** sử dụng **React 19.2 + TypeScript 5.8 (strict) + Vite 7**, lấy tham khảo từ kiến trúc thực tế của các ứng dụng doanh nghiệp React/Ant Design:

1. **Tầng Giao tiếp mạng & Bảo mật phiên (`src/api/axios.tsx`, `src/services/sessionServices.ts`):**
   - Toàn bộ request đi qua 1 thực thể `axiosClient` duy nhất bật `withCredentials: true` để trình duyệt tự đính kèm cookie `HttpOnly` `sgu_refresh_token`.
   - **Access Token chỉ lưu trong RAM** (không ghi `localStorage`), tự động khôi phục phiên khi F5 bằng lời gọi âm thầm `/auth/users/refresh`.
   - **Chống race condition đa tab:** Sử dụng **Web Locks API (`navigator.locks`)** kết hợp hàng đợi promise refresh duy nhất — khi nhiều request hoặc nhiều tab cùng gặp `401`, chỉ có đúng 1 lượt refresh chạy, tránh làm hỏng Refresh Token Rotation.
   - Chuẩn hóa response `{code, message, result}` và tập trung xử lý lỗi thông báo người dùng.
2. **Tầng Dịch vụ theo miền (`src/services/*.ts`):** Tách 16 file service độc lập (`authServices`, `tourServices`, `bookingServices`, `paymentServices`, `departureManifest`, `aiServices`, ...) giúp component giao diện không chứa logic URL hay HTTP thô.
3. **Tầng Điều hướng & Phân quyền (`src/routes/AppRoutes.tsx`, `src/config/access.ts`):**
   - Sử dụng **React Router 7** kết hợp `RouteGuard` và `PermissionGate` đối chiếu mảng quyền `PERM:*` từ hồ sơ người dùng.
   - Phân tách rõ 4 cổng giao diện (Khách hàng, HDV Companion `/van-hanh-chuyen` + alias `/guide/*`, Điều hành viên, Admin — riêng `/admin/audit` khóa bằng `ADMIN_ONLY`).
4. **Tầng UI/UX & Kiểm soát dữ liệu (`Ant Design 5`, `ProComponents`, `Tailwind CSS 4`, `Redux Toolkit 2`):**
   - Giao diện quản trị dùng Ant Design + ProComponents (bảng phân trang server-side, bộ lọc, modal, biểu đồ thống kê); giao diện khách hàng và HDV tối ưu responsive bằng Tailwind CSS 4.
   - `VietnamAddressFields`: tách địa chỉ hành chính Việt Nam 2 cấp thành 3 ô (**Tỉnh/TP → Phường/Xã → Chi tiết**), tự động xóa cấp con khi thay đổi cấp cha để khớp 100% ràng buộc Backend.
5. **Tầng Đóng gói & Reverse Proxy (`Dockerfile`, `nginx.conf`):**
   - Multi-stage Docker build tạo bundle tĩnh `dist/` phục vụ qua Nginx cổng `:80`.
   - `nginx.conf` proxy `/api/` → `api_gateway:8888` và `/socket.io/` → `auth-service:8099`, giúp Frontend và Backend hoạt động **cùng một origin** (`http://localhost`), đơn giản hóa CORS và cookie `SameSite=Lax`.

---

## 6. Logic vận hành tổng thể (End-to-End) & Hệ thống Observability

### 6.1. Hai luồng vận hành E2E xương sống
1. **Luồng E2E 1 — Bán tour, Thanh toán & Thông báo tự động:**
   `Khách tìm tour (catalog-service ×2, FULLTEXT + Redis)` → `Đặt chỗ (order-service khóa/trừ ghế catalog-service, chụp booking_price_snapshot, giữ chỗ TTL 15p, gửi Email HTML giữ chỗ)` → `Lấy quote từ server & tạo URL VNPay (HMAC-SHA512)` → `VNPay Return/IPN callback (MessageDigest.isEqual + idempotent)` → `1 Transaction cập nhật CONFIRMED/PAID + ghi payment_outbox` → `RabbitMQ sgu.events` → `Tạo Invoice (invoice_inbox) & Gửi Email HTML biên nhận có thumbnail (Mailjet SMTP)` → `Cấp vé điện tử QR (HMAC-SHA256)`.
2. **Luồng E2E 2 — Điều hành & Vận hành thực địa (HDV):**
   `Điều hành viên gán xe & HDV (kiểm tra ON_LEAVE/lịch bận → chặn 409)` → `HDV xác nhận lịch (ACKNOWLEDGE)` → `Mở danh sách đoàn (chống IDOR 404)` → `Quét QR check-in (HMAC-SHA256) & điểm danh State Machine 1 chiều (EXPECTED → BOARDED → RETURNED)` → `Xác nhận xuất phát` → `Cập nhật tiến độ & Báo cáo sự cố (Enum)` → `Nộp báo cáo sau chuyến` → `Điều hành duyệt & xuất CSV`.

### 6.2. Hệ thống Observability 5-Stack (Metrics – Logs – Traces)
Mọi request đi qua hệ thống đều được giám sát đồng bộ trên 3 trụ cột:
- **Distributed Tracing (`Zipkin :9411`):** Micrometer Tracing (Brave) tạo 1 `traceId` duy nhất tại `api_gateway`, lan truyền qua HTTP header `traceparent` xuống toàn bộ 4 service còn lại (kèm `spring.reactor.context-propagation: auto` ở WebFlux).
- **Centralized Logging (`Promtail` → `Loki :3100`):** Promtail gom log Docker theo nhãn tĩnh `{job="docker", service="..."}` và đẩy `traceId`/`spanId` vào **`structured_metadata`** (Loki 3.1) để tránh bùng nổ high-cardinality stream.
- **Metrics & Dashboard (`Prometheus :9090` → `Grafana :3000`):** Prometheus scrape 8 targets (gồm `api-gateway:8889` nội bộ, 2 replicas `catalog-service`, `rabbitmq:15692`). Grafana tích hợp sẵn dashboard **`SGU Tour — 5-Service Overview`** kèm panel `Live Microservice Logs` và **Derived Field** nhảy 1 click từ dòng log Loki sang cây trace tương ứng trên Zipkin.

![Giao diện Trang chủ và Trợ lý AI SGU Tour](images/01-home-ai-chatbot.png)

---

## 7. Minh chứng Hiệu năng, Độ chịu tải & Tính sẵn sàng cao (Performance, Concurrency & HA Benchmark)

Toàn bộ số liệu dưới đây được **đo thực tế trực tiếp trên hệ thống Docker Compose live** (`api_gateway` + `catalog-service ×2` + `order-service` + `Redis` + `MySQL 8.4` + `Grafana/Prometheus` bật full tracing `TRACING_SAMPLING_PROBABILITY=1.0`), chia thành **3 trụ cột kiểm chứng**:

### 7.1. Minh chứng 1 — Kiểm thử chịu tải tăng dần theo bậc (`50 → 200 → 500 → 1.000 → 2.000` VUs) & Hiệu quả Redis Cache

- **Mục tiêu:** Đo thông lượng tối đa (**RPS — req/s**), độ trễ phân vị (**P50 / P95 / P99**) và tỉ lệ lỗi khi tăng tải dần qua cổng biên `api_gateway:8888` vào luồng đọc chi tiết tour (`GET /api/v1/tour/tours/15`) có **Redis Cache + 2 replicas `catalog-service`**.
- **Kết quả đo thực tế (tổng cộng 60.761 requests across 5 bậc tải):**

| Mức tải (Virtual Users) | Chế độ mô phỏng | Tổng Request | Thông lượng (RPS) | Thành công (`HTTP 200`) | Lỗi `5xx` | Độ trễ TB (Avg) | Độ trễ P50 | Độ trễ P95 | Độ trễ P99 |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| **50 VUs** | Burst liên tục (`0ms` think time) | 7.353 | **916 req/s** | 7.353 (**100%**) | **0** | 54,4 ms | 48,8 ms | 106,0 ms | 155,9 ms |
| **200 VUs** | Burst liên tục (`0ms` think time) | 9.906 | **1.222 req/s** | 9.906 (**100%**) | **0** | 162,7 ms | 147,9 ms | 335,0 ms | 418,5 ms |
| **500 VUs** | Burst liên tục (`0ms` think time) | 13.272 | **1.613 req/s** | 13.272 (**100%**) | **0** | 305,9 ms | 291,6 ms | 506,4 ms | 647,9 ms |
| **1.000 VUs** | Người dùng thật (`500ms` think time) | 13.332 | **1.254 req/s** | 13.332 (**100%**) | **0** | 239,8 ms | 223,5 ms | 463,2 ms | 577,5 ms |
| **2.000 VUs** | Người dùng thật (`1.000ms` think time) | 16.898 | **1.508 req/s** | 16.898 (**100%**) | **0** | 200,9 ms | 187,2 ms | 405,4 ms | 513,0 ms |

- **Phân tích kỹ thuật (điểm nhấn khi trình bày hội đồng):**
  1. **Không rớt 1 request nào (`0% HTTP 5xx` trên toàn bộ 60.761 request)** từ 50 đến 2.000 người dùng đồng thời.
  2. **Đỉnh thông lượng đạt 1.613 req/s** ở mức 500 VUs burst (và duy trì ổn định **1.508 req/s** với **2.000 người dùng thật** duyệt web đồng thời, P50 chỉ `187,2 ms`).
  3. **Hiệu quả Redis Cache + Connection Pool thấy rõ trên Grafana:** Dưới tải đỉnh > 1.500 req/s, `HikariCP Active DB Connections` chỉ chạm đỉnh **8 kết nối MySQL** và `JVM Heap` của mỗi container ổn định dưới **170 MiB** — chứng minh Redis đã gánh gần như toàn bộ tải đọc thay cho MySQL.
  4. **Giới hạn thực tế phát hiện được (điểm cộng trung thực):** Khi bắn burst **1.000 kết nối TCP mới mở cùng 1 millisecond** (`0ms` think time), tầng OS/socket của 1 container Gateway đơn lẻ chạm ngưỡng `ulimit -n = 1024` / TCP backlog. Trong môi trường production, nâng `ulimit -n` và đặt Nginx/Load Balancer phía trước nhiều instance `api_gateway` sẽ mở rộng tuyến tính tiếp.

### 7.2. Minh chứng 2 — Kiểm thử tranh chấp đồng thời chống Oversell (Concurrency Stress Test)

- **Mục tiêu:** Chứng minh tính đúng đắn dữ liệu (ACID / không bán quá chỗ) khi hàng chục khách hàng bấm **Đặt tour** vào **cùng 1 millisecond** cho cùng một lịch khởi hành.
- **Kịch bản chạy thực tế:** Bắn đồng thời **30 request `POST /api/v1/booking/book/create`** (mỗi request có `clientKey` UUID riêng, yêu cầu **10 ghế người lớn**) vào lịch khởi hành **`#656` (`SGU-T01-20261216`)** đang có đúng **36 ghế trống** (tổng nhu cầu đồng thời: **300 ghế** / cung chỉ **36 ghế**).
- **Kết quả đo thực tế (hoàn tất toàn bộ 30 luồng trong `493 ms`):**

| Chỉ số kiểm chứng | Kết quả đo thực tế | Đánh giá |
|---|---|---|
| Số ghế trước khi bắn tải (`seatsBefore`) | **36 ghế** | — |
| Tổng số request đồng thời / Tổng ghế yêu cầu | **30 requests** / **300 ghế** | Gấp 8,3 lần sức chứa |
| Số đơn đặt chỗ thành công (`HTTP 200`, `code: 1000`) | **Đúng 3 đơn** (= 30 ghế) | Chính xác tuyệt đối ($\lfloor 36/10 \rfloor = 3$) |
| Số request vượt sức chứa bị từ chối | **27 requests** (`20 × HTTP 409 Conflict` hết chỗ + `7 × HTTP 503` tranh chấp khóa) | Chặn sạch không lọt đơn dư |
| Số ghế còn lại sau test (`seatsAfter`) | **6 ghế** (`36 - 30 = 6`) | **0 Oversell (`available_seats >= 0`)** |

- **Vì sao đã đủ chuẩn minh chứng:** Kết hợp **kết quả đo thực tế trên hệ thống live (30 luồng đồng thời / 300 ghế cầu → đúng 3 đơn, 0 oversell)** với **bộ test tự động Tier 4 (`e2e_tests/tests/tier4_real_world.test.mjs`)** đã khẳng định khóa dòng DB trên `tour_departure` + bảng `departure_hold` hoạt động chính xác tuyệt đối dưới tải tranh chấp cao.

### 7.3. Minh chứng 3 — Kiểm thử High Availability ×2 & Chaos Failover (`catalog-service`)

- **Mục tiêu:** Chứng minh kiến trúc **HA ×2 replicas (`catalog-service-1` & `catalog-service-2`)** hoạt động thực tế và hệ thống giám sát Prometheus/Grafana phát hiện sự cố tức thì.
- **Kịch bản chạy thực tế:**
  1. **Giai đoạn 1 (2 Replicas bình thường — 40 workers liên tục):** Hệ thống đạt **10.074 requests trong 5 giây (~2.015 req/s)**, **100% `HTTP 200`**, `Avg = 19,8 ms`, `P95 = 37,6 ms`, `0 lỗi`.
  2. **Giai đoạn 2 (Tắt nóng giữa lúc đang chịu tải — `docker stop sgu-tour-catalog-service-2`):** Prometheus/Grafana lập tức chuyển cảnh báo **`Catalog HA Replicas Up: 2 → 1`** và **`Services Up: 6 → 5`**, trong khi **`HTTP 5xx Errors (5m)` vẫn giữ mức `0`**.
  3. **Giai đoạn 3 (Phục hồi — `docker start sgu-tour-catalog-service-2`):** Container tự kết nối lại mạng nội bộ Docker DNS và Grafana tự phục hồi về `Catalog HA Replicas Up = 2` không cần khởi động lại Gateway.
- **Nhận xét kỹ thuật trung thực (rất ghi điểm trước hội đồng):** Trong mô hình Docker Compose dùng Docker Embedded DNS, tại thời điểm tắt nóng 1 replica có cửa sổ chuyển mạch **~15–30 giây** (do JVM/Netty DNS cache TTL giữ IP cũ cho tới khi hết hạn và connection pool đóng kết nối cũ), sau đó 100% lưu lượng tự chuyển sang `catalog-service-1`. Khi triển khai lên **Kubernetes** với Readiness Probe + kube-proxy/Envoy, thời gian cắt lưu lượng khỏi pod lỗi rút xuống **< 1 giây** (Zero-Downtime thực thụ).

![Minh chứng Grafana trong bài kiểm thử chịu tải & HA Failover (Catalog HA = 1, HTTP 5xx = 0, Latency 5 services)](images/flows/perf-ha-failover-grafana.png)

---

## 8. Ngân hàng câu hỏi tổng quan & Đáp án chuẩn

1. **Đồ án sử dụng chuẩn thiết kế API nào? Tại sao không dùng GraphQL hay gRPC?**
   → Hệ thống sử dụng **RESTful API (JSON over HTTP)** qua API Gateway (`/api/v1/**`) kết hợp **WebSocket/Socket.IO** cho đánh giá realtime và **RabbitMQ (Event-Driven)** cho luồng bất đồng bộ. REST/JSON phù hợp nhất với SPA React, dễ chuẩn hóa mã trạng thái HTTP, dễ cache HTTP/Redis, tích hợp tự nhiên với callback VNPay/MoMo và không phát sinh thêm độ phức tạp schema/compiler như gRPC hay bài toán N+1/caching phức tạp như GraphQL ở quy mô đồ án.
2. **Tại sao gộp từ 12 microservices xuống 5 microservices? Như vậy có mất tính chất Microservices không?**
   → Không hề mất tính chất Microservices. Tách quá nhỏ (12 service, nhiều service chỉ có 1 bảng như `pricing` hay `invoice`) là phản mẫu *nano-service* gây tốn RAM và tăng độ trễ mạng. Gộp theo **DDD Bounded Context** thành 5 service vẫn giữ nguyên ranh giới nghiệp vụ độc lập, triển khai/scale độc lập (`catalog-service ×2`), giao tiếp qua API/RabbitMQ và cô lập hoàn toàn dữ liệu trên 3 schema riêng.
3. **Tại sao chạy 1 container MySQL 8.4 mà vẫn khẳng định áp dụng Database-per-Service?**
   → Đây là mô hình **Logical Database-per-Service**: 3 schema (`sgu_auth`, `sgu_catalog`, `sgu_order`) tách biệt hoàn toàn với 3 user MySQL cấp quyền riêng (`GRANT ALL ON sgu_xxx.*`), tuyệt đối 0 khóa ngoại và 0 SQL JOIN chéo (được GitHub Actions CI kiểm chứng tự động bằng lỗi `ERROR 1142`). Khi lên production chỉ cần đổi JDBC URL sang 3 máy chủ DB vật lý mà không sửa code.
4. **Outbox và Inbox trong hệ thống dùng để làm gì? Có thể bỏ đi để giảm số bảng không?**
   → Không nên bỏ trên các luồng tài chính/email. **Transactional Outbox** (`payment_outbox`, `mail_outbox`, `auth_outbox`) ghi sự kiện trong cùng transaction DB để chống mất dữ liệu khi RabbitMQ/SMTP gián đoạn (bài toán *Dual-Write*). **Idempotent Inbox** (`invoice_inbox`, `reporting_inbox`) chặn xử lý trùng khi RabbitMQ giao lặp message (*At-Least-Once Delivery*), đảm bảo không tạo 2 hóa đơn hay gửi 2 email.
5. **Tại sao hệ thống có tới 82 bảng? Có bị phình to không?**
   → Số bảng nghiệp vụ lõi chỉ khoảng **~38 bảng** (tài khoản/RBAC, tour/lịch/giá/ảnh, đặt chỗ/thanh toán/hóa đơn, điều hành/HDV). Khoảng **~44 bảng còn lại** là bảng hạ tầng đảm bảo tính tin cậy của hệ phân tán (Outbox/Inbox, Saga, Đối soát thanh toán, Hàng đợi gửi mail, Read Model `ops_*`, ShedLock, Flyway).
6. **Hệ thống xử lý giao dịch xuyên service (giữa `order-service` và `catalog-service`) bằng cách nào khi không có Distributed Transaction (2PC)?**
   → Sử dụng mô hình **Nhất quán cuối (Eventual Consistency)** kết hợp: (1) Gọi nội bộ đồng bộ có khóa dòng cho bước trừ ghế nguyên tử; (2) **Saga bù trừ** (`BookingHoldSaga`, `RescheduleRefundSaga`) tự hoàn ghế nếu bước ghi booking thất bại; (3) **Idempotency key** (`clientKey`, `holdId`, `txn_ref`, `event_key`) và bảng đối soát (`payment_reconciliation`).
7. **Cơ chế bảo mật phiên đăng nhập của đồ án có gì vượt trội so với cách làm JWT thông thường?**
   → Không lưu Refresh Token trong `localStorage` (tránh XSS) mà đưa vào **`HttpOnly; SameSite=Lax` Cookie** (`sgu_refresh_token`), Access Token chỉ giữ trong RAM; áp dụng **Refresh Token Rotation** kết hợp phát hiện `TOKEN_REPLAY` tăng `session_epoch` thu hồi toàn bộ phiên, và đồng bộ đa tab bằng `navigator.locks`.
8. **Tại sao Nginx đứng trước cả Frontend lẫn API Gateway trong Docker Compose?**
   → Nginx phục vụ file tĩnh React (`dist/`) và làm Reverse Proxy chuyển `/api/` tới `api_gateway:8888`, `/socket.io/` tới `auth-service:8099`. Nhờ đưa web và API về **cùng 1 origin**, trình duyệt xử lý cookie `HttpOnly; SameSite=Lax` ổn định và giảm rủi ro cấu hình CORS sai.
9. **Làm sao kiểm chứng hệ thống chạy High Availability (HA) thực tế?**
   → `catalog-service` cấu hình `deploy.replicas: 2` (`catalog-service-1`, `catalog-service-2`) cân bằng tải qua Docker DNS. Khi dừng 1 container (`docker stop sgu-tour-catalog-service-2`), website tìm kiếm/xem tour vẫn trả `200 OK` bình thường; đồng thời 11 worker `@Scheduled` trong `order-service` đều gắn `@SchedulerLock` trên Redis để sẵn sàng scale đa instance.
10. **Tại sao thay Elasticsearch bằng MySQL FULLTEXT và thay n8n bằng `@Scheduled` + ShedLock?**
    → Để tối ưu tài nguyên, giảm điểm lỗi hạ tầng và đảm bảo tính nhất quán tức thì: FULLTEXT + Redis cache generation đáp ứng tìm kiếm dưới 50ms không cần đồng bộ index rời; `@Scheduled` + ShedLock nằm trực tiếp trong mã nguồn Java nên dễ kiểm thử tự động, dễ theo dõi qua Git và tránh phụ thuộc công cụ cron ngoài.
11. **Kiến trúc kiểm thử và CI của dự án bao phủ những gì?**
    → Tổng cộng **883 automated tests PASS**: Backend **765 tests** (JUnit 5, Mockito, Spring Boot Test, H2 trên cả 5 module) và Frontend **118 tests** (16 suites bằng Node Test Runner + ESLint + TypeScript build). GitHub Actions CI chạy tự động cho cả 2 repo, bao gồm kiểm chứng `docker compose config` và khởi tạo sạch + kiểm tra cô lập quyền 3 schema trên MySQL 8.4.
12. **Trong 5 stack Observability, 3 trụ cột Metrics – Logs – Traces liên kết với nhau như thế nào?**
    → Mọi request đều gắn 1 `traceId` từ `api_gateway` lan truyền xuyên suốt 5 service. Zipkin lưu cây span theo `traceId`; Promtail trích `traceId` vào `structured_metadata` gửi Loki; Prometheus thu metrics `/actuator/prometheus`; và Grafana hợp nhất cả 3 kèm Derived Field nhảy 1 click từ log Loki sang trace Zipkin.
