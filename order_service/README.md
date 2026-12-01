# Order Service · M3

Order chạy Booking, Payment, Invoice, Notification và Reporting trong cùng một JVM, một connection pool và schema `sgu_order`. Maven biên dịch mã trong năm module hiện có để tránh duy trì hai bản sao. Các module đó vẫn có thể build và chạy test độc lập.

Spring MVC giữ các tiền tố `/booking`, `/payment`, `/invoice`, `/notification`, `/reporting`. Gateway có thể dùng cùng origin cho `BOOKING_BASE_URL`, `PAYMENT_BASE_URL`, `INVOICE_BASE_URL`. Auth và Catalog dùng cùng origin Order với tiền tố tương ứng trong URL nội bộ. Các client nội bộ của Order tiếp tục dùng HTTP loopback và RabbitMQ giữ nguyên tên queue để bảo toàn ranh giới giao dịch, cách phát lại sự kiện và hợp đồng API.

## Chạy với database mới

Từ thư mục backend, cung cấp các biến bắt buộc trong [compose.order.yml](../compose.order.yml) bằng shell hoặc `--env-file`. Dùng khóa thử riêng cho môi trường này. Địa chỉ cổng mặc định trên host là `127.0.0.1:18081`.

```bash
docker compose -f compose.order.yml up -d --build
curl -fsS http://127.0.0.1:18081/actuator/health
```

Compose tạo một MySQL 8.4 với `sgu_auth`, `sgu_catalog` và `sgu_order`. `sgu_order_user` truy cập riêng schema Order. SQL seed chạy một lần khi volume MySQL còn trống. Volume chứa dữ liệu thử và cấu hình tài khoản MySQL mặc định dành cho môi trường dev. Compose khởi động Order, MySQL và RabbitMQ. Muốn chạy các luồng gọi Auth hoặc Catalog thì nối các instance thử đó vào cùng mạng và đặt `APP_SERVICES_AUTH_BASE_URL`, `APP_SERVICES_TOUR_BASE_URL`, `APP_SERVICES_PRICING_BASE_URL` trỏ về chúng. Dùng `connectionTimeZone=LOCAL` ở cả Catalog và Order để các cột MySQL `DATETIME` được đọc nhất quán với giờ nghiệp vụ lưu trong dữ liệu.

Để bật ứng dụng ngoài Compose, build bằng Java 21 và Maven.

```bash
mvn -B -f order_service/pom.xml package
```

## Kiểm tra

Chạy Node.js 22 với các biến khóa trùng môi trường thử. Hai bài kiểm thử dưới đây có ghi dữ liệu fixture. Chạy trên database riêng của M3.

```bash
node --test order_service/tests/smoke.mjs
```

Sau khi Catalog chạy cùng MySQL và Order truy cập được Catalog, dùng hai fixture độc lập để kiểm tra thanh toán đúng hạn và thanh toán trễ. Giữ `M3_ORDER_URL` mặc định hoặc đặt theo cổng thử. Dùng biến `M3_MYSQL_ROOT_PASSWORD` đã khai báo cho Compose.

```bash
fixture() {
  docker compose -f compose.order.yml exec -T -e MYSQL_PWD="$M3_MYSQL_ROOT_PASSWORD" \
    mysql mysql -uroot -N < order_service/tests/settlement-fixture.sql
}
export M3_SETTLEMENT_FIXTURE="$(fixture)"
export M3_LATE_FIXTURE="$(fixture)"
node --test order_service/tests/settlement.mjs
```

Bộ test kiểm tra callback VNPay ký bằng khóa thử, số tiền sai, callback lặp, trạng thái giữ chỗ, tạo hóa đơn, đối soát thanh toán trễ và cập nhật trạng thái hóa đơn sau hoàn tiền. Việc chuyển dữ liệu lịch sử từ các database đang chạy và đổi định tuyến của môi trường live cần một đợt chuyển đổi riêng.
