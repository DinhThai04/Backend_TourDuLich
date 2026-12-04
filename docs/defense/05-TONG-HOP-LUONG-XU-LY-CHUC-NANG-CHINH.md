# 05. TỔNG HỢP 8 LUỒNG XỬ LÝ NGHIỆP VỤ & KỸ THUẬT CỐT LÕI (KÈM ẢNH E2E & MINH CHỨNG ZIPKIN / GRAFANA TỪNG BƯỚC)

> Tài liệu đối chiếu kỹ thuật end-to-end (Frontend → API Gateway → Microservice/Class → Database/Redis/RabbitMQ/External API) kèm **25 ảnh chụp màn hình thực tế theo từng bước thao tác** cho đủ **8 luồng cốt lõi** của hệ thống SGU Tour — mỗi luồng nghiệp vụ đều đi kèm **ảnh Zipkin Distributed Trace đa service chụp đồng thời ngay tại thời điểm thao tác** (cùng Grafana Prometheus & Loki tổng hợp) và câu hỏi phản biện.

---

## Luồng 1: Đăng nhập, Cấp/Làm mới/Thu hồi JWT & Kiểm tra quyền RBAC qua Gateway

- **Mục đích:** Xác thực danh tính an toàn chống XSS/CSRF/Brute-force, quản lý vòng đời phiên đa tab và thực thi phân quyền RBAC đồng nhất từ lớp biên đến từng dịch vụ.
- **Luồng đi chi tiết:**
  1. **Bước 1 — Nhập thông tin đăng nhập (`/login`):** Người dùng điền email `user1@gmail.com` và mật khẩu `user12345` trên `Login.tsx` → bấm **Đăng nhập** → `authServices.loginService()` gọi `POST /api/v1/auth/users/login` (`withCredentials: true`).
     ![Bước 1.1: Màn hình Đăng nhập đã điền tài khoản user1@gmail.com](images/flows/f1-01-login-filled.png)
  2. **Bước 2 — Xử lý tại Gateway & `auth-service` (Minh chứng Zipkin chụp ngay khi bấm Đăng nhập):**
     - `WebClientConfiguration` xác thực CORS (`allowCredentials: true`), `LoginRateLimitFilter` kiểm tra hạn mức `20 lượt/phút/IP`, `AuthenticationFilter` cho qua whitelist công khai.
     - `AuthController.login()` → `AuthService` xác thực BCrypt (có BCrypt giả chống timing attack), kiểm tra `users.status == ACTIVE` → phát hành **Access Token** (JWT HS256, 1h, giữ trong RAM tại `sessionServices.ts`, **không lưu `localStorage`**) và **Refresh Token** (20h) trong header `Set-Cookie: sgu_refresh_token=...; HttpOnly; SameSite=Lax; Path=/api/v1/auth/users`.
     - **Minh chứng Zipkin thực tế (`traceId: fbaf1ba9c203bad0634e31e05b9dcb8b`):** 2 services (`api-gateway` → `auth-service`), **7 spans**, `POST /api/v1/auth/users/login`, HTTP `200`, tổng thời gian `86.637ms`.
     ![Bước 1.2: Minh chứng Zipkin — Trace đa service api-gateway → auth-service khi Đăng nhập](images/flows/f1-03-zipkin-login-trace.png)
  3. **Bước 3 — Xác thực thành công & Trang Hồ sơ (`/profile`):** Trình duyệt chuyển sang giao diện đã đăng nhập; khi F5 reload, `axios.tsx` khóa đa tab bằng `navigator.locks` và tự động gọi `POST /api/v1/auth/users/refresh` bằng cookie `HttpOnly` để khôi phục phiên. Tại `/profile`, khách xem/cập nhật số điện thoại, ngày sinh và **địa chỉ hành chính Việt Nam 2 cấp (3 ô)**.
     ![Bước 1.3: Trang Hồ sơ sau đăng nhập thành công với địa chỉ VN 3 ô và Ngày sinh](images/flows/f1-02-profile-address.png)
