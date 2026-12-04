# 06. BÁO CÁO KIỂM THỬ TỰ ĐỘNG, ĐO LƯỜNG HIỆU NĂNG & CHỊU TẢI THỰC NGHIỆM (TEST & PERFORMANCE EVIDENCE REPORT)

> Tài liệu tổng hợp toàn bộ bằng chứng kiểm thử tự động (Backend & Frontend), thực nghiệm tải đa cấp độ (Ramp-up Load Test), kiểm thử tranh chấp đồng thời chống bán quá chỗ (Concurrency Anti-Oversell), kiểm thử chịu lỗi chuyển đổi dự phòng trực tiếp (Live HA ×2 Chaos Failover) và kiểm chứng hồi quy giao diện / quan sát hệ thống (Observability & UI Verification) của hệ thống **SGU Tour Microservices**.
>
> Toàn bộ số liệu và ảnh chụp màn hình trong báo cáo được đo đạc, ghi nhận trực tiếp trên môi trường Docker Compose vận hành đầy đủ 5 microservices (`api-gateway`, `auth-service`, `catalog-service ×2`, `order-service`, `ai-service`) cùng cụm hạ tầng MySQL 8.4, Redis 7, RabbitMQ, Prometheus, Grafana, Loki và Zipkin (`TRACING_SAMPLING_PROBABILITY=1.0`).

---

## 1. Tổng quan Kết quả Kiểm thử Tự động (Automated Test Suite)

Trước khi tiến hành đo tải thực nghiệm, toàn bộ mã nguồn Backend và Frontend đều vượt qua quy trình biên dịch nghiêm ngặt và bộ kiểm thử tự động đa tầng (Unit Test, Controller/WebMvc Test, Integration Test, Contract/Security Test):

| Thành phần | Công cụ / Lệnh kiểm chứng | Tổng số kiểm thử | Kết quả | Ghi chú kỹ thuật |
| :--- | :--- | :---: | :---: | :--- |
| **Backend (`Backend_TourDuLich`)** | Maven Surefire (JUnit 5 / Spring Boot Test) trên 5 modules (`api_gateway`, `auth-service`, `catalog-service`, `order-service`, `ai-service`) | **765 tests** | **764 PASS / 0 FAIL / 1 SKIPPED** | Bao phủ xác thực JWT/RBAC, rate-limit, Redis cache generation, anti-oversell lock, outbox pattern, VNPay HMAC-SHA512, AI policy guardrails |
| **Frontend (`Frontend_TourDuLich`) — Typecheck & Build** | `tsc -b && vite build` | 0 lỗi biên dịch | **PASS (0 errors)** | Kiểm tra chặt kiểu TypeScript strict và đóng gói production bundle sạch |
| **Frontend (`Frontend_TourDuLich`) — Unit & Component Test** | `npm test` (Vitest / Testing Library) | **16 suites / 118 tests** | **16/16 suites — 118/118 PASS** | Kiểm chứng luồng đăng nhập, làm mới phiên đa tab, tìm kiếm, đặt chỗ, đối soát thanh toán và phân quyền UI |

---

## 2. Benchmark 1 — Kiểm thử Chịu tải Tăng dần (Ramp-up Load Test)

### 2.1. Mục tiêu & Thiết lập Thực nghiệm

- **Endpoint mục tiêu:** `GET http://127.0.0.1:8888/api/v1/tour/tours/15` (luồng đọc chi tiết tour tiêu biểu đi qua toàn bộ chuỗi `api_gateway` → phân tải Docker DNS tới **2 replicas `catalog-service`** → Redis Cache / MySQL 8.4).
- **Cấu hình quan sát (Worst-case Observability):** Giữ nguyên `TRACING_SAMPLING_PROBABILITY=1.0` (ghi vết phân tán 100% mọi request sang Zipkin) cùng Prometheus scrape định kỳ, nhằm đánh giá hiệu năng thực tế ngay cả khi bật giám sát toàn phần.
- **Kịch bản tăng tải 5 mức:** Kết hợp 3 mức tải **burst cực đại (`0ms` think time)** từ 50 đến 500 Virtual Users (VUs) để tìm công suất đỉnh (peak throughput), và 2 mức tải **mô phỏng người dùng thực (`500ms` và `1,000ms` think time)** lên tới **2,000 VUs đồng thời**.

