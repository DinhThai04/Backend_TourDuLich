# 06. BÁO CÁO KIỂM THỬ TỰ ĐỘNG, ĐO LƯỜNG HIỆU NĂNG, ĐIỂM GÃY & CỔ CHAI (TEST & PERFORMANCE EVIDENCE REPORT)

> Tài liệu tổng hợp toàn bộ bằng chứng kiểm thử tự động (Backend & Frontend), **thực nghiệm chịu tải đa kịch bản tìm ngưỡng SLA & Điểm gãy hệ thống (Breaking Point)** qua đúng luồng mạng thực tế **Client → Nginx (`:80`) → API Gateway (`:8888`) → Microservices (`auth`, `catalog ×2`, `order`) → Redis / MySQL**, kiểm chứng giá trị Redis Cache (Hit vs Miss), cổ chai ghi/bảo mật (BCrypt Rate-Limit & Anti-Oversell Lock), chịu lỗi HA ×2 (Chaos Failover), cùng kiến trúc CI/CD & E2E tự động.
>
> Bộ script đo tải được lưu chuẩn hóa tại [`e2e_tests/perf/`](../../e2e_tests/perf/README.md) để bất kỳ thành viên nào cũng có thể tái lập phép đo bằng một câu lệnh Node.js 20.

---

## 1. Tổng quan Kết quả Kiểm thử Tự động (Automated Test Suite)

| Thành phần | Công cụ / Lệnh kiểm chứng | Tổng số kiểm thử | Kết quả | Phạm vi bao phủ |
| :--- | :--- | :---: | :---: | :--- |
| **Backend (`Backend_TourDuLich`)** | `mvn -B test` trên 5 modules (`api_gateway`, `auth-service`, `catalog-service`, `order-service`, `ai-service`) | **765 tests** | **764 PASS / 0 FAIL / 1 SKIPPED** | JWT/RBAC, rate-limit, Redis cache generation, anti-oversell lock, outbox/inbox, VNPay HMAC-SHA512, AI guardrails |
| **Frontend (`Frontend_TourDuLich`) — Typecheck & Build** | `tsc -b && vite build` | 0 lỗi biên dịch | **PASS (0 errors)** | Kiểm tra chặt TypeScript strict và đóng gói production bundle |
| **Frontend (`Frontend_TourDuLich`) — Unit & Component** | `npm test` (16 suites) | **118 tests** | **16/16 suites — 118/118 PASS** | Auth/refresh đa tab, tìm kiếm, giữ chỗ, đối soát VNPay và phân quyền UI |

---

## 2. Benchmark 1 — Đo Ngưỡng Chịu tải Tối đa (SLA), Điểm Gãy (Breaking Point) & Giá trị Redis Cache

### 2.1. Định nghĩa chuẩn SLA & Điểm gãy thực nghiệm

Để tránh báo cáo chung chung chỉ dừng ở *"tăng tải chỉ thấy ping lên"*, hệ thống được đánh giá theo **2 mốc kỹ thuật rõ ràng** (`TRACING_SAMPLING_PROBABILITY=0.2`, bắn tải qua **Nginx `:80`**):
- **Ngưỡng chịu tải tối đa đạt SLA (Max Safe Capacity):** Bậc tải (Concurrency / VUs) cao nhất còn giữ đồng thời **`P95 <= 500ms`** VÀ **`Error Rate < 1%`**.
- **Điểm gãy hệ thống (True Breaking Point):** Bậc tải đầu tiên vượt **`P95 > 1,000ms`** HOẶC **`Error Rate >= 1%`**, kết hợp `docker stats` và trạng thái socket để chỉ đích danh thành phần nghẽn cổ chai (**Bottleneck**).

### 2.2. Kịch bản 1A — Mixed-Traffic Stress & Breaking Point (`bench-mixed-breakpoint.mjs`)

- **Phân bổ tải hỗn hợp sát hành vi thật:** **50%** Tìm kiếm tour (`/api/v1/search/tours/search`), **35%** Xem chi tiết tour (`/api/v1/tour/tours/{1..15}`), **10%** Đọc hồ sơ người dùng (`/api/v1/auth/users/3`), **5%** Lịch sử đặt chỗ (`/api/v1/booking/book/history`).
- **Chế độ bắn tải:** Tăng bậc liên tục với **`0ms` think time** (ép tải liên hoàn không nghỉ, 10s mỗi bậc, nghỉ 2s giữa các bậc).

