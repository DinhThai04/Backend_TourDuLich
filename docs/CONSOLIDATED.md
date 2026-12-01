# SGU Tour · stack hợp nhất M4

`compose.consolidated.yml` chạy năm ứng dụng backend và Nginx frontend trên một mạng Docker riêng.

| Ứng dụng | Đích nội bộ |
| --- | --- |
| Gateway | `api_gateway:8888` |
| Auth và Socket.IO | `auth-service:8080`, `auth-service:8099` |
| Catalog gồm Tour, Pricing, File, Search | `catalog-service:8082` |
| Order gồm Booking, Payment, Invoice, Notification, Reporting | `order-service:8081` |
| AI | `ai-service:8091` |

Một MySQL 8.4 khởi tạo ba schema. Auth, Catalog và Order dùng ba tài khoản riêng với quyền đọc và ghi giới hạn ở schema của mình. RabbitMQ giữ hàng đợi và Redis phục vụ các tính năng của Catalog. Elasticsearch không cần cho stack này vì Catalog tìm kiếm trên MySQL.

## Chạy môi trường kiểm thử

Cần Docker Compose, Node.js 22 để chạy test và checkout frontend ngang cấp backend. Từ thư mục backend, sao chép `.env.consolidated.example` thành `.env.consolidated` và điền các giá trị bắt buộc. Tạo riêng mật khẩu và khóa cho môi trường thử. VNPay dùng mã và khóa thử khi gọi các bài kiểm tra bên dưới.

```bash
docker compose --env-file .env.consolidated -f compose.consolidated.yml up -d --build --wait
docker compose --env-file .env.consolidated -f compose.consolidated.yml ps
```

Mở frontend tại `http://127.0.0.1:18080`, hoặc gọi Gateway tại `http://127.0.0.1:18888/api/v1`. Khi chạy qua tên miền, đặt `PUBLIC_BASE_URL`, `SOCKET_ALLOWED_ORIGINS` và `CORS_ALLOWED_ORIGINS` theo địa chỉ dùng thực tế. Tùy chọn `--profile mail` mở n8n trên cổng `15678`. Xem [hướng dẫn nhập workflow](mail/README.md) để cấu hình nhắc lịch. Gửi SMTP và gọi mô hình Groq cần thông tin nhà cung cấp tương ứng và được tắt mặc định.

## Kiểm tra tích hợp M4

Chạy trên database thử vì test tạo tài khoản, tour, đơn và dữ liệu thanh toán. Xuất `VNPAY_TMN_CODE` và `VNPAY_HASH_SECRET` trùng với stack. Nếu dùng cổng khác, đặt thêm `GATEWAY_URL` và `FRONTEND_URL`.

```bash
node --test e2e_tests/m4/stack.test.mjs
```

Bài kiểm tra dùng HTTP thật qua Gateway và Nginx, mở kết nối Socket.IO, kiểm tra đăng nhập và quyền quản trị, tạo lịch khởi hành, đặt tour, ký callback VNPay bằng khóa thử rồi xác nhận hóa đơn và điểm đón. MySQL chạy seed khi volume còn trống. Đổi biến mật khẩu sau khi MySQL đã khởi tạo cần đổi mật khẩu trên database tương ứng.

`docker compose --env-file .env.consolidated -f compose.consolidated.yml down` dừng stack và giữ volume. Stack này khởi tạo dữ liệu mới. Chuyển dữ liệu và định tuyến live cần quy trình riêng.
