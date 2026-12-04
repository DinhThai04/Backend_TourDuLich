# 02. TÀI LIỆU CHUYÊN SÂU PHÂN HỆ: `auth-service` & 5-STACK OBSERVABILITY

> **Phạm vi tài liệu:** Tài liệu kỹ thuật chuyên sâu cho phân hệ Định danh & Phân quyền (**`auth-service`** — `sgu_auth`, 12 bảng) và hệ thống Giám sát tập trung (**Observability 5-Stack**: Prometheus, Grafana, Zipkin, Loki, Promtail). Bao gồm thiết kế schema, giải phẫu cơ chế `HttpOnly` Cookie/Rotation/RBAC/Socket.IO, cấu hình kết nối 3 trụ cột giám sát, kịch bản tự thực hành E2E và bộ câu hỏi mở rộng.

---

## PHẦN A: `auth-service` (`:8080` `/auth` · `:8099` Socket.IO)

### 1. Thiết kế Cơ sở dữ liệu `sgu_auth` (12 bảng · User `sgu_auth_user`)

| Nhóm bảng | Tên bảng | Cột & Ràng buộc trọng yếu | Vai trò kỹ thuật |
|---|---|---|---|
| **Tài khoản & Vòng đời** | `users`, `user_account_event` | `email (UK)`, `password (BCrypt)`, `status (ACTIVE / LOCKED / ARCHIVED)`, `session_epoch`, `credential_version`, `date_of_birth`, `address` | Lưu định danh, kiểm soát trạng thái tài khoản, hỗ trợ thu hồi toàn bộ phiên tức thì và lưu vết lịch sử khóa/mở khóa/lưu trữ. |
| **Phân quyền RBAC** | `roles`, `permissions`, `permission_role` | `roles.name (UK)`, `permissions.code (UK)` (77 mã quyền), khóa ngoại nội schema `users.role_id`, `permission_role.(role_id, permission_id)` | Phân quyền chi tiết theo từng thao tác (`GUIDES_READ`, `GUIDES_MANAGE`, `DEPARTURES_OPERATE`, `TRIP_REPORTS_REVIEW`, `TOUR_GUIDE_OPERATE`, ...). |
| **Quản lý phiên** | `invalidated_token` | `id (jti PK)`, `expiry_time` | Lưu danh sách `jti` đã đăng xuất hoặc đã xoay vòng (rotation) cho tới thời điểm hết hạn tự nhiên. |
| **Hồ sơ HDV** | `tour_guide_profile`, `guide_unavailability` | `user_id (FK -> users)`, `guide_code (UK, HDV-xxxx)`, `status (ACTIVE / ON_LEAVE / INACTIVE)`, `license_expiry_date`, `(start_date, end_date)` | Tách biệt hồ sơ nghiệp vụ HDV khỏi bảng `users`; kiểm soát hạn thẻ hành nghề và khoảng ngày bận để `order-service` chặn phân công trùng. |
| **Đánh giá & Sự kiện** | `reviews`, `auth_outbox`, `auth_inbox`, `flyway_schema_history` | `reviews.user_id (FK)`, `reviews.tour_id` (quan hệ logic sang `sgu_catalog`), `moderation_status` | Lưu đánh giá chuyến đi có kiểm duyệt; `auth_outbox` phát sự kiện `auth.account.deleted.v1` dọn avatar Cloudinary khi xóa cứng tài khoản. |

### 2. Giải phẫu Logic Code & Bảo mật (`com.example.auth_service.*`)

1. **Đăng nhập an toàn & Chống dò tài khoản (`AuthController.java`, `AuthService.java`):**
   - `POST /auth/users/login`: Khi email không tồn tại, vẫn chạy `PasswordEncoder.matches()` với một BCrypt hash giả để thời gian phản hồi tương đương tài khoản thật (chống timing enumeration). Tài khoản sai mật khẩu, bị `LOCKED` hoặc thiếu vai trò đều trả chung một thông điệp lỗi `BAD_CREDENTIALS`.
   - `POST /auth/users/google`: Xác minh Google ID Token (chữ ký, `aud == GOOGLE_CLIENT_ID`, `email_verified`, `exp`) **bên ngoài `@Transactional`** để không giữ kết nối MySQL trong lúc chờ tải JWKS qua mạng.
