# Bộ kiểm thử Hiệu năng & Điểm gãy Chịu tải (SGU Tour Performance Suite)

Thư mục này chứa các script Node.js 20 chuẩn hóa (không phụ thuộc thư viện ngoài) để đo đạc thực nghiệm qua đúng đường đi mạng thực tế **Client → Nginx (`:80`) → API Gateway (`:8888`) → Microservices (`auth`, `catalog ×2`, `order`) → Redis / MySQL**.

## Định nghĩa chuẩn SLA & Điểm gãy (Breaking Point)
- **Ngưỡng chịu tải tối đa đạt SLA (Max Safe Capacity):** Bậc tải (Concurrency / VUs) cao nhất vẫn duy trì **`P95 <= 500ms`** VÀ **`Error Rate < 1%`**.
- **Điểm gãy hệ thống (Breaking Point):** Bậc tải đầu tiên vượt ngưỡng **`P95 > 1,000ms`** HOẶC **`Error Rate >= 1%`**, đi kèm `docker stats` để chỉ rõ thành phần cổ chai (Bottleneck).

## Các kịch bản đo

1. **Mixed-Traffic Stress & Breakpoint Test (`bench-mixed-breakpoint.mjs`)**
   - Phân bổ tải hỗn hợp: **50%** Search (`GET /api/v1/search/tours`), **35%** Tour Detail (`GET /api/v1/tour/tours/{id}`), **10%** Auth Profile (`GET /api/v1/auth/users/{id}`), **5%** Order History (`GET /api/v1/booking/book/history`).
   - Tăng dần `20 → 50 → 100 → 200 → 400 → 600 → 800 → 1200` VUs (0ms think time) cho tới khi xác định rõ cả SLA ceiling lẫn Breaking Point.
   ```bash
   node e2e_tests/perf/bench-mixed-breakpoint.mjs
   ```

2. **Redis Cache Hit vs Cache Miss (`bench-cache-hit-vs-miss.mjs`)**
   - Đo độ trễ & thông lượng khi xóa cache Redis (Cold Miss → truy vấn MySQL FULLTEXT) so với khi cache đã ấm (Warm Redis Hit).
   ```bash
   node e2e_tests/perf/bench-cache-hit-vs-miss.mjs
   ```

3. **Write & Security Bottleneck (`bench-write-bottleneck.mjs`)**
   - Đo chi phí **BCrypt + `LoginRateLimitFilter` (`20 req/min/IP → HTTP 429`)** khi 30 luồng đăng nhập đồng thời.
   - Tùy chọn `--run-oversell=<departureId>` để bắn 30 đơn × 10 ghế đồng thời kiểm chứng khóa dòng chống bán quá chỗ.
   ```bash
   node e2e_tests/perf/bench-write-bottleneck.mjs
   ```

> **Lưu ý:** Sau khi chạy `bench-write-bottleneck.mjs`, bộ giới hạn đăng nhập (`20 lần/phút/IP`) sẽ chặn IP máy vừa test trong ~60 giây. Chờ 1 phút trước khi đăng nhập lại bằng trình duyệt.