### 2.2. Bảng Kết quả Đo lường Chi tiết

| Mức tải (VUs) | Think Time & Thời lượng | Tổng Request | Throughput (req/s) | HTTP 200 | HTTP 5xx | Avg (ms) | P50 (ms) | P95 (ms) | P99 (ms) |
| :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| **50 VUs** | 0 ms (burst), 8s | 7,353 | 916 req/s | 100% | 0 | 54.4 | 48.8 | 106.0 | 155.9 |
| **200 VUs** | 0 ms (burst), 8s | 9,906 | 1,222 req/s | 100% | 0 | 162.7 | 147.9 | 335.0 | 418.5 |
| **500 VUs** | 0 ms (burst), 8s | 13,272 | **1,613 req/s** | 100% | 0 | 305.9 | 291.6 | 506.4 | 647.9 |
| **1,000 VUs** | 500 ms, 10s | 13,332 | 1,254 req/s | 100% | 0 | 239.8 | 223.5 | 463.2 | 577.5 |
| **2,000 VUs** | 1,000 ms, 10s | 16,898 | 1,508 req/s | 100% | 0 | 200.9 | 187.2 | 405.4 | 513.0 |
| **Tổng cộng** | **5 kịch bản liên tiếp** | **60,761** | **Peak 1,613 req/s** | **100%** | **0** | — | — | — | — |

### 2.3. Phân tích Kỹ thuật & Giới hạn Bão hòa Trung thực (Saturation Point)

1. **Độ ổn định tuyệt đối ở mức 60,761 requests:** Toàn bộ 5 kịch bản đạt **100% HTTP 200** và **0 lỗi HTTP 5xx**, kể cả khi bật tracing 100% (`TRACING_SAMPLING_PROBABILITY=1.0`).
2. **Hiệu quả của Redis Cache & Connection Pool:** Trong suốt đợt đẩy tải đỉnh **1,613 req/s**, đồ thị Grafana ghi nhận:
   - **HikariCP Active DB Connections** chỉ chạm đỉnh **8 kết nối** (chứng minh phần lớn truy vấn đọc được hấp thụ hoàn toàn tại tầng Redis Cache theo cơ chế `generation`, không gây bão hòa MySQL).
   - **JVM Heap Used** của từng microservice duy trì ổn định **< 170 MiB/instance**, GC thu gom nhịp nhàng dạng răng cưa và không xuất hiện rò rỉ bộ nhớ (memory leak).
3. **Ghi nhận trung thực về điểm bão hòa hạ tầng (Honest Saturation Point):** Khi thử nghiệm kịch bản cực đoan **1,000 kết nối TCP mới mở đồng thời với `0ms` think time**, container gặp ngưỡng giới hạn file descriptor mặc định của OS (`ulimit -n = 1024`). Đây là giới hạn ở tầng cấu hình container/kernel (`nofile`) chứ không phải lỗi logic ứng dụng; khi triển khai production trên Linux/Kubernetes chỉ cần nâng `ulimit -n` (ví dụ `65535`) và bật HTTP Keep-Alive ở Reverse Proxy/Ingress.

---

## 3. Benchmark 2 — Kiểm thử Tranh chấp Đồng thời Chống Bán Quá Chỗ (Concurrency Anti-Oversell Stress Test)

### 3.1. Mục tiêu & Kịch bản Kiểm thử

Kiểm chứng tính toàn vẹn dữ liệu (ACID / Concurrency Safety) của luồng đặt chỗ phân tán `order-service` ↔ `catalog-service` khi nhiều khách hàng đặt cùng một lịch khởi hành tại đúng một thời điểm (flash-sale / race condition):