| Bậc tải (VUs) | Tổng Request | Thông lượng (RPS) | Thành công (`200`) | Lỗi `502` | Error Rate | Avg (ms) | P50 (ms) | **P95 (ms)** | P99 (ms) | Đánh giá SLA (`P95<=500, Err<1%`) |
| :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :--- |
| **20 VUs** | 7,868 | 779 req/s | 7,868 | 0 | 0.00% | 25.5 | 12.3 | **163.6** | 252.4 | **PASS SLA** |
| **50 VUs** | 10,302 | **1,018 req/s** | 10,302 | 0 | 0.00% | 48.7 | 28.3 | **132.9** | 402.4 | **PASS SLA (Max Safe Capacity)** |
| **100 VUs** | 7,218 | 709 req/s | 7,218 | 0 | 0.00% | 139.4 | 76.8 | **524.1** | 2,260.6 | **Vượt SLA P95** (Cổ chai `order-service`) |
| **200 VUs** | 18,923 | 1,877 req/s | 2,821 | 16,102 | **85.09%** | 105.9 | 67.2 | 235.4 | 2,174.1 | **BREAKING POINT #1 (`Nginx TIME_WAIT`)** |
| **400 VUs** | 29,865 | 2,943 req/s | 1 | 29,864 | **100.00%** | 134.5 | 93.5 | 227.2 | 2,209.9 | **Bão hòa hoàn toàn (`28,231 TIME_WAIT`)** |

#### Phân rã độ trễ từng Endpoint & Tài nguyên Container (`docker stats`)

| Endpoint (Tỷ trọng) | P95 tại 20 VUs | P95 tại 50 VUs | **P95 tại 100 VUs** | Nhận định kỹ thuật |
| :--- | :---: | :---: | :---: | :--- |
| **Search (`50%`)** | 16.2 ms | 64.4 ms | 144.7 ms | Nhanh ổn định nhờ Redis Cache (`catalog ×2`) |
| **Tour Detail (`35%`)** | 34.6 ms | 98.0 ms | 216.1 ms | Ổn định dưới 220 ms khi chạy 2 replicas |
| **Auth Profile (`10%`)** | 49.1 ms | 75.5 ms | 118.6 ms | Đọc nhẹ theo PK trên `sgu_auth` |
| **Order History (`5%`)** | **473.6 ms** | **482.9 ms** | **2,540.5 ms** | **Cổ chai ứng dụng đầu tiên (`order-service`)** |

#### Chỉ đích danh 2 Cổ chai (Bottlenecks) & Cách mở rộng Production

1. **Cổ chai 1 (Tầng Ứng dụng tại `100 VUs` burst — vượt SLA P95 `524.1ms`):**
   - Trong khi 3 luồng Search/Detail/Auth giữ P95 ở mức `118–216 ms`, API lịch sử đơn **`GET /api/v1/booking/book/history`** của `order-service` (chạy 1 replica, tổng hợp nhiều bảng booking/customer/payment/pickup trên MySQL) nhảy vọt lên **`Avg 778.6 ms` / `P95 2,540.5 ms`**, kéo P95 tổng hệ thống vượt 500 ms.
   - *Hướng khắc phục:* Bổ sung chỉ mục composite theo `(account_id, created_at DESC)`, cache phân trang ngắn hạn hoặc scale ngang `order-service` (các `@Scheduled` đã có ShedLock sẵn sàng).