- **Cơ chế an toàn & Xử lý ngoại lệ:**
  - Dùng lại refresh token cũ (`TOKEN_REPLAY`) → `SessionEpochService` tăng `session_epoch` thu hồi toàn bộ phiên.
  - `auth-service` tạm mất kết nối → Circuit Breaker tại Gateway trả **`HTTP 503` (`code: 1503`, `Retry-After`)** thay vì `401` để không tự động đăng xuất người dùng.
- **Kết quả đạt được:** Không lưu token nhạy cảm trong `localStorage`, giữ phiên mượt khi reload/đa tab và thu hồi phiên tức thì khi đăng xuất/đổi mật khẩu/tước quyền.
- **Câu hỏi phản biện:** *Nếu 3 API trên giao diện cùng lúc nhận `401`, Frontend có gửi 3 request `/refresh` song song gây kích hoạt `TOKEN_REPLAY` không?* → Không; `axios.tsx` gom các request đang chờ vào một promise refresh duy nhất kết hợp Web Locks API (`navigator.locks`) giữa các tab trình duyệt.

---

## Luồng 2: Tìm kiếm & Xem chi tiết Tour + Lịch khởi hành (MySQL FULLTEXT + Redis Cache + HA ×2)

- **Mục đích:** Cung cấp khả năng tìm kiếm, lọc tour tốc độ cao (< 50ms), dữ liệu nhất quán tức thì và khả năng chịu lỗi lớp đọc (High Availability ×2 replicas).
- **Luồng đi chi tiết:**
  1. **Bước 1 — Tìm kiếm & Lọc tour (`/tours`):** Khách nhập từ khóa (VD: *Đà Nẵng*) hoặc lọc theo điểm đến/khoảng giá/ngày khởi hành → gọi `GET /api/v1/tour/tours/search`. Gateway phân tải qua Docker DNS giữa **2 replicas `catalog-service:8082`**. `TourSearchController` tra **Redis cache** theo `generation`; nếu miss thì truy vấn MySQL 8.4 dùng **FULLTEXT index** trên `sgu_catalog.tour`.
     ![Bước 2.1: Màn hình Danh sách và Tìm kiếm Tour với bộ lọc](images/flows/f2-01-tours-search.png)
  2. **Bước 2 — Xem chi tiết Tour (`/tours/detail/15`):** Giao diện gọi song song `/tour/tours/15`, `/tour/itineraries/tour/15`, `/tour/tour-departures/tour/15`, `/pricing/prices/batch` (tránh N+1) và `/auth/reviews/tour/15` (kèm kết nối Socket.IO `:8099` nhận đánh giá mới realtime). Hiển thị đầy đủ ảnh Cloudinary, lịch trình từng ngày, các lịch khởi hành còn chỗ (`available_seats`) và biểu giá theo độ tuổi.
     ![Bước 2.2: Màn hình Chi tiết Tour hiển thị gallery, lịch trình, lịch khởi hành và bảng giá](images/flows/f2-02-tour-detail.png)
  3. **Bước 3 — Minh chứng Zipkin thực tế (`traceId: a2f7bc580a99535cb04b3b3f167f6193`):** Chụp ngay khi mở `/tours/detail/15` — hiển thị rõ 2 services (`api-gateway` → `catalog-service`), **16 spans** (`GET /tour/tours/{id}` `12.1ms` và `GET /tour/itineraries/tour/{tourId}` `8.4ms`, HTTP `200`).
     ![Bước 2.3: Minh chứng Zipkin — Trace đa service api-gateway → catalog-service khi xem Chi tiết Tour](images/flows/f2-03-zipkin-catalog-trace.png)