2. **Bảo mật phiên với `HttpOnly` Refresh Cookie & Rotation:**
   - Phát hành **Access Token** (JWT HS256, `exp = 3600s`) chứa claims: `sub`, `iss (tour.com)`, `iat`, `exp`, `jti`, `tokenType (ACCESS)`, `scope` (`SGU_SUPER_ADMIN`, `ROLE_<tên>`, `PERM:<mã>`), `sessionEpoch`, `credentialVersion`.
   - Phát hành **Refresh Token** (`exp = 72000s`, `tokenType = REFRESH`) qua header:
     ```http
     Set-Cookie: sgu_refresh_token=<jwt>; HttpOnly; SameSite=Lax; Path=/api/v1/auth/users; Max-Age=72000
     ```
     *(Thuộc tính `Secure` điều khiển bằng biến `COOKIE_SECURE`: `false` cho HTTP local, `true` cho HTTPS production).*
   - **`POST /auth/users/refresh`:** Đọc `sgu_refresh_token` từ cookie (fallback body cho API client cũ), đưa `jti` cũ vào `invalidated_token` và cấp cặp token mới (**Refresh Token Rotation**).
   - **Phát hiện lộ token (`TOKEN_REPLAY`):** Nếu một refresh token đã nằm trong `invalidated_token` tiếp tục bị gửi lên → `SessionEpochService` ghi nhận sự kiện `TOKEN_REPLAY` và **tăng `users.session_epoch` để thu hồi lập tức toàn bộ phiên** của tài khoản.
   - **`POST /auth/users/logout`:** Ghi token vào `invalidated_token` và trả `Set-Cookie` với `Max-Age=0` xóa cookie ngay trên trình duyệt.
3. **Thu hồi phiên tức thì & Vòng đời tài khoản (`SessionEpochService.java`, `AccountLifecycleService.java`):**
   - Mọi thao tác đổi mật khẩu, khóa tài khoản hoặc thu hồi vai trò/quyền đều tăng `session_epoch` / `credential_version` **trong cùng transaction DB**. Endpoint nội bộ `/auth/users/introspect` và `/internal/auth/sessions/validate` đối chiếu `sessionEpoch` trong JWT với DB để từ chối token cũ ngay lập tức.
   - `AccountLifecycleService` kiểm tra lịch sử nghiệp vụ qua internal API của `order-service`: chỉ tài khoản đã `LOCKED` và không có booking/hóa đơn/đánh giá mới được xóa cứng; tài khoản đã phát sinh giao dịch chỉ chuyển sang `ARCHIVED`.
4. **Danh bạ HDV & Kiểm duyệt Đánh giá (`TourGuideDirectoryService.java`, `ReviewService.java`, `ReviewModerationService.java`):**
   - `TourGuideDirectoryService` sử dụng **`INNER JOIN tour_guide_profile`** đảm bảo `GET /auth/users/tour-guides` chỉ trả về đúng các tài khoản HDV (loại trừ hoàn toàn tài khoản quản trị). Cung cấp `/tour-guides/me` và `/me/unavailability` cho HDV tự quản lý lịch bận.
   - `ReviewService` gọi `order-service` kiểm tra điều kiện đánh giá (phải có booking hoàn thành chuyến); khi đánh giá được duyệt, đẩy sự kiện realtime qua **Socket.IO (`:8099`)** tới room của tour đó.

---

## PHẦN B: KIẾN TRÚC 5-STACK OBSERVABILITY (METRICS – TRACES – LOGS)

### 1. Tổng quan liên thông 3 trụ cột

```mermaid
flowchart LR
    APPS["5 Microservices\n(Micrometer + Brave + Actuator)"] -->|"/actuator/prometheus (15s)"| PROM["Prometheus (:9090)\n8 Targets UP"]
    APPS -->|"POST /api/v2/spans"| ZIP["Zipkin (:9411)\nDistributed Traces"]
    APPS -->|"Docker stdout [traceId,spanId]"| PT["Promtail (:9080)\nstructured_metadata"]
    PT -->|"Push log batches"| LOKI["Loki (:3100)\nCentralized Logs"]
    PROM & LOKI & ZIP --> GRAF["Grafana (:3000)\nDashboard + Derived Field (Log -> Trace)"]
```

### 2. Chi tiết cấu hình từng thành phần