2. **Cổ chai 2 (Tầng Hạ tầng Reverse Proxy tại `200 VUs` burst — Breaking Point `HTTP 502`):**
   - Tại thời điểm gãy (`200–400 VUs`), `docker stats` chứng minh các backend vẫn còn dư tài nguyên (`api_gateway` CPU `0.29%`, `catalog` `0.37%–1.28%`, `auth` `0.62%`, `order` `0.91%`, `mysql` `0.69%`), và **Grafana báo `HTTP 5xx Errors = 0` trên toàn bộ 5 Spring service**.
   - Tuy nhiên, kiểm tra socket trong container Nginx (`sgu-tour-frontend-1`) cho thấy **`28,231` kết nối ở trạng thái `TIME_WAIT`** (bằng đúng dải port tạm `ip_local_port_range = 32768..60999`). Nguyên nhân gốc: cấu hình `location /api/` trong `Frontend_TourDuLich/nginx.conf` dùng `set $api_gateway_upstream http://api_gateway:8888; proxy_pass ...; proxy_set_header Connection 'upgrade';` **không dùng `upstream { keepalive 64; }` + `Connection ""`**, khiến Nginx mở 1 TCP socket mới tới `api_gateway` cho mỗi request và giữ socket `TIME_WAIT` suốt 60 giây. Khi vượt **~28,231 request trong cửa sổ 60s (`~470 req/s` duy trì liên tục)**, Linux trả `errno 99: Address not available` làm Nginx trả `502 Bad Gateway`.
   - *Hướng khắc phục:* Dùng `upstream api_gateway_pool { server api_gateway:8888; keepalive 64; }` kèm `proxy_set_header Connection "";` (hoặc đặt Ingress/ALB phía trước nhiều Nginx/Gateway instance) sẽ loại bỏ hoàn toàn giới hạn port tạm `TIME_WAIT`.

```mermaid
xychart-beta
    title "Mixed-Traffic Stress Test qua Nginx (:80) — Throughput (RPS) & P95 Latency (ms)"
    x-axis ["20 VUs", "50 VUs (Max SLA)", "100 VUs (Order Bottleneck)", "200 VUs (Nginx Break)", "400 VUs"]
    y-axis "Throughput (req/s) / P95 (ms)" 0 --> 3100
    bar [779, 1018, 709, 1877, 2943]
    line [163.6, 132.9, 524.1, 235.4, 227.2]
```

![Minh chứng Grafana tại thời điểm Mixed-Traffic Breaking Point — Order Service Latency tăng cao nhất (>50ms Avg) và Backend Spring 5xx = 0 trong khi Nginx trả 502 do TIME_WAIT](images/perf/perf-05-mixed-breaking-point-grafana.png)

### 2.3. Kịch bản 1B — Công suất đọc đỉnh đơn luồng (`GET /api/v1/tour/tours/15` qua Gateway)

Khi loại bỏ endpoint nặng `order-service` và giới hạn `TIME_WAIT` của Nginx (chỉ đo luồng đọc chi tiết tour có **Redis Cache + 2 replicas `catalog-service`** trực tiếp qua `api_gateway:8888`, bật `TRACING_SAMPLING_PROBABILITY=1.0`):

| Mức tải (VUs) | Think Time & Thời lượng | Tổng Request | Throughput (req/s) | HTTP 200 | HTTP 5xx | P50 (ms) | P95 (ms) |
| :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| **50 VUs** | 0 ms (burst), 8s | 7,353 | 916 req/s | 100% | 0 | 48.8 | 106.0 |
| **200 VUs** | 0 ms (burst), 8s | 9,906 | 1,222 req/s | 100% | 0 | 147.9 | 335.0 |
| **500 VUs** | 0 ms (burst), 8s | 13,272 | **1,613 req/s** | 100% | 0 | 291.6 | 506.4 |
| **1,000 VUs** | 500 ms (user thật), 10s | 13,332 | 1,254 req/s | 100% | 0 | 223.5 | 463.2 |
| **2,000 VUs** | 1,000 ms (user thật), 10s | 16,898 | 1,508 req/s | 100% | 0 | 187.2 | 405.4 |

> **Kết luận chuẩn xác khi trả lời hội đồng:** Hệ thống đạt **Max Safe Capacity = 50 VUs burst liên hoàn (`1,018 req/s`, `P95 = 132.9ms`)** trên tải hỗn hợp (tương đương **~1,500–2,000 người dùng thật** đang duyệt web có think time `1,000ms`), và giữ **0 lỗi Backend (`HikariCP max 8`, `Heap < 170 MiB`)** nhờ Redis hấp thụ tải đọc.

### 2.4. Kịch bản 1C — Thực nghiệm So sánh Redis Cache Hit vs Cache Miss (`bench-cache-hit-vs-miss.mjs`)

Xóa sạch Redis (`FLUSHALL`) và chạy đúng endpoint tìm kiếm có lọc `GET /api/v1/search/tours/search?q=...&basePrice=...&departureDate=...` với 600 tổ hợp bộ lọc khác nhau (bắt buộc **Cache Miss** phải truy vấn MySQL 8.4 FULLTEXT) so với **Warm Redis Cache Hit**:

