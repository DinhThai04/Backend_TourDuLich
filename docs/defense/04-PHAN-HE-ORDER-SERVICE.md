# 04. TÀI LIỆU CHUYÊN SÂU PHÂN HỆ: `order-service`

> **Phạm vi tài liệu:** Tài liệu kỹ thuật chuyên sâu cho lõi giao dịch và vận hành **`order-service`** (`:8081`, sở hữu schema `sgu_order` gồm 49 bảng). Bao gồm giải phẫu 5 sub-domain (Booking/Reservation/ShedLock, Thanh toán VNPay/MoMo & Đối soát, Hóa đơn & RabbitMQ Inbox, Email HTML Mailjet & Outbox, Điều hành & HDV Companion với vé QR HMAC-SHA256 và chống IDOR), kịch bản tự thực hành E2E và bộ câu hỏi mở rộng chuyên sâu.

---

## 1. Kiến trúc 5 Sub-domain & Cơ sở dữ liệu `sgu_order` (49 bảng · User `sgu_order_user`)

`order-service` gom 5 miền nghiệp vụ gắn kết chặt quanh thực thể `booking` và `tour_departure` để đảm bảo tính nguyên tử ACID trong phạm vi giao dịch chính và truyền sự kiện đáng tin cậy ra bên ngoài:

| Sub-domain | Bảng CSDL trọng yếu (`sgu_order`) | Khóa duy nhất / Chỉ mục / Trạng thái cốt lõi | Class xử lý chính |
|---|---|---|---|
| **1. Đặt chỗ, Giữ chỗ & Dời lịch** (`booking_service.*`) | `booking`, `customer`, `booking_reservation`, `booking_price_snapshot`, `booking_change`, `booking_change_event`, `departure_change`, `booking_saga` | `uk_booking_client_key (client_key)`, `uq_active_booking_change (booking_id, active_key)`, `ix_reservation_expiry (status, expires_at, departure_id)`. `booking.status`: `PENDING_PAYMENT / CONFIRMED / CANCELLED / EXPIRED`. `reservation.status`: `HELD / CHECKOUT / PAID / EXPIRED / CANCELLED`. | `BookingController`, `BookingLifecycleService`, `BookingService`, `BookingPickupController`, `BookingChangeController`, `BookingChangeService`, `ReservationExpiryWorker`, `ChangeDeadlineWorker`, `BookingHoldSaga`, `RescheduleRefundSaga` |
| **2. Thanh toán & Đối soát** (`payment_service.*`) | `payment`, `vnpay_transaction`, `momo_transaction`, `payment_reconciliation`, `payment_reconciliation_event`, `payment_outbox`, `payment_saga` | `vnpay_transaction` PK `txn_ref`; `momo_transaction` unique `ux_momo_request (request_id)`. `vnpay_transaction.status`: `PENDING / PAID / FAILED / REFUNDED / CLOSED_UNPAID`. | `VnPayController`, `VnPayService`, `VnPayOrderService`, `VnPaySignature`, `MoMoController`, `ReconciliationController`, `ReconciliationService`, `OutboxPublisher`, `PaymentInvoiceSaga` |
| **3. Hóa đơn** (`invoice_service.*`) | `invoice`, `invoice_inbox`, `invoice_outbox`, `invoice_dead_letter` | `uk_invoice_booking (booking_id)` đảm bảo tối đa 1 hóa đơn/booking; `invoice_inbox` PK `(consumer, event_id)`. `invoice.status`: `PENDING / PAID / REFUNDED`. | `InvoiceController`, `InvoiceService`, `PaymentEventProcessor` |
| **4. Email & Thông báo** (`notification_service.*`) | `mail_outbox`, `mail_delivery_attempt`, `mail_template`, `mail_suppression`, `notification_dead_letter`, `user_notification` | `uq_mail_event (event_key)`, `ix_mail_due`. `mail_outbox.status`: `PENDING / CLAIMED / DISPATCHING / SENT / RETRY / FAILED / UNKNOWN / SKIPPED`. | `BookingMailEvents`, `TicketReceiptMail`, `MailEnqueueService`, `MailDeliveryWorker`, `NotificationEventProcessor` |
| **5. Điều hành, HDV & Audit** (`booking_service.reservation.*`, `operations.*`) | `departure_manifest`, `departure_guide_assignment`, `departure_attendance`, `departure_itinerary_progress`, `departure_incident`, `departure_trip_report`, `admin_audit_log`, `ops_*`, `shedlock` | `departure_attendance`: State Machine 1 chiều (`EXPECTED → BOARDED → RETURNED`). `departure_incident.category`: Enum `VEHICLE / MEDICAL / WEATHER / CUSTOMER / SAFETY / OTHER`. | `DepartureManifestController`, `DepartureManifestService`, `GuideOperationsController`, `GuideOperationsService`, `TicketQrService`, `AdminAuditController`, `OperationsInsightsController` |