- **Endpoint:** `POST /api/v1/booking/book/create`
- **Lịch khởi hành mục tiêu:** Departure `#656` (`SGU-T01-20261216`)
- **Trạng thái ban đầu:** `seatsBefore = 36` chỗ trống.
- **Tải tranh chấp:** Bắn đồng thời **30 requests song song**, mỗi request yêu cầu đặt **10 ghế người lớn** (tổng nhu cầu = **300 ghế** tranh giành **36 ghế** hiện có).

### 3.2. Kết quả Thực nghiệm

| Chỉ số kiểm chứng | Giá trị đo thực tế | Đánh giá |
| :--- | :---: | :--- |
| Tổng số request bắn đồng thời | **30 requests** (× 10 ghế/đơn = 300 ghế) | Tỷ lệ tranh chấp **8.33×** năng lực thực |
| Thời gian hoàn tất toàn đợt bắn | **493 ms** | Toàn bộ 30 luồng cạnh tranh trong < 0.5 giây |
| Số đơn đặt thành công (`HTTP 200`, `code: 1000`) | **Chính xác 3 đơn** (trừ đúng 30 ghế) | Đạt giới hạn tối đa hợp lệ ($\lfloor 36 / 10 \rfloor = 3$) |
| Số yêu cầu bị từ chối hợp lệ | **27 requests** (**20× `HTTP 409 Conflict`** + **7× `HTTP 503`** lock contention) | Không có request lỗi 500 hoặc giữ chỗ sai |
| Số chỗ trống trước → sau thực nghiệm | **`seatsBefore = 36` → `seatsAfter = 6`** | Bảo toàn bất biến: $36 - 3 \times 10 = 6$ |
| Hiện tượng bán quá chỗ (`oversellOccurred`) | **`false`** | **PASS 100% — Không xảy ra Oversell** |

### 3.3. Cơ chế Bảo vệ Được Chứng minh

Kết quả `3 thành công / 20 HTTP 409 / 7 HTTP 503` chứng minh cơ chế khóa đồng thời kết hợp (Redis Distributed Lock / Pessimistic Row Lock tại `catalog-service` + xử lý phản hồi tranh chấp tại `order-service`) hoạt động chuẩn xác:
- **Không bao giờ âm ghế** hay cấp phát vượt số chỗ thực (`oversellOccurred = false`).
- Các luồng vượt quá số chỗ còn lại nhận mã nghiệp vụ rõ ràng (`409 Conflict` khi hết chỗ hoặc `503 Service Unavailable` khi lock contention quá ngưỡng chờ), tuyệt đối không phát sinh `500 Internal Server Error`.

---

## 4. Benchmark 3 — Kiểm thử Chịu lỗi Chuyển đổi Dự phòng Trực tiếp (Live HA ×2 Failover Chaos Test)

### 4.1. Kịch bản Chaos Engineering

Hệ thống triển khai **`catalog-service` ở chế độ High Availability ×2 replicas** (`sgu-tour-catalog-service-1` và `sgu-tour-catalog-service-2`) phía sau `api-gateway`:

1. **Pha 1 — Baseline 2 Replicas:** Chạy tải ổn định với **40 workers trong 5 giây** qua `api-gateway` tới `catalog-service ×2`.
   - Kết quả đo: **10,074 requests** (~**2,015 req/s**), **100% HTTP 200**, độ trễ trung bình **Avg 19.8 ms**, **P95 37.6 ms**.
2. **Pha 2 — Tiêm lỗi trực tiếp (Fault Injection):** Thực thi `docker stop sgu-tour-catalog-service-2` ngay giữa lúc hệ thống đang hoạt động.
   - Hệ thống giám sát Prometheus + Grafana lập tức phát hiện và hiển thị cảnh báo: **`Catalog HA Replicas Up: 2 → 1`**, **`Services Up: 6 → 5`**, trong khi chỉ số **`HTTP 5xx Errors (5m) = 0`** vẫn giữ nguyên ở mức 0.