| Chế độ đo | Số lượng Request | Throughput (req/s) | Avg (ms) | P50 (ms) | **P95 (ms)** | Mức cải thiện (Redis vs MySQL) |
| :--- | :---: | :---: | :---: | :---: | :---: | :--- |
| **Cold Cache Miss (1 VU — MySQL)** | 40 | 188 req/s | 5.18 | 3.17 | **20.78** | Baseline |
| **Warm Cache Hit (1 VU — Redis)** | 40 | **400 req/s** | **2.44** | **2.29** | **3.39** | Nhanh hơn **2.12× Avg** / **6.13× P95** |
| **Cold Cache Miss (20 VUs — MySQL)** | 560 | 2,014 req/s | 9.66 | 7.85 | 18.72 | Baseline đồng thời |
| **Warm Cache Hit (20 VUs — Redis)** | 16,312 | **3,255 req/s** | **6.11** | **5.02** | **14.13** | Tăng **1.62× RPS** / nhanh hơn **1.32× P95** |
| **Warm Cache Hit (50 VUs — Redis)** | 11,248 | 1,868 req/s | 15.99 | 14.84 | 29.45 | Duy trì `< 30ms P95` dưới tải 50 VUs |

---

## 3. Benchmark 2 — Cổ chai Ghi / Bảo mật & Chống Bán Quá Chỗ (Write & Security Bottleneck)

### 3.1. Chi phí CPU BCrypt & Chặn Brute-Force Đăng nhập (`bench-write-bottleneck.mjs`)

Bắn đồng thời **30 requests `POST /api/v1/auth/users/login`** từ 1 địa chỉ IP qua Nginx `:80` để đo đồng thời 2 lớp: chi phí băm BCrypt của `auth-service` và lớp phòng thủ **`LoginRateLimitFilter`** (`20 lượt/phút/IP`) tại `api_gateway`:

| Chỉ số kiểm chứng | Kết quả đo thực tế | Ý nghĩa kỹ thuật |
| :--- | :---: | :--- |
| Tổng request bắn đồng thời (1 IP) | **30 requests** (hoàn tất trong **299 ms**) | Mô phỏng tấn công dò mật khẩu / đăng nhập hàng loạt |
| Số request qua được vào `auth-service` (`HTTP 200`) | **Chính xác 20 requests** | Khớp cấu hình `login-attempts-per-minute: 20` |
| Thời gian xử lý BCrypt (`auth-service`) | **Avg 242.1 ms / P95 296.2 ms** | BCrypt cố ý tiêu tốn CPU (~12ms/hash đơn luồng) → chặn brute-force offline; là cổ chai tự nhiên của luồng login |
| Số request bị Gateway chặn tại biên (`HTTP 429`) | **Chính xác 10 requests** (**Avg 63.8 ms**) | `LoginRateLimitFilter` cắt bỏ request dư ngay tại Gateway trước khi tốn CPU BCrypt của `auth-service` |

### 3.2. Kiểm thử Tranh chấp Đồng thời Chống Bán Quá Chỗ (Concurrency Anti-Oversell Stress Test)

Bắn đồng thời **30 requests `POST /api/v1/booking/book/create`** (mỗi đơn yêu cầu **10 ghế người lớn**, tổng cầu = **300 ghế**) vào lịch khởi hành **`#656` (`SGU-T01-20261216`)** đang còn **`36` chỗ trống**:

| Chỉ số kiểm chứng | Giá trị đo thực tế | Đánh giá |
| :--- | :---: | :--- |
| Tổng request tranh chấp đồng thời | **30 requests** (300 ghế / cung 36 ghế = **8.33×**) | Hoàn tất trong **493 ms** |
| Số đơn đặt thành công (`HTTP 200`, `code: 1000`) | **Chính xác 3 đơn** (trừ đúng 30 ghế) | Đạt trần hợp lệ ($\lfloor 36 / 10 \rfloor = 3$) |
| Số yêu cầu vượt sức chứa bị từ chối | **27 requests** (**20× `HTTP 409 Conflict`** + **7× `HTTP 503`** tranh chấp khóa) | Fail-fast bảo vệ thread pool, không có `HTTP 500` |
| Số chỗ trống trước → sau thực nghiệm | **`seatsBefore = 36` → `seatsAfter = 6`** | Bảo toàn bất biến: $36 - 3 \times 10 = 6$ |
| Hiện tượng bán quá chỗ (`oversellOccurred`) | **`false`** | **PASS 100% — Không xảy ra Oversell** |