- **Cơ chế an toàn & Xử lý ngoại lệ:** Khi Admin cập nhật tour/giá/lịch, tăng biến `generation` ($O(1)$) trong Redis để vô hiệu hóa toàn bộ cache cũ; nếu 1 replica `catalog-service` dừng, replica thứ 2 tiếp nhận toàn bộ lưu lượng không gián đoạn.
- **Kết quả đạt được:** Phản hồi tìm kiếm & chi tiết tour ~8–15ms, không cần Elasticsearch và đạt Zero-Downtime HA.
- **Câu hỏi phản biện:** *Tại sao dùng cơ chế `generation` thay vì gọi `redis.keys("*")` để xóa cache khi sửa tour?* → Lệnh `KEYS *` có độ phức tạp $O(N)$ và khóa đơn luồng Redis; tăng `generation` chỉ tốn $O(1)$ và vô hiệu hóa tức thì các key cũ.

---

## Luồng 3: Tư vấn Tour & Tra cứu Chính sách / Đơn hàng bằng Trợ lý AI (`ai-service`)

- **Mục đích:** Tư vấn tour bằng ngôn ngữ tự nhiên dựa trên dữ liệu thật từ `catalog-service` (không bịa tour/sai giá) và hỗ trợ tra cứu đơn đặt chỗ cá nhân an toàn.
- **Luồng đi chi tiết:**
  1. **Bước 1 — Hỏi Trợ lý AI tìm tour (Widget AI góc dưới phải):** Khách bấm mở nút `Mở chat hỗ trợ` → `POST /api/v1/ai/conversations` (`201 Created`) → gửi câu hỏi *"Gợi ý giúp mình 2 tour du lịch nổi bật hiện có và giá tham khảo?"* → `POST /api/v1/ai/chat` đi qua `AiAdmissionFilter` (`6 lượt/phút`, `40 lượt/ngày/IP`) và `AiInputPolicy` (chống prompt injection, chặn field lạ `400`). LLM (Groq) trích xuất tiêu chí có cấu trúc → `ai-service` truy vấn API thật của `catalog-service` → trả câu trả lời kèm **thẻ tour thật** (tên tour, giá, ngày khởi hành, số chỗ còn lại theo thời điểm kiểm tra).
     ![Bước 3.1: Widget Trợ lý AI trả lời tư vấn kèm thẻ tour thực tế từ catalog-service](images/flows/f3-01-ai-chatbot-reply.png)
  2. **Bước 2 — Minh chứng Zipkin thực tế (`traceId: 2fe143fba454aec17441242c58f95eb6`):** Chụp ngay khi nhận phản hồi AI — 2 services (`api-gateway` → `ai-service`), **9 spans** (`POST /booking-help` `380ms`, `POST /conversations` `27ms`, `POST /chat` `1.607s`, HTTP `200`).
     ![Bước 3.2: Minh chứng Zipkin — Trace đa service api-gateway → ai-service khi hỏi Trợ lý AI](images/flows/f3-03-zipkin-ai-trace.png)
  3. **Bước 3 — Chính sách & Tra cứu đơn cá nhân (`/policies`, `POST /api/v1/ai/booking-help`):** `PolicyController` / `PolicyCatalog` cung cấp 18 mục chính sách chính thức (`v4`). Với câu hỏi về đơn cá nhân, `BookingHelpController` giữ nguyên JWT của khách gọi sang `order-service` để chỉ đọc đơn có `account_id == jwt.sub`.
     ![Bước 3.3: Trang Chính sách SGU Tour đồng bộ nguồn tri thức với ai-service](images/flows/f3-02-policies-ai.png)
- **Cơ chế an toàn & Xử lý ngoại lệ:** Không kết nối trực tiếp DB, không có tool thực thi SQL/code; câu hỏi mơ hồ trả chế độ `CLARIFICATION` hỏi lại khách; idempotent theo `(conversationId, requestId)`.
- **Kết quả đạt được:** Phản hồi ~1.6s theo dữ liệu thật 100%, tuyệt đối không rò rỉ đơn của người khác.
- **Câu hỏi phản biện:** *Nếu Groq API bị lỗi hoặc hết quota thì website chính có bị ảnh hưởng không?* → Không; `ai-service` hoàn toàn độc lập và stateless, lỗi AI được cô lập cục bộ tại widget chat.

---

## Luồng 4: Đặt tour & Giữ chỗ chống Oversell (`order-service` ↔ `catalog-service`)