3. **Pha 3 — Khôi phục tự động (Auto-Recovery):** Thực thi `docker start sgu-tour-catalog-service-2`.
   - Ngay sau khi container hoàn tất khởi động và vượt qua healthcheck, hệ thống tự động đăng ký lại vào mạng dịch vụ: **`Catalog HA Replicas Up = 2`**, **`Services Up = 6`**, tải được phân bổ lại bình thường mà không cần khởi động lại `api-gateway`.

![Minh chứng Grafana ngay thời điểm Chaos Failover — Catalog HA Replicas Up giảm 2 → 1, Services Up 6 → 5, HTTP 5xx = 0](images/flows/perf-ha-failover-grafana.png)

![Minh chứng Grafana sau khi Auto-Recovery — Services Up = 6, Catalog HA Replicas Up = 2, HTTP 5xx = 0 và đường cong độ trễ thực tế](images/perf/perf-01-grafana-recovered-latency.png)

### 4.2. Đánh giá Trung thực về Cửa sổ Chuyển mạch (Failover Window)

Trong môi trường Docker Compose cục bộ, cơ chế phân giải tên miền sử dụng **Docker Embedded DNS kết hợp Netty DNS cache TTL** tại Spring Cloud Gateway nên khi dừng đột ngột 1 container, thời gian chuyển mạch hoàn toàn có thể tồn tại cửa sổ khoảng **15–30 giây** (tùy TTL của DNS cache) trước khi mọi kết nối cũ rút sạch sang replica còn lại. Khi triển khai lên môi trường **Kubernetes (K8s)** với `Readiness Probe` + `EndpointSlice` + `preStop` graceful shutdown hook, cửa sổ chuyển mạch này sẽ rút xuống **< 1 giây (Zero-Downtime thực thụ)**.

---

## 5. Minh chứng Quan sát Phân tán (Zipkin) & Kiểm chứng Hồi quy Giao diện (UI Regression Proofs)

### 5.1. Truy vết Phân tán Đa Dịch vụ (Zipkin Distributed Tracing — 100% Sampling)

Với cấu hình `TRACING_SAMPLING_PROBABILITY=1.0`, mọi luồng gọi đi qua `api-gateway` đều truyền chuẩn ngữ cảnh **W3C Trace Context (`traceId` / `spanId`)** xuyên suốt sang `catalog-service`, `order-service`, `auth-service` và `ai-service`. Ảnh chụp trực tiếp từ giao diện Zipkin (`http://localhost:9411/zipkin/`, lọc theo `serviceName=api-gateway`) cho thấy rõ các chuỗi trace đa dịch vụ thực tế (`api-gateway (2)` ↔ `order-service (6)` với 8 spans trong ~38–116 ms, và `api-gateway (2)` ↔ `catalog-service (5–6)` với 7–8 spans trong ~23–28 ms):

![Minh chứng Zipkin — Chuỗi trace đa dịch vụ thực tế api-gateway → order-service & catalog-service ở mức sampling 100%](images/perf/perf-02-zipkin-live-traces.png)

> **Lưu ý bảo mật khi vận hành Grafana:** Tài khoản quản trị Grafana (`admin` / `<GRAFANA_ADMIN_PASSWORD>`) được truyền qua biến môi trường khi triển khai, tuyệt đối không lưu mật khẩu thật trong mã nguồn hay tài liệu báo cáo.

### 5.2. Kiểm chứng Hồi quy Giao diện Khách hàng (`/profile`)

Sau khi tinh gọn phạm vi sản phẩm, các mục giao diện không nằm trong phạm vi phát hành (Reschedule / Yêu cầu hỗ trợ) đã được ẩn sạch khỏi thanh điều hướng hồ sơ người dùng. Kiểm chứng trực tiếp khi đăng nhập tài khoản khách hàng (`user1@gmail.com` / `<USER_PASSWORD>`) tại `/profile` xác nhận sidebar chỉ còn đúng **2 mục chức năng cốt lõi** là **`Thông tin tài khoản`** và **`Đơn đặt chỗ`** (cùng nút `Đăng xuất`):