- **Giải thích cổ chai ghi (`order-service ↔ catalog-service`):** Để đảm bảo tuyệt đối không âm ghế trong giao dịch phân tán, luồng ghi `book/create` phải thực thi khóa dòng bi quan trên `tour_departure` kết hợp lời gọi nội bộ đồng bộ và `booking_price_snapshot` (trong **493 ms** cho 30 luồng tranh chấp). Đây là sự đánh đổi có chủ đích (**Consistency > Throughput** cho thao tác ghi tài chính/giữ chỗ), tách biệt hoàn toàn với luồng đọc có Redis Cache đạt hàng nghìn RPS.

---

## 4. Benchmark 3 — Kiểm thử Chịu lỗi Chuyển đổi Dự phòng Trực tiếp (Live HA ×2 Failover Chaos Test)

Hệ thống triển khai **`catalog-service` ở chế độ High Availability ×2 replicas** (`sgu-tour-catalog-service-1` và `sgu-tour-catalog-service-2`) phía sau `api-gateway`:

1. **Pha 1 — Baseline 2 Replicas (40 workers, 5s):** **10,074 requests** (~**2,015 req/s**), **100% HTTP 200**, **Avg 19.8 ms**, **P95 37.6 ms**.
2. **Pha 2 — Tiêm lỗi trực tiếp (`docker stop sgu-tour-catalog-service-2`):** Prometheus + Grafana lập tức hiển thị **`Catalog HA Replicas Up: 2 → 1`**, **`Services Up: 6 → 5`**, **`HTTP 5xx Errors (5m) = 0`**.
3. **Pha 3 — Khôi phục tự động (`docker start sgu-tour-catalog-service-2`):** Tự động khôi phục về **`Catalog HA Replicas Up = 2`**, **`Services Up = 6`**.

![Minh chứng Grafana ngay thời điểm Chaos Failover — Catalog HA Replicas Up giảm 2 → 1, Services Up 6 → 5, HTTP 5xx = 0](images/flows/perf-ha-failover-grafana.png)

![Minh chứng Grafana sau khi Auto-Recovery — Services Up = 6, Catalog HA Replicas Up = 2, HTTP 5xx = 0 và đường cong độ trễ thực tế](images/perf/perf-01-grafana-recovered-latency.png)

> **Đánh giá trung thực về cửa sổ chuyển mạch:** Với Docker Embedded DNS + Netty DNS cache TTL trên Docker Compose cục bộ, khi tắt đột ngột 1 replica tồn tại cửa sổ chuyển mạch khoảng **15–30 giây** trước khi mọi kết nối cũ rút sạch sang replica còn lại; khi triển khai lên **Kubernetes** (`Readiness Probe` + `EndpointSlice` + `preStop`), cửa sổ này rút xuống **< 1 giây**.

---

## 5. Minh chứng Quan sát Phân tán (Zipkin) & Kiểm chứng Hồi quy Giao diện (UI Regression Proofs)

### 5.1. Truy vết Phân tán Đa Dịch vụ (Zipkin Distributed Tracing)

Khi bật `TRACING_SAMPLING_PROBABILITY=1.0`, mọi request đi qua `api-gateway` đều gắn chuẩn **W3C Trace Context (`traceId` / `spanId`)** lan truyền xuyên suốt sang `catalog-service`, `order-service`, `auth-service` và `ai-service`:

![Minh chứng Zipkin — Chuỗi trace đa dịch vụ thực tế api-gateway → order-service & catalog-service ở mức sampling 100%](images/perf/perf-02-zipkin-live-traces.png)

> **Lưu ý bảo mật:** Tài khoản quản trị Grafana (`admin` / `<GRAFANA_ADMIN_PASSWORD>`) chỉ truyền qua biến môi trường khi triển khai, tuyệt đối không lưu mật khẩu thật trong mã nguồn hay tài liệu.