---

## 2. Giải phẫu Logic Code chi tiết từng Sub-domain

### 2.1. Đặt tour, Giữ chỗ có TTL, Chốt giá & 11 Workers `@SchedulerLock`
- **Kiểm soát đầu vào & Giới hạn giữ chỗ (`BookingLifecycleService.java`):**
  - Xác nhận `userId == jwt.sub` (không cho đặt hộ bằng `accountId` giả).
  - Kiểm tra giới hạn chống đầu cơ: mỗi tài khoản tối đa **5 lượt giữ chỗ active** và **40 ghế đang giữ**; mỗi booking tối đa **40 hành khách**; validate địa chỉ hành chính Việt Nam 2 cấp hợp lệ (`HTTP 400` nếu sai xã/phường thuộc tỉnh/thành).
  - Chống bấm đúp bằng `clientKey` (unique `uk_booking_client_key`): gửi lại cùng khóa và cùng nội dung trả về booking đã tạo thay vì trừ ghế lần hai.
- **Tương tác `catalog-service` & Saga bù trừ (`BookingHoldSaga.java`):**
  - Gọi `catalog-service` giữ ghế nguyên tử (`departure_hold`) và lấy bảng giá → chụp cứng vào `booking_price_snapshot`.
  - Nếu bước lưu booking vào `sgu_order` gặp lỗi sau khi đã trừ ghế → `BookingHoldSaga` tự động chạy bù trừ gọi hoàn ghế về `catalog-service`.
- **Công thức hạn thanh toán:**
  - Lịch khởi hành còn **≤ 7 ngày:** `reservation.status = CHECKOUT`, hạn thanh toán `min(thời điểm đặt + 15 phút, giờ đi)`. Khi đang `CHECKOUT`, thao tác hủy đơn bị chặn (`HTTP 409 / code 1409`) để tránh xung đột với cổng VNPay.
  - Lịch khởi hành còn **> 7 ngày:** `reservation.status = HELD`, hạn thanh toán `min(ngày đặt + 6 ngày, ngày đi − 6 ngày)` lúc `08:00` giờ Việt Nam.
- **Tự động giải phóng ghế & Khóa phân tán ShedLock:**
  - Toàn bộ **11 `@Scheduled` workers** trong `order-service` (`ReservationExpiryWorker`, `ChangeDeadlineWorker`, `OutboxPublisher`, `MailDeliveryWorker`, `BookingMailOutboxPublisher`, `AdminAuditOutboxPublisher`, `BookingHoldSaga`, `PaymentInvoiceSaga`, `RescheduleRefundSaga`, `OperationsInsights`, `OrderReminderScheduler`) đều gắn **`@SchedulerLock`** lưu khóa trên Redis, đảm bảo an toàn tuyệt đối khi scale đa instance.

### 2.2. Thanh toán VNPay, Idempotency & Đối soát (`VnPayController`, `VnPaySignature`, `ReconciliationService`)
1. **Quote từ Server (`GET /payment/vnpay/bookings/{id}/quote`):** Server tính tổng tiền từ `booking_price_snapshot`; khi gọi `POST /payment/vnpay/bookings`, client gửi kèm `expectedAmount` để đối chiếu — lệch giá bị từ chối ngay `HTTP 400`.
2. **Ký & Xác thực chữ ký (`VnPaySignature.java`):**
   - Sắp xếp tham số bằng `TreeMap`, mã hóa UTF-8 (`URLEncoder.encode`) và ký **HMAC-SHA512** bằng `VNPAY_HASH_SECRET`.
   - Khi nhận Return (`/bookings/return`) hoặc IPN (`/ipn`): xác thực chữ ký bằng **`MessageDigest.isEqual`** (so sánh hằng thời gian chống timing attack), đối chiếu `vnp_TmnCode`, `vnp_Amount` và `vnp_TxnRef`.
3. **Chống xử lý trùng & Đối soát:**
   - Callback lặp (Return + IPN cùng mã `vnp_TxnRef`) trả ngay `alreadyProcessed: true`.
   - Giao dịch treo/lệch trạng thái đưa vào `payment_reconciliation` và `payment_reconciliation_event` để vận hành viên đính kèm bằng chứng và duyệt thủ công (hệ thống không tự gọi chuyển tiền ngân hàng).