| Công cụ | File cấu hình | Cổng | Điểm kỹ thuật quan trọng |
|---|---|---|---|
| **Prometheus** (`v2.54.1`) | `observability/prometheus/prometheus.yml` | `127.0.0.1:9090` | Scrape 8 targets mỗi 15s: `api-gateway:8889` (cổng nội bộ), `auth-service:8080`, `catalog-service:8082` (2 replicas), `order-service:8081`, `ai-service:8091`, `rabbitmq:15692`, `prometheus`. |
| **Zipkin** (`3.4`) | `docker-compose.yml` | `127.0.0.1:9411` | Cấu hình tối ưu bộ nhớ `-Xmx224m`, container limit `384m`, `MEM_MAX_SPANS=15000` (loại bỏ hoàn toàn OOM crash-loop). Mặc định `TRACING_SAMPLING_PROBABILITY=0.2` (bật `1.0` khi cần demo 100% request). |
| **Promtail** (`3.1.1`) | `observability/promtail/promtail-config.yml` | *(nội bộ `9080`)* | Đọc Docker logs qua `/var/run/docker.sock`, luôn gắn nhãn tĩnh `job="docker"` (tránh lỗi `HTTP 400` stream rỗng label), trích xuất `traceId`/`spanId` vào **`structured_metadata`** thay vì Loki label (tránh bùng nổ cardinality). Có healthcheck tại `:9080/ready`. |
| **Loki** (`3.1.1`) | `observability/loki/loki-config.yml` | `127.0.0.1:3100` | Bật `allow_structured_metadata: true`, lưu log phân theo `service`, cho phép lọc nhanh bằng LogQL `{job="docker", service="order-service"}`. |
| **Grafana** (`11.2.2`) | `observability/grafana/provisioning/` | `http://localhost:3000` | Auto-provision 3 datasource (Prometheus, Loki, Zipkin) + **Derived Field** liên kết trực tiếp `traceId` từ dòng log Loki sang cây trace trên Zipkin + dashboard dựng sẵn **`SGU Tour — 5-Service Overview`** (9 panels gồm cả `Live Microservice Logs`). |

---

## PHẦN C: HƯỚNG DẪN TỰ THỰC HÀNH E2E PHÂN HỆ AUTH & OBSERVABILITY

1. **Kiểm chứng `HttpOnly` Cookie & Silent Refresh:**
   - Đăng nhập `user1@gmail.com` / `user12345` tại `http://localhost/login`.
   - Mở DevTools → **Application → Local Storage** (xác nhận không có `token`/`refreshToken`) → **Cookies** (thấy `sgu_refresh_token` có cờ `HttpOnly`) → mở **Network** và bấm **F5** → thấy `POST /api/v1/auth/users/refresh` trả `200 OK` và giao diện giữ nguyên đăng nhập.
2. **Kiểm chứng Danh bạ HDV sạch & Quản lý lịch bận:**
   - Gọi `GET /api/v1/auth/users/tour-guides` (token Admin/Điều hành) → xác nhận chỉ trả đúng 3 HDV (`hdv.an`, `hdv.binh`, `hdv.chi`), không có `admin@example.com`.
   - Đăng nhập `hdv.an@sgu-tour.example` → `/van-hanh-chuyen/ho-so` → thêm và xóa 1 khoảng ngày bận.
3. **Kiểm chứng Observability 5-Stack & Truy vết Log → Trace:**
   - Trước khi thực hành trace 100% request, bật `TRACING_SAMPLING_PROBABILITY=1.0` trong `.env` và chạy `docker compose up -d api_gateway auth-service catalog-service order-service ai-service` *(đổi lại `0.2` sau khi hoàn tất)*.
   - Mở Grafana (`http://localhost:3000`, `admin` / `<GRAFANA_ADMIN_PASSWORD>`) → **`SGU Tour — 5-Service Overview`** (`Last 15 minutes`, auto-refresh `5s`): kiểm tra `Services Up = 6`, `Catalog HA Replicas Up = 2`, `HTTP 5xx = 0`, `Live Microservice Logs`.
   - Mở **Explore → Loki** gõ `{job="docker", service=~"api-gateway|order-service|catalog-service"}` → mở 1 dòng log có `traceId` → bấm nút **Zipkin** để nhảy thẳng sang cây trace `api-gateway → order-service → catalog-service`.
   - Kiểm chứng tắt/bật độc lập 5 stack Observability: `docker compose stop prometheus grafana zipkin loki promtail` → website vẫn hoạt động bình thường; sau đó `docker compose start ...` để bật lại.

![Grafana Dashboard — SGU Tour 5-Service Overview](images/05-grafana-dashboard.png)

![Zipkin Distributed Traces xuyên suốt các Microservices](images/06-zipkin-traces.png)

---

## PHẦN D: CÂU HỎI MỞ RỘNG CHUYÊN SÂU & ĐÁP ÁN

1. **Tại sao phải dùng cả Access Token (RAM) và Refresh Token (`HttpOnly` Cookie) thay vì chỉ dùng 1 Session Cookie truyền thống?**
   → Access Token (JWT) giúp 5 microservice tự xác minh chữ ký và đọc quyền `scope` phân tán mà không cần mọi request đều truy vấn 1 session store tập trung; trong khi Refresh Token nằm trong `HttpOnly` Cookie giải quyết triệt để điểm yếu XSS của `localStorage` cho phiên dài hạn (20 giờ).