### 5.2. Kiểm chứng Hồi quy Giao diện Khách hàng (`/profile`)

Sau khi tinh gọn phạm vi phát hành, các mục giao diện chưa triển khai trong đợt này (Reschedule / Yêu cầu hỗ trợ) đã được ẩn khỏi trang Hồ sơ khách hàng (`user1@gmail.com` chỉ còn đúng **`Thông tin tài khoản`** và **`Đơn đặt chỗ`**):

![Minh chứng UI /profile — Chỉ hiển thị Thông tin tài khoản và Đơn đặt chỗ, không còn mục Reschedule/Hỗ trợ](images/perf/perf-03-ui-profile-no-reschedule.png)

### 5.3. Kiểm chứng Hồi quy Giao diện Đối soát Quản trị (`/admin/paymentReconciliation`)

Màn hình Đối soát thanh toán (`admin@example.com`) đã thống nhất nhãn duy nhất theo cổng thực tế tích hợp là **`Hồ sơ giao dịch VNPay`**, loại bỏ hoàn toàn nhãn MoMo cũ:

![Minh chứng UI /admin/paymentReconciliation — Thống nhất nhãn Hồ sơ giao dịch VNPay, đã loại bỏ nhãn MoMo](images/perf/perf-04-ui-admin-reconciliation-vnpay.png)

---

## 6. Kiến trúc CI/CD & Kiểm thử E2E Tự động (GitHub Actions + GHCR)

Cả hai kho mã nguồn (`Backend_TourDuLich` và `Frontend_TourDuLich`) đều được cấu hình đầy đủ **CI**, **Live E2E Smoke Gate** và **CD**:

| Repo | Workflow | Kích hoạt | Nhiệm vụ & Cổng kiểm soát (Gates) |
| :--- | :--- | :--- | :--- |
| **Backend** | [`.github/workflows/backend-ci.yml`](../../.github/workflows/backend-ci.yml) | Mọi `push` & `pull_request` | `test` (`mvn -B test` 5 modules + JAR), `compose` (`docker compose config -q`), `database` (khởi tạo sạch 3 schema trên MySQL 8.4 + kiểm chứng cô lập quyền `sgu_order_user`), và `gate` tổng hợp. |
| **Backend** | [`.github/workflows/backend-cd.yml`](../../.github/workflows/backend-cd.yml) | Merge `main`, tag `v*`, hoặc chạy tay | **1. `ci-verify`:** Test 5 modules & validate compose.<br>**2. `e2e-smoke`:** Dựng stack live trên Runner (`MySQL 8.4` + `Redis` + `RabbitMQ` + 5 services), kiểm tra tự động Auth (`HttpOnly` Cookie + Refresh), Catalog, AI Policy, Order ↔ Catalog seat hold + idempotent `clientKey`, RBAC `401/403` & HDV API.<br>**3. `publish-images`:** Push 5 OCI images lên `ghcr.io` (`:sha-<7chars>`, `:latest`, `:v*`).<br>**4. `deploy-staging`:** SSH rolling update lên VPS khi bật `DEPLOY_ENABLED=true`. |
| **Frontend** | [`.github/workflows/frontend-ci.yml`](../../.github/workflows/frontend-ci.yml) | Mọi `push` & `pull_request` | `npm ci` → `npm run lint` → `npm run build` (`tsc -b && vite build`) → `npm test` (16 suites). |
| **Frontend** | [`.github/workflows/frontend-cd.yml`](../../.github/workflows/frontend-cd.yml) | Merge `main`, tag `v*`, hoặc chạy tay | **1. `verify`:** Lint + Build + 16 unit test suites.<br>**2. `publish-image`:** Build Nginx image & chạy **Container Smoke Test** (`GET /` trả `<div id="root">`, SPA fallback `/tours` trả `200`, đủ Security Headers) rồi đẩy `ghcr.io/<owner>/sgu-tour-frontend`.<br>**3. `deploy-staging`:** SSH cập nhật container `frontend` qua `docker-compose.ghcr.yml`. |

- Triển khai nhanh từ image đã qua kiểm thử thông qua [`docker-compose.ghcr.yml`](../../docker-compose.ghcr.yml) (hỗ trợ rollback tức thì theo immutable tag `:sha-<7chars>`).

---