### 2.3. Transactional Outbox, RabbitMQ, Hóa đơn & Email HTML thật
```mermaid
flowchart LR
    CB["VNPay Callback hợp lệ"] --> TX["1 Transaction DB (sgu_order)\nbooking=CONFIRMED · payment=PAID\nINSERT payment_outbox + mail_outbox"]
    TX --> PUB["OutboxPublisher (@SchedulerLock)"]
    PUB --> MQ["RabbitMQ\nexchange sgu.events (+ DLQ)"]
    MQ --> INV["PaymentEventProcessor\ninvoice_inbox (chống trùng)\n-> INSERT invoice (uk_invoice_booking)"]
    TX --> MAIL["MailDeliveryWorker (@SchedulerLock)\nBookingMailEvents / TicketReceiptMail\n-> Mailjet SMTP (:2525)"]
```
- **Hóa đơn (`PaymentEventProcessor.java`):** Ghi `invoice_inbox` với khóa `(consumer, event_id)` trước khi tạo `invoice` (`uk_invoice_booking`) — đảm bảo mỗi booking chỉ có duy nhất 1 hóa đơn.
- **2 mẫu Email HTML thương hiệu SGU Tour (`BookingMailEvents.java` & `TicketReceiptMail.java`):**
  - `BOOKING_CREATED` / `EXPIRED` / `CANCELLED`: Card HTML màu `#134c45`, badge trạng thái theo màu, bảng thông tin chuyến, hạn thanh toán giờ VN (`HH:mm dd/MM/yyyy`) và nút CTA.
  - `PAYMENT_SUCCEEDED`: Card HTML gọn với ảnh thumbnail tour `112×84px` đặt cạnh tiêu đề tour (hiển thị trọn thông tin không cần scroll), bảng tổng tiền và nút *Mở vé điện tử*. Gửi thật qua **Mailjet SMTP** có retry backoff (`mail_delivery_attempt`) và DLQ.

### 2.4. Dời lịch / Hoàn tiền (`BookingChangeService`, `RescheduleRefundSaga`)
- Chỉ chấp nhận yêu cầu dời lịch từ booking đã thanh toán trước giờ khởi hành **≥ 72 giờ**; ràng buộc `uq_active_booking_change (booking_id, active_key)` đảm bảo mỗi booking chỉ có tối đa 1 yêu cầu đang mở.
- `RescheduleRefundSaga` kiểm tra chỗ/giá lịch đích trên `catalog-service`, giữ chỗ mới, chờ phản hồi của khách và ghi nhận hoàn tiền nội bộ nếu chênh lệch; `ChangeDeadlineWorker` tự đóng yêu cầu quá hạn.

### 2.5. Điều hành chuyến, HDV Companion, Vé QR & Nhật ký quản trị
- **Phân công HDV (`GuideOperationsService.java`):** Gọi `auth-service` kiểm tra `tour_guide_profile` và `guide_unavailability`; nếu HDV đang `ON_LEAVE` hoặc trùng ngày bận → chặn **`HTTP 409 Conflict`**. Hỗ trợ xem lịch trực `/operations/guides/schedule?from=YYYY-MM-DD&to=YYYY-MM-DD` và thống kê `/stats`.
- **Vé điện tử QR (`TicketQrService.java`):** Sinh token từ `GET /booking/bookings/{id}/ticket-token` ký **HMAC-SHA256** bằng `TICKET_QR_SECRET` (bỏ hoàn toàn fallback cứng ở production) kèm `expiresAt`. Khi HDV quét tại `POST /operations/departures/{id}/manifest/qr-resolve`, xác thực chữ ký, hạn dùng và khớp đúng `departureId`.
- **Điểm danh & Sự cố (`DepartureManifestController.java`, `DepartureManifestService.java`):**
  - Điểm danh đi theo **State Machine 1 chiều** (`EXPECTED → BOARDED → RETURNED`, cố quay ngược trả **`HTTP 409`**).
  - Báo cáo sự cố (`POST .../incidents`) validate chặt theo Enum `Category` (`VEHICLE / MEDICAL / WEATHER / CUSTOMER / SAFETY / OTHER`) và bắt buộc `description` (≤ 2000 ký tự).
  - Xuất danh sách hành khách định dạng CSV UTF-8 (`GET .../manifest/export?format=csv`).
- **Chống IDOR & Phân quyền Audit:**
  - Mọi endpoint thực địa của HDV kiểm tra `accountId` khớp `departure_guide_assignment`; truy cập trái phép chuyến không được giao trả **`HTTP 404`** (chống cả IDOR và dò mã chuyến).
  - `AdminAuditController` (`/admin/audit-logs`, `/actors`) bắt buộc quyền `SGU_SUPER_ADMIN` (đồng bộ với `ADMIN_ONLY` ở Frontend).