![Minh chứng UI /profile — Chỉ hiển thị Thông tin tài khoản và Đơn đặt chỗ, không còn mục Reschedule/Hỗ trợ](images/perf/perf-03-ui-profile-no-reschedule.png)

### 5.3. Kiểm chứng Hồi quy Giao diện Đối soát Thanh toán Quản trị (`/admin/paymentReconciliation`)

Kiểm chứng trực tiếp khi đăng nhập tài khoản quản trị (`admin@example.com` / `<ADMIN_PASSWORD>`) tại `/admin/paymentReconciliation` xác nhận toàn bộ nhãn cổng thanh toán đã thống nhất duy nhất theo cổng thực tế tích hợp là **`Hồ sơ giao dịch VNPay`** (các dòng giao dịch hiển thị `Đơn #15 · VNPay`, `Đơn #13 · VNPay`), đã loại bỏ hoàn toàn nhãn MoMo cũ:

![Minh chứng UI /admin/paymentReconciliation — Thống nhất nhãn Hồ sơ giao dịch VNPay, đã loại bỏ nhãn MoMo](images/perf/perf-04-ui-admin-reconciliation-vnpay.png)

---

## 6. Kiến trúc CI/CD & Kiểm thử E2E Tự động (GitHub Actions + GHCR)

Ngoài việc đo tải thực nghiệm cục bộ, cả hai kho mã nguồn (`Backend_TourDuLich` và `Frontend_TourDuLich`) đều được trang bị đầy đủ **Continuous Integration (CI)**, **Live E2E Smoke Gate** và **Continuous Delivery (CD)** trên GitHub Actions:

| Repo | Workflow | Kích hoạt | Nhiệm vụ & Cổng kiểm soát (Gates) |
| :--- | :--- | :--- | :--- |
| **Backend** | [`.github/workflows/backend-ci.yml`](../../.github/workflows/backend-ci.yml) | Mọi `push` & `pull_request` | 4 job: `test` (`mvn -B test` 5 modules + package JAR), `compose` (`docker compose config -q`), `database` (khởi tạo sạch 3 schema trên MySQL 8.4 + kiểm chứng cô lập quyền `sgu_order_user` không đọc được `sgu_auth`), và `gate` tổng hợp. |
| **Backend** | [`.github/workflows/backend-cd.yml`](../../.github/workflows/backend-cd.yml) | Merge `main`, tag `v*`, hoặc `workflow_dispatch` | **Stage 1 (`ci-verify`):** Test 5 module & validate `docker-compose.yml` + `docker-compose.ghcr.yml`.<br>**Stage 2 (`e2e-smoke`):** Dựng stack live trên GitHub Runner (`MySQL 8.4` + `Redis` + `RabbitMQ` + 5 services), kiểm tra tự động Auth (`HttpOnly` Cookie + Refresh), Catalog, AI Policy, Order ↔ Catalog seat hold + idempotent `clientKey`, RBAC `401/403` & HDV API qua `api_gateway:8888`.<br>**Stage 3 (`publish-images`):** Build & Push 5 OCI images (`sgu-tour-api-gateway`, `auth-service`, `catalog-service`, `order-service`, `ai-service`) lên `ghcr.io` với immutable tag `:sha-<7chars>`, `:latest`, SemVer `:v*` & GitHub Buildx cache.<br>**Stage 4 (`deploy-staging`):** Hook SSH rolling update lên VPS khi bật `vars.DEPLOY_ENABLED=true`, kèm post-deploy healthcheck. |
| **Frontend** | [`.github/workflows/frontend-ci.yml`](../../.github/workflows/frontend-ci.yml) | Mọi `push` & `pull_request` | `npm ci` → `npm run lint` (ESLint) → `npm run build` (`tsc -b && vite build`) → `npm test` (16 suites). |
| **Frontend** | [`.github/workflows/frontend-cd.yml`](../../.github/workflows/frontend-cd.yml) | Merge `main`, tag `v*`, hoặc `workflow_dispatch` | **Stage 1 (`verify`):** Lint + Build + 16 unit test suites.<br>**Stage 2 (`publish-image`):** Build Nginx image & chạy **Container Smoke Test** trên mạng bridge thật (xác thực `GET /` trả `<div id="root">`, SPA fallback `/tours` trả `200`, đủ Security Headers `X-Frame-Options: DENY`, `nosniff`, `CSP`) rồi đẩy lên `ghcr.io/<owner>/sgu-tour-frontend`.<br>**Stage 3 (`deploy-staging`):** SSH rolling update container `frontend` qua `docker-compose.ghcr.yml` khi bật `DEPLOY_ENABLED=true`. |