## 7. Tổng kết & Câu hỏi Phản biện Trọng tâm về Hiệu năng

| Hạng mục kiểm chứng | Kết quả đo thực nghiệm | Ý nghĩa khi báo cáo |
| :--- | :--- | :--- |
| **Ngưỡng tải an toàn (SLA `P95 <= 500ms, Err < 1%`)** | **50 VUs burst = `1,018 req/s` (`P95 = 132.9ms`, `0%` lỗi)** trên tải hỗn hợp; tương đương **~1,500–2,000 user thật** (`1,000ms` think time) | Con số giới hạn trên phần cứng thực tế 1 node, không ước lượng cảm tính |
| **Điểm gãy (Breaking Point) & Bottleneck** | **100 VUs:** `order-service` `/book/history` vượt SLA (`P95 = 2,540ms`); **200 VUs (28,231 req/60s):** Nginx cạn port tạm `TIME_WAIT` trả `502` | Chỉ rõ cả cổ chai ứng dụng lẫn cổ chai cấu hình hạ tầng & cách khắc phục |
| **Giá trị Redis Cache (`Hit vs Miss`)** | **Nhanh hơn 2.12× Avg (`5.18 → 2.44ms`) và 6.13× P95 (`20.78 → 3.39ms`)** ở 1 VU; đạt **3,255 req/s** ở 20 VUs | Chứng minh Redis gánh tải đọc và giảm connection MySQL (`HikariCP max 8`) |
| **Ghi / Bảo mật (`Login` + `Booking`)** | Login: **20 BCrypt (`242ms`) + 10 bị chặn `HTTP 429` (`63.8ms`)**; Booking: **30 req × 10 ghế → đúng 3 đơn, 0 oversell** | Chứng minh cân bằng giữa an toàn dữ liệu (ACID/BCrypt) và bảo vệ hệ thống |
| **HA ×2 Chaos Failover & Tests** | `764/765` BE + `118/118` FE PASS; tắt nóng 1 replica `catalog-service` vẫn `HTTP 5xx = 0` trên Spring và tự phục hồi `2/2` | Xác nhận kiến trúc sẵn sàng cao và giám sát cảnh báo tức thì |

**Câu hỏi phản biện trọng tâm & Gợi ý trả lời:**
1. *"Làm sao nhóm xác định giới hạn chịu tải tối đa thay vì chỉ nói ping tăng lên 400ms?"*
   → Nhóm định nghĩa SLA chuẩn (**`P95 <= 500ms` và `Error Rate < 1%`**), chạy tải hỗn hợp tăng dần (`20 → 400 VUs` burst qua Nginx `:80`). Hệ thống đạt **Max Safe Capacity = 50 VUs burst (`1,018 req/s`, `P95 = 132.9ms`)**; tới **100 VUs** chỉ số `P95` vượt 500ms do `order-service` (`2,540ms`), và tới **200 VUs** (~28,231 kết nối tích lũy/60s) xuất hiện **Breaking Point thật (`85.09% HTTP 502`)** do container Nginx hết port tạm `TIME_WAIT`.
2. *"Tại sao 5 Spring service vẫn báo 0% lỗi `5xx` trên Grafana trong khi client lại nhận `502` tại 200 VUs?"*
   → Vì Nginx hiện cấu hình `proxy_pass` qua biến runtime không bật `upstream keepalive`, dẫn đến mở kết nối TCP mới cho mỗi request và tích tụ đủ `28,231` socket `TIME_WAIT` trên container Nginx (`ip_local_port_range 32768..60999`). Kết nối chưa tới được `api_gateway` nên Nginx tự trả `502`, chứng minh cổ chai nằm ở cấu hình giữ kết nối Reverse Proxy chứ không phải JVM bị sập.
3. *"Để mở rộng vượt qua ngưỡng 1,018 req/s và khắc phục 2 cổ chai trên thì nhóm làm gì?"*
   → (1) Bật `upstream keepalive` (`Connection ""`) trong `nginx.conf` để tái sử dụng TCP socket giữa Nginx và `api_gateway`, loại bỏ lỗi `TIME_WAIT`; (2) Tối ưu truy vấn + index/cache cho `/booking/book/history` và scale `order-service` tương tự `catalog-service ×2` (các worker nền đã gắn ShedLock trên Redis).