- **Mục đích:** Tạo đơn nguyên tử, khóa và trừ ghế chống bán quá chỗ, cố định giá tại thời điểm đặt và tự động hoàn ghế khi quá hạn thanh toán.
- **Luồng đi chi tiết:**
  1. **Bước 1 — Chọn ngày khởi hành & Điền thông tin hành khách (`/booking?departureId=626&tourId=1&party=1,0,0,0`):** Từ trang chi tiết Tour #1, khách chọn lịch khởi hành `SGU-T01-20261211` → bấm **Đặt ngay** → điền đầy đủ Họ tên (`Nguyễn Văn An`), Ngày sinh (`15/05/1998`), Giới tính (`Nam`), Email & SĐT → bấm **Tiếp theo** → xác nhận modal **Xác nhận & Tiếp theo** gọi `POST /api/v1/booking/book/create` kèm `clientKey` (UUID chống bấm đúp).
     ![Bước 4.1: Biểu mẫu Đặt tour (Bước 1 — Hành khách) đã điền đầy đủ thông tin hợp lệ](images/flows/f4-01-booking-form-filled.png)
  2. **Bước 2 — Giữ ghế, Chốt giá & Chuyển sang Bước 2 Thanh toán (`/invoice/booking/18`):**
     - `BookingLifecycleService` gọi `InternalTourDepartureController` (`catalog-service`) khóa dòng `tour_departure`, kiểm tra `available_seats >= qty`, trừ ghế và ghi `departure_hold` (`HELD`).
     - Chụp cứng bảng giá vào `booking_price_snapshot`; tạo `booking #18` (`PENDING_PAYMENT`) + `booking_reservation` (`HELD` hạn `08:00:00 05/12/2026` cho lịch > 7 ngày, hoặc `CHECKOUT` TTL **15 phút** cho lịch ≤ 7 ngày) + đẩy `BOOKING_CREATED` vào `mail_outbox` gửi email HTML giữ chỗ.
     ![Bước 4.2: Bước 2 — Thanh toán hiển thị trạng thái Booking đang chờ thanh toán & hạn giữ chỗ](images/flows/f4-02-booking-payment-step.png)
  3. **Bước 3 — Minh chứng Zipkin thực tế (`traceId: 6b11585d769f6d0df6e697799e9b15c2`):** Hiển thị rõ luồng `api-gateway` → `order-service` (**8 spans**, `18.349ms`, xác thực BearerToken → authorize → truy vấn nghiệp vụ `sgu_order`, HTTP `200`).
     ![Bước 4.3: Minh chứng Zipkin — Trace đa service api-gateway → order-service cho luồng Booking/Invoice](images/flows/f4-03-zipkin-booking-trace.png)
- **Cơ chế an toàn & Xử lý ngoại lệ:** Chống bấm đúp qua `uk_booking_client_key`; lỗi ghi DB sau khi đã trừ ghế được `BookingHoldSaga` bù trừ hoàn ghế; đang `CHECKOUT` bị chặn hủy (`HTTP 409`); `ReservationExpiryWorker` (`@SchedulerLock` Redis) tự giải phóng ghế hết hạn.
- **Kết quả đạt được:** Tuyệt đối không âm ghế (oversell), giá không biến động sau khi đặt và không bị kẹt ghế ảo.
- **Câu hỏi phản biện:** *Tại sao phải gắn `@SchedulerLock` cho `ReservationExpiryWorker`?* → Để khi scale `order-service` đa instance, tại mỗi chu kỳ chỉ duy nhất 1 instance lấy được lock trên Redis chạy quét hết hạn, tránh hoàn ghế lặp.

---

## Luồng 5: Thanh toán VNPay, Callback Idempotent, Xuất Hóa đơn & Vé điện tử QR qua RabbitMQ