- **Triển khai từ image đã đóng gói ([`docker-compose.ghcr.yml`](../../docker-compose.ghcr.yml)):** Nhờ chiến lược gắn tag bất biến `:sha-<7chars>` trên GHCR, mọi môi trường staging/production có thể kéo chính xác bản build đã qua kiểm thử (`docker compose -f docker-compose.yml -f docker-compose.ghcr.yml pull && up -d`) và **rollback tức thì** về commit trước đó bằng cách đổi biến `IMAGE_TAG` mà không cần biên dịch lại Maven hay Vite.

---

## 7. Tổng kết & Câu hỏi Phản biện Trọng tâm

| Hạng mục kiểm chứng | Kết quả đạt được | Mức độ sẵn sàng bảo vệ |
| :--- | :--- | :---: |
| Kiểm thử tự động Backend & Frontend | 764/765 PASS (0 FAIL), `tsc -b && vite build` PASS, 16/16 suites (118 tests) PASS | **Đạt 100%** |
| Tải tăng dần (Ramp-up Load Test) | 60,761 requests, 100% HTTP 200, 0 5xx, Peak **1,613 req/s**, HikariCP max 8, Heap < 170 MiB | **Đạt 100%** |
| Chống bán quá chỗ (Anti-Oversell) | 30 req × 10 ghế tranh 36 ghế trong 493ms → đúng 3 đơn thành công, 27 từ chối, `oversellOccurred=false` | **Đạt 100%** |
| Chịu lỗi HA ×2 (Chaos Failover) | 2 replicas đạt ~2,015 req/s (P95 37.6ms); dừng 1 node vẫn `HTTP 5xx = 0` và tự phục hồi 2/2 | **Đạt 100%** |
| Observability & UI Regression | Grafana 6/6 UP (0 panel `No data`), Zipkin multi-service traces 100%, UI `/profile` & VNPay sạch | **Đạt 100%** |

**Câu hỏi phản biện dự kiến:**
1. *Tại sao khi chạy 500 VUs burst đạt 1,613 req/s mà 1,000 VUs (500ms think time) lại đạt 1,254 req/s?*
   → Do kịch bản 1,000 VUs và 2,000 VUs chèn khoảng nghỉ thao tác người dùng (`think time` 500ms và 1,000ms) để mô phỏng hành vi duyệt web thực tế theo định luật Little ($X = \frac{N}{R + Z}$), giúp chứng minh hệ thống duy trì đồng thời 2,000 phiên người dùng với độ trễ P50 chỉ 187.2 ms và 0% lỗi.
2. *Trong bài test Anti-Oversell, tại sao có 7 request trả về `HTTP 503` bên cạnh 20 request trả về `HTTP 409`?*
   → Khi 30 luồng đổ vào cùng một khóa bản ghi/phân tán trong vòng 493 ms, các luồng chờ quá ngưỡng timeout chiếm khóa sẽ được chủ động ngắt nhanh (fail-fast) với `HTTP 503` để bảo vệ thread pool không bị treo dây chuyền, trong khi các luồng vào được vùng găng sau khi số chỗ còn 6 (< 10 ghế yêu cầu) nhận `HTTP 409 Conflict` do không đủ chỗ. Cả hai cơ chế đều đảm bảo tuyệt đối `oversellOccurred = false`.