2. **Nếu kẻ gian lấy được Refresh Token cũ (đã qua 1 lần refresh), cơ chế `TOKEN_REPLAY` hoạt động thế nào?**
   → Mỗi lần refresh thành công, `jti` cũ được lưu vào `invalidated_token`. Khi `jti` đó bị gửi lại, `AuthService` xác định có sự tái sử dụng bất hợp pháp, ghi log sự kiện `TOKEN_REPLAY` và tăng `users.session_epoch` để vô hiệu hóa toàn bộ phiên hiện hành của tài khoản.
3. **Tại sao phải chạy BCrypt với hash giả khi email đăng nhập không tồn tại?**
   → BCrypt cố tình tốn ~100–200ms CPU. Nếu email không tồn tại mà trả lỗi `401` ngay sau 2ms trong khi email tồn tại mất 150ms, kẻ tấn công có thể đo thời gian phản hồi để dò danh sách email đã đăng ký (timing-based account enumeration).
4. **Vì sao không thể dùng khóa ngoại (FK) từ `sgu_auth.reviews.tour_id` sang `sgu_catalog.tour.id`?**
   → Vì tuân thủ **Database-per-Service**: `sgu_auth` và `sgu_catalog` là 2 schema độc lập với 2 user MySQL bị cô lập quyền. Toàn vẹn tham chiếu `tour_id` được bảo đảm ở tầng ứng dụng (gọi internal API xác nhận tour/booking hợp lệ trước khi ghi đánh giá).
5. **Tại sao việc xác minh Google ID Token phải đặt ngoài `@Transactional`?**
   → Xác minh token Google có thể cần gọi mạng ngoài lấy Google JWKS public keys. Đặt ngoài transaction giúp không giữ kết nối DB trong pool HikariCP suốt thời gian chờ I/O mạng.
6. **Giải thích tại sao đặt `traceId` làm Loki label là sai lầm nghiêm trọng trong thực tế?**
   → Loki đánh chỉ mục theo tổ hợp label (mỗi tổ hợp = 1 stream). `traceId` có giá trị duy nhất cho mỗi request (high-cardinality), nếu làm label sẽ tạo hàng chục nghìn stream, gây tràn RAM Loki và trả lỗi `429 max_streams_per_user`. Chuyển sang `structured_metadata` giữ số stream cực thấp theo `service` mà vẫn lọc và link sang Zipkin được.
7. **Làm thế nào 1 request đi qua 3 microservice khác nhau vẫn giữ chung 1 `traceId`?**
   → Micrometer Tracing + Brave tự động sinh `traceId` tại điểm vào đầu tiên (`api_gateway`), inject vào HTTP header chuẩn W3C `traceparent` trên WebClient/OpenFeign và tự động extract lại ở service nhận.
8. **Tại sao biểu đồ `HikariCP Active DB Connections` trên Grafana thường hiển thị bằng `0` dù người dùng vừa thao tác?**
   → Các truy vấn MySQL đã đánh chỉ mục chỉ thực thi trong 1–5ms rồi trả kết nối ngay về trạng thái `idle`, trong khi Prometheus lấy mẫu mỗi 15 giây. Giá trị `0` (hoặc rất nhỏ) chứng tỏ truy vấn tối ưu và không bị rò rỉ kết nối (connection leak).
9. **Sự khác nhau giữa trạng thái `LOCKED` và `ARCHIVED` trong vòng đời tài khoản là gì?**
   → `LOCKED` là tạm khóa (có thể mở khóa lại hoặc xóa cứng nếu chưa có lịch sử giao dịch); `ARCHIVED` là lưu trữ vĩnh viễn dành cho tài khoản đã có booking/hóa đơn/đánh giá nhằm bảo toàn dữ liệu kế toán và đối soát.
10. **Tại sao trong môi trường production cần đặt `TRACING_SAMPLING_PROBABILITY` ở mức `0.1 – 0.2` thay vì `1.0`?**
    → Lấy mẫu 100% (`1.0`) sinh lượng span rất lớn (bao gồm cả traffic cao điểm), dễ gây đầy bộ nhớ Zipkin (`MEM_MAX_SPANS`) và tăng tải mạng nội bộ; mức `0.1 – 0.2` đủ đại diện để phát hiện nút thắt hiệu năng mà vẫn giữ chi phí tài nguyên thấp.