---

## 3. Hướng dẫn tự thực hành E2E phân hệ Order

1. **Thực hành luồng Đặt tour → VNPay → Hóa đơn → Email HTML:**
   - Đăng nhập `user1@gmail.com` / `user12345` → vào `/tours/detail/15` → đặt 1 booking trên lịch khởi hành còn chỗ → kiểm tra `sgu_order.booking` (`PENDING_PAYMENT`), `booking_reservation` (`CHECKOUT`), `booking_price_snapshot` và `mail_outbox` (`BOOKING_CREATED` → `SENT`).
   - Tiến hành thanh toán VNPay Sandbox (thẻ NCB `9704198526191432198`, chủ thẻ `NGUYEN VAN A`, ngày phát hành `07/15`, OTP `123456`).
   - Xác nhận sau callback: `booking = CONFIRMED`, `payment = PAID`, `invoice = PAID`, `mail_outbox` (`PAYMENT_SUCCEEDED` → `SENT`), và mở `/profile` kiểm tra Hóa đơn + Vé QR.
2. **Thực hành luồng Điều hành & Guard `ON_LEAVE`:**
   - Đăng nhập `dieu.hanh@sgu-tour.example` / `user12345` → mở `/admin/operations` và `/admin/guides`.
   - Thử phân công `hdv.chi` (`ON_LEAVE`) → xác nhận hệ thống chặn **`HTTP 409 Conflict`**.
   - Xuất file CSV danh sách đoàn và xác nhận Điều hành viên không thấy menu `/admin/audit` (vào trực tiếp bị chặn).
3. **Thực hành luồng HDV Companion & Chống IDOR:**
   - Đăng nhập `hdv.an@sgu-tour.example` / `user12345` → mở `/van-hanh-chuyen/chuyen/972` → điểm danh khách (`EXPECTED → BOARDED`), thử quay ngược sau khi `RETURNED` thấy bị chặn `409`, mở `/van-hanh-chuyen/quet-qr/972`, tạo 1 báo cáo sự cố loại *Phương tiện / Xe* (`VEHICLE`, `200 OK`).
   - Đăng nhập `hdv.binh@sgu-tour.example` → mở trực tiếp `/van-hanh-chuyen/chuyen/972` → xác nhận toàn bộ API trả **`HTTP 404`**, không rò rỉ dữ liệu khách của `hdv.an`.

![Đơn đặt chỗ và Vé điện tử QR của Khách hàng](images/02-booking-invoice-qr.png)

![Giao diện Quản trị và Phân công HDV](images/03-admin-bookings-guides.png)

![Giao diện Guide Companion — Chi tiết chuyến và Điểm danh của HDV](images/04-hdv-trip-checkin.png)

---

## 4. Câu hỏi mở rộng chuyên sâu & Đáp án

1. **Giải thích bài toán *Dual-Write* và cách `payment_outbox` + `invoice_inbox` giải quyết triệt để trong luồng thanh toán?**
   → *Dual-Write* xảy ra khi cập nhật MySQL (`PAID`) rồi gọi thẳng RabbitMQ: nếu MySQL commit xong mà RabbitMQ lỗi mạng, sự kiện biến mất vĩnh viễn. Ghi `payment_outbox` trong cùng transaction ACID với `payment = PAID` đảm bảo gửi *ít nhất 1 lần* (At-Least-Once); phía nhận dùng `invoice_inbox` khóa `(consumer, event_id)` + `uk_invoice_booking` để khử trùng lặp (Idempotent), đạt hiệu quả tương đương *Exactly-Once*.
2. **Tại sao phải so sánh chữ ký VNPay bằng `MessageDigest.isEqual` thay vì `String.equals`?**
   → `String.equals` dừng ngay tại ký tự khác đầu tiên nên thời gian chạy thay đổi theo số ký tự khớp (lỗ hổng timing attack). `MessageDigest.isEqual` luôn so sánh hết toàn bộ độ dài mảng byte trong thời gian hằng số.
3. **Nếu VNPay gửi cùng lúc Return URL từ trình duyệt và IPN từ server VNPay thì có phát sinh 2 giao dịch hay 2 hóa đơn không?**
   → Không. Tầng Payment kiểm tra trạng thái theo khóa chính `vnp_TxnRef` (lần 2 trả `alreadyProcessed: true`); tầng Invoice có `invoice_inbox` + `uk_invoice_booking`; tầng Mail có unique `uq_mail_event (event_key)`.