- **Mục đích:** Thanh toán trực tuyến an toàn (chống sửa giá, chống giả mạo callback, chống xử lý trùng) và tách bất đồng bộ việc xuất hóa đơn + gửi email biên nhận.
- **Luồng đi chi tiết:**
  1. **Bước 1 — Lấy quote & tạo URL VNPay:** Frontend gọi `GET /api/v1/payment/vnpay/bookings/{id}/quote` → gửi `POST /api/v1/payment/vnpay/bookings` kèm `expectedAmount`. `VnPayOrderService` đối chiếu `booking_price_snapshot` (lệch giá trả `400`), ký **HMAC-SHA512** (`VnPaySignature`) trả URL `sandbox.vnpayment.vn`.
  2. **Bước 2 — Callback VNPay → Outbox → RabbitMQ → Hóa đơn & Email:** Khi VNPay gọi `/bookings/return` (và `/ipn`), `VnPaySignature.verify()` xác thực chữ ký bằng **`MessageDigest.isEqual`**. Trong 1 transaction DB trên `sgu_order`: chuyển `booking = CONFIRMED`, `payment = PAID`, ghi `payment_outbox` (`payment.settled.v1`). `OutboxPublisher` đẩy lên **RabbitMQ `sgu.events`** → `PaymentEventProcessor` (`invoice_inbox` chống trùng) tạo duy nhất 1 `invoice` (`uk_invoice_booking`) và `MailDeliveryWorker` (`TicketReceiptMail`) gửi email HTML biên nhận có thumbnail `112×84px` qua **Mailjet SMTP**.
  3. **Bước 3 — Khách xem Danh sách Đơn (`/profile#don-dat-tour`) & Mở E-Ticket / Mã QR Check-in (Đơn `#7`):**
     - Danh sách hiển thị đầy đủ các trạng thái (`Chờ thanh toán`, `Đã thanh toán`, `Đã hoàn thành`, `Đã hủy`, `Hết hạn thanh toán`).
     ![Bước 5.1: Danh sách Đơn đặt chỗ của tôi trên trang Hồ sơ khách hàng](images/flows/f5-01-my-bookings-list.png)
     - Bấm **Xem vé** trên Đơn `#7` (`Đã thanh toán`) mở **SGU TOUR · E-TICKET**: hiển thị danh sách hành khách (`Phạm Hoàng Nam`, `Phạm Bảo Anh`), thông tin **Hướng dẫn viên `Nguyễn Minh An`**, **Hóa đơn `#4` (`VNPAY`, `14.880.000 ₫`)** và **Mã QR check-in điện tử (`SGU1...` ký HMAC-SHA256)**.
     ![Bước 5.2: Modal E-Ticket Đơn #7 hiển thị Hóa đơn VNPAY, thông tin HDV và Mã QR Check-in điện tử](images/flows/f5-02-booking-detail-qr.png)
- **Cơ chế an toàn & Xử lý ngoại lệ:** Callback lặp (Return + IPN) trả `alreadyProcessed: true`; lỗi mạng RabbitMQ/SMTP tự retry backoff theo `next_attempt_at` + DLQ.
- **Kết quả đạt được:** Thanh toán → Hóa đơn → Vé QR → Email HTML vận hành tự động, tin cậy và idempotent ở cả 3 tầng.
- **Câu hỏi phản biện:** *Tại sao phải so sánh chữ ký VNPay bằng `MessageDigest.isEqual` thay vì `String.equals`?* → Để so sánh hằng thời gian (constant-time), ngăn tấn công dò chữ ký theo thời gian thực thi (timing attack).

---

## Luồng 6: Quản trị Đơn đặt chỗ, Dời lịch / Hoàn tiền & Đối soát Thanh toán

- **Mục đích:** Quản trị tập trung toàn bộ hồ sơ đặt chỗ, xử lý minh bạch các yêu cầu thay đổi sau khi đã thanh toán và đối soát các giao dịch bất thường có đầy đủ lịch sử kiểm toán.
- **Luồng đi chi tiết:**
  1. **Bước 1 — Quản trị viên theo dõi toàn bộ hồ sơ Booking (`/admin/managerBooking`):** Đăng nhập `admin@example.com` / `admin123` → theo dõi và lọc toàn bộ đơn theo trạng thái (`Tất cả`, `Đã xác nhận`, `Chờ thanh toán`, `Hết hạn thanh toán`, `Đã hủy`), xem chi tiết giữ chỗ, thanh toán và lịch sử gửi email.
     ![Bước 6.1: Màn hình Quản lý đặt chỗ trong Cổng Quản trị](images/flows/f6-01-admin-bookings-manage.png)
  2. **Bước 2 — Đối soát giao dịch VNPay/MoMo (`/admin/paymentReconciliation`):** Các giao dịch treo hoặc thu tiền ngoài hạn thanh toán (VD: Đơn `#15`, `#13`) được tự động đưa vào bảng `payment_reconciliation`. Quản trị viên đối chiếu chứng từ, đính kèm bằng chứng vào `payment_reconciliation_event` và xác nhận xử lý/hoàn tiền nội bộ; mọi thao tác đều ghi vết vào `admin_audit_log`.
     ![Bước 6.2: Màn hình Đối soát thanh toán hiển thị hồ sơ VNPay/MoMo cần xử lý](images/flows/f6-02-admin-reconciliation.png)
- **Cơ chế an toàn & Xử lý ngoại lệ:** Dời lịch khách hàng chặn dưới 72 giờ trước khởi hành (`uq_active_booking_change`, `ChangeDeadlineWorker` tự nhả ghế lịch đích nếu quá hạn); hệ thống không tự gọi chuyển tiền ngân hàng mà bắt buộc có bước duyệt và bằng chứng của vận hành viên.
- **Kết quả đạt được:** Kiểm soát trọn vẹn ngoại lệ tài chính mà không gây lệch sổ sách.
- **Câu hỏi phản biện:** *Nếu khách gửi yêu cầu dời lịch rồi không bấm xác nhận đề xuất lịch mới thì chỗ giữ ở lịch đích xử lý thế nào?* → `ChangeDeadlineWorker` (`@SchedulerLock`) tự động đóng yêu cầu quá hạn và gọi `catalog-service` trả lại ghế lịch đích.

---

## Luồng 7: Điều hành phân công HDV & HDV Điểm danh / Quét QR Check-in / Báo cáo Sự cố

- **Mục đích:** Số hóa toàn bộ quy trình điều phối đoàn và vận hành thực địa, chặn phân công trùng lịch, chống vé QR giả và bảo vệ dữ liệu hành khách theo từng chuyến.
- **Luồng đi chi tiết:**
  1. **Bước 1 — Điều hành viên giám sát cảnh báo & quản lý đội ngũ HDV (`/admin/operations`, `/admin/guides`):** Đăng nhập `dieu.hanh@sgu-tour.example` / `user12345`. Xem cảnh báo khởi hành và danh sách 3 HDV thật (`TourGuideDirectoryService` dùng `INNER JOIN tour_guide_profile`, loại trừ Admin). Khi gọi `PUT /booking/operations/departures/{id}/manifest/guide`, `GuideOperationsService` kiểm tra `tour_guide_profile` & `guide_unavailability` — nếu chọn `hdv.chi` (`ON_LEAVE`) hệ thống chặn ngay **`HTTP 409 Conflict`**.
     ![Bước 7.1: Màn hình Điều hành vận hành chuyến của Điều hành viên](images/flows/f7-01-dispatcher-operations.png)
     ![Bước 7.2: Màn hình Quản lý và Phân công HDV (hiển thị trạng thái ON_LEAVE)](images/flows/f7-02-dispatcher-guides.png)
  2. **Bước 2 — HDV xem danh sách chuyến được giao (`/van-hanh-chuyen/chuyen`, alias `/guide`):** Đăng nhập `hdv.an@sgu-tour.example` / `user12345` → gọi `GET /operations/departures/assigned/summary` xem các chuyến phụ trách (`#972`, `#973`, `#975`).
     ![Bước 7.3: Màn hình Dashboard Hướng dẫn viên — danh sách chuyến được phân công](images/flows/f7-03-hdv-dashboard.png)
  3. **Bước 3 — Mở Manifest, Điểm danh hành khách (`/van-hanh-chuyen/chuyen/972?tab=diem-danh`):** Bấm tab **Điểm danh** xem đầy đủ 4 hành khách của chuyến `#972` (`Phạm Hoàng Nam`, `Phạm Bảo Anh`, `Võ Thị Thu Hà`, `Đỗ Minh Khoa`) và trạng thái lên xe theo **State Machine 1 chiều** (`EXPECTED → BOARDED → RETURNED`, cấm quay ngược `409`).
     ![Bước 7.4: Chi tiết chuyến #972 — Tab Điểm danh hiển thị danh sách 4 hành khách và trạng thái lên xe](images/flows/f7-04-hdv-manifest-checkin.png)
  4. **Bước 4 — Quét & Xác thực mã QR vé điện tử thật (`/van-hanh-chuyen/quet-qr/972` + Minh chứng Zipkin):** HDV quét hoặc dán mã QR thật từ Đơn `#7` (`SGU1.eyJkIjo5NzIsImIiOjcsImV4cCI6MTc5NjkwMzY0NX0.zugR...`) → bấm **Kiểm tra vé** → gọi `POST /api/v1/operations/departures/972/manifest/qr-resolve`. `TicketQrService` xác thực chữ ký **HMAC-SHA256** + khớp `departureId == 972` → panel bên phải hiển thị ngay **Đơn đặt chỗ #7 · 2 hành khách** sẵn sàng xác nhận lên xe.
     ![Bước 7.5: Màn hình Quét QR sau khi xác thực thành công mã SGU1 thật của Đơn #7](images/flows/f7-05-hdv-qr-verified.png)
     - **Minh chứng Zipkin thực tế (`traceId: 40c728351d0119a0e9655529c092631c`):** Chụp ngay sau khi bấm **Kiểm tra vé** — 2 services (`api-gateway` → `order-service`), **8 spans**, `POST /booking/operations/departures/{departureId}/manifest/qr-resolve`, HTTP `200`, tổng thời gian `41.267ms`.
     ![Bước 7.6: Minh chứng Zipkin — Trace đa service api-gateway → order-service khi HDV xác thực mã QR](images/flows/f7-07-zipkin-hdv-qr-trace.png)
  5. **Bước 5 — Ghi nhận Sự cố thực địa (Modal Sự cố):** HDV bấm **+ Báo sự cố nhanh**, chọn Mức độ (`Trung bình`), Phân loại theo Enum chuẩn (`Phương tiện / Vận hành` → `VEHICLE`), điền đầy đủ Tiêu đề & Mô tả chi tiết (≤ 2000 ký tự) → `POST .../incidents`.
     ![Bước 7.7: Modal Báo cáo sự cố chuyến đi đã điền đầy đủ mức độ, phân loại, tiêu đề và mô tả](images/flows/f7-06-hdv-incident-filled.png)
- **Cơ chế an toàn & Xử lý ngoại lệ:** Chống IDOR tuyệt đối trên 10/10 endpoint (HDV không được phân công chuyến truy cập vào trả **`HTTP 404`**); Điều hành viên không truy cập được `/admin/audit` (`SGU_SUPER_ADMIN`).
- **Kết quả đạt được:** Dữ liệu thực địa (điểm danh, xác thực QR HMAC, sự cố, báo cáo chuyến) đồng bộ tức thì về Điều hành viên và hỗ trợ xuất CSV đoàn.
- **Câu hỏi phản biện:** *Tại sao API vận hành HDV trả `404` thay vì `403` khi HDV B truy cập chuyến của HDV A?* → Để chống **ID Enumeration** (ẩn hoàn toàn việc mã chuyến đó có tồn tại hay không).

---

## Luồng 8: Giám sát Tập trung Metrics, Logs & Distributed Traces (Observability 5-Stack)

- **Mục đích:** Giám sát sức khỏe 5 microservices, phân tích lưu lượng/độ trễ thời gian thực sau mỗi thao tác E2E và truy vết lỗi xuyên suốt chỉ bằng một `traceId`.
- **Luồng đi chi tiết:**
  1. **Bước 1 — Tổng quan Metrics & Health trên Grafana (`http://127.0.0.1:3000`):** Chụp ngay sau khi chạy xong toàn bộ Luồng 1–7 — Prometheus scrape `/actuator/prometheus` của **8 targets** (gồm `api-gateway:8889` nội bộ, 2 replicas `catalog-service:8082`, `auth-service`, `order-service`, `ai-service`, `rabbitmq:15692`, `prometheus`). Dashboard `SGU Tour — 5-Service Overview` hiển thị **`Services Up = 6`**, **`Catalog HA Replicas Up = 2`**, **`HTTP 5xx Errors = 0`**, và các đỉnh nhịp **HTTP Request Rate** tăng đồng bộ theo đúng 5 services trong phiên E2E vừa thực hiện.
     ![Bước 8.1: Grafana Dashboard — SGU Tour 5-Service Overview ghi nhận lưu lượng E2E thực tế của cả 5 services](images/flows/f8-01-grafana-overview.png)
  2. **Bước 2 — Truy vấn Log tập trung có `traceId` trên Grafana Explore → Loki:** Promtail thu gom log Docker theo nhãn `{service=~"api-gateway|auth-service|catalog-service|order-service|ai-service"}` và đẩy `traceId`/`spanId` vào **`structured_metadata`** (Loki 3.1, tránh bùng nổ high-cardinality stream). Ảnh chụp hiển thị **105 dòng log thực tế** mới nhất của phiên E2E kèm `[traceId,spanId]` và `duration_ms`, có nút Derived Field nhảy thẳng sang Zipkin.
     ![Bước 8.2: Grafana Explore — Truy vấn Log tập trung từ Loki hiển thị log thực tế kèm traceId](images/flows/f8-02-grafana-loki-explore.png)
  3. **Bước 3 — Đối chiếu 5 Trace đa service thực tế trên Zipkin (`http://127.0.0.1:9411/zipkin/`):** Toàn bộ 5 nghiệp vụ chính ở các mục trên đều đã được minh chứng bằng trace đa service chụp đồng thời:
     - **Luồng 1 (Đăng nhập):** `fbaf1ba9c203bad0634e31e05b9dcb8b` (`api-gateway` → `auth-service`, 7 spans, `86.6ms`)
     - **Luồng 2 (Chi tiết Tour):** `a2f7bc580a99535cb04b3b3f167f6193` (`api-gateway` → `catalog-service`, 16 spans, `12.1ms` / `8.4ms`)
     - **Luồng 3 (AI Chatbot):** `2fe143fba454aec17441242c58f95eb6` (`api-gateway` → `ai-service`, 9 spans, `1.6s`)
     - **Luồng 4 (Booking/Invoice):** `6b11585d769f6d0df6e697799e9b15c2` (`api-gateway` → `order-service`, 8 spans, `18.3ms`)
     - **Luồng 7 (HDV Quét QR):** `40c728351d0119a0e9655529c092631c` (`api-gateway` → `order-service`, 8 spans, `41.3ms`)
- **Cơ chế an toàn & Xử lý ngoại lệ:** Actuator Gateway đóng trên cổng công khai `8888`, chỉ mở nội bộ `8889`; Zipkin cấu hình `-Xmx224m` & `MEM_MAX_SPANS=15000` (0 OOM crash-loop); 5 stack Observability có thể bật/tắt độc lập không ảnh hưởng ứng dụng chính.
- **Kết quả đạt được:** 3 trụ cột Metrics – Logs – Traces liên thông 100% theo `traceId`.
- **Câu hỏi phản biện:** *Tại sao trong môi trường thật đặt `TRACING_SAMPLING_PROBABILITY=0.2` thay vì `1.0`?* → Lấy mẫu 20% đủ để theo dõi hiệu năng và phát hiện nút thắt mà không làm đầy bộ nhớ Zipkin hay tăng tải mạng nội bộ; khi cần truy vết 100% cho 1 phiên demo hoặc request cụ thể chỉ cần bật `1.0` hoặc gửi header W3C `traceparent` với cờ sampled `01`.