4. **Tại sao không gửi email SMTP đồng bộ ngay trong controller xử lý callback VNPay?**
   → Kết nối SMTP ra mạng ngoài (Mailjet) mất 1–3 giây và dễ timeout/chập chờn; nếu gọi đồng bộ sẽ làm chậm hoặc hỏng phản hồi callback thanh toán. Đẩy vào `mail_outbox` để `MailDeliveryWorker` gửi bất đồng bộ có retry giúp callback trả `200 OK` tức thì và không bao giờ mất mail.
5. **Nếu khách sửa số tiền bằng DevTools trước khi bấm thanh toán VNPay thì hệ thống ngăn chặn thế nào?**
   → Server không tin giá từ client; `VnPayOrderService` tự tính lại tổng tiền từ `booking_price_snapshot` (đã chốt lúc tạo đơn) và so khớp với `expectedAmount`, từ chối `HTTP 400` nếu sai lệch. Khi callback về cũng kiểm tra lại `vnp_Amount`.
6. **Vì sao toàn bộ 11 `@Scheduled` worker trong `order-service` đều phải gắn `@SchedulerLock`?**
   → Nếu chỉ dùng `@Scheduled` thuần, khi chạy 2 instance `order-service` cả 2 sẽ đồng thời quét `ReservationExpiryWorker`, `OutboxPublisher` và `MailDeliveryWorker` gây chạy trùng và khóa bảng. `@SchedulerLock` dùng khóa phân tán trên Redis đảm bảo tại mỗi chu kỳ chỉ duy nhất 1 instance được chạy.
7. **Tại sao khách không được hủy đơn khi `booking_reservation.status == CHECKOUT`?**
   → Khi ở trạng thái `CHECKOUT`, khách có thể đang nhập OTP trên cổng VNPay. Nếu cho hủy song song sẽ gây lệch trạng thái giữa ghế đã hoàn về kho và tiền đã bị trừ trên ngân hàng. Chặn bằng `HTTP 409` cho tới khi giao dịch hoàn tất hoặc hết TTL 15 phút.
8. **Tại sao không dùng 1 biến cứng fallback cho `TICKET_QR_SECRET` trong `application.yml`?**
   → Nếu có giá trị default cứng trong mã nguồn Git, bất kỳ ai đọc repo cũng biết khóa bí mật để tự ký giả mã QR vé điện tử hợp lệ nếu môi trường triển khai quên cấu hình biến môi trường. Bắt buộc fail-fast khi thiếu `TICKET_QR_SECRET` đảm bảo an toàn mật mã.
9. **Tại sao hệ thống kiểm soát điểm danh bằng State Machine 1 chiều (`EXPECTED → BOARDED → RETURNED`)?**
   → Phản ánh đúng trình tự vật lý của chuyến đi và chống sửa sai lệch lịch sử hiện trường; nếu HDV lỡ bấm nhầm trạng thái cần điều chỉnh ngoại lệ thì phải qua quyền Điều hành/Admin và được ghi dấu kiểm toán.
10. **Tại sao các endpoint HDV trả `404 Not Found` thay vì `403 Forbidden` khi HDV B truy cập chuyến của HDV A?**
    → Trả `403` vô tình xác nhận mã `departureId` đó có tồn tại (lỗ hổng ID Enumeration). Trả `404` vừa ngăn IDOR vừa giấu hoàn toàn sự tồn tại của tài nguyên đối với người không được phân công.
11. **Điều gì xảy ra nếu khách gửi yêu cầu dời lịch rồi bỏ ngang không xác nhận đề xuất lịch mới?**
    → `ChangeDeadlineWorker` (`@SchedulerLock`) tự động quét các yêu cầu quá hạn phản hồi, đóng yêu cầu và gọi `catalog-service` giải phóng chỗ đã giữ ở lịch đích.
12. **Vì sao khi gửi email qua Mailjet mà `MAIL_FROM` trùng địa chỉ Gmail người nhận thì Gmail hiển thị cảnh báo vàng?**
    → Vì Gmail thấy một máy chủ SMTP bên thứ 3 (`bnc3.mailjet.com`) gửi thư mạo danh *"từ chính địa chỉ Gmail của bạn tới chính bạn"* mà không có chữ ký SPF/DKIM của `@gmail.com`. Khi gửi tới email khách hàng khác hoặc dùng tên miền riêng đã xác thực SPF/DKIM/DMARC trên Mailjet (hoặc dùng Gmail App Password) sẽ không gặp cảnh báo tự mạo danh này.
