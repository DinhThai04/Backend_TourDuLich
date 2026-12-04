# 03. TÀI LIỆU CHUYÊN SÂU PHÂN HỆ: `catalog-service`

> **Phạm vi tài liệu:** Tài liệu kỹ thuật chuyên sâu cho **`catalog-service`** (`:8082`, triển khai **2 bản sao High Availability**, sở hữu schema `sgu_catalog` gồm 21 bảng). Bao gồm thiết kế dữ liệu cho 4 sub-domain (Tour/Lịch khởi hành, Bảng giá, Media Cloudinary, Tìm kiếm FULLTEXT + Redis), logic giữ/hoàn ghế chống oversell, kiểm soát bảo mật upload, kịch bản tự thực hành E2E và bộ câu hỏi mở rộng.

---

## 1. Kiến trúc 4 Sub-domain & Cơ sở dữ liệu `sgu_catalog` (21 bảng · User `sgu_catalog_user`)

`catalog-service` hợp nhất 4 miền dữ liệu sản phẩm có đặc thù **đọc nhiều (read-heavy, chiếm ~80–90% tổng lưu lượng truy cập)** vào một bounded context duy nhất nhằm loại bỏ độ trễ mạng nội bộ thừa giữa Tour – Pricing – File – Search và cho phép scale ngang đồng bộ cả 4 miền bằng 2 replicas:

| Sub-domain (`com.sgutour.catalog.*`) | Bảng CSDL chính (`sgu_catalog`) | Khóa / Chỉ mục / Trạng thái trọng yếu | Class xử lý cốt lõi |
|---|---|---|---|
| **1. Tour & Lịch khởi hành** (`tour.*`) | `tour`, `itinerary`, `location`, `vehicles`, `tour_departure`, `departure_meeting_point`, `departure_hold`, `tour_image_ids` | `ux_itinerary_tour_day (tour_id, day_number)`, `ix_departure_open`, `ix_departure_date`, `tour_departure.operational_status (OPEN / REPLACEMENT_ONLY / SUSPENDED)`, `departure_hold.status (HELD / RELEASED / EXPIRED)`, cột `version` chống ghi đè | `TourController`, `TourDepartureController`, `InternalTourDepartureController`, `ItineraryController`, `LocationController`, `VehicleController`, `MeetingPointController`, `TourService` |
| **2. Bảng giá** (`pricing.*`) | `prices` | Giá nguyên VND trong `[0, 9.999.999.999]`, `adult_price > 0`; tách 4 nhóm tuổi (`ADULT`, `CHILD`, `TODDLER`, `INFANT`) + `single_supplement_price` | `TourPriceController`, `InternalPricingController`, `VndPricePolicy`, `PriceBatchBodyFilter` |
| **3. Media / Cloudinary** (`file.*`) | `file_mgmt`, `file_reference`, `avatar_media_lock`, `tour_media_lock` | Lưu Cloudinary `public_id` & HTTPS URL; khóa tombstone (`avatar_media_lock`, `tour_media_lock`) ngăn tái tạo media đã xóa | `FileController`, `InternalFileController`, `FileService`, `ImageUploadPolicy`, `AvatarWritePolicy` |
| **4. Tìm kiếm & Cache** (`search.*`) | MySQL `FULLTEXT` index trên `tour` + Redis 7.2 | Cache key gắn biến `generation` để vô hiệu hóa toàn cục $O(1)$; phân trang có thứ tự ổn định | `TourSearchController`, `SearchCatalogController` |
| **5. Bảo mật nội bộ** (`common.*`) | — | Header `X-Internal-Tour-Key`, `X-Internal-Pricing-Key`, `X-Internal-File-Key` so sánh hằng thời gian (`MessageDigest.isEqual`) | `InternalCatalogAuthFilter`, `CatalogSnapshotAccessFilter` |

---

## 2. Bản đồ Endpoint đầy đủ của `catalog-service`

| Nhóm API (qua Gateway `/api/v1`) | Method | Quyền truy cập | Chức năng & Quy tắc xử lý |
|---|---|---|---|
| `/tour/tours/list`, `/tours/random-3`, `/tours/{id}`, `/tours/search` | `GET` | Công khai | Danh sách phân trang, 3 tour nổi bật, chi tiết tour, tìm kiếm FULLTEXT + lọc điểm đến/giá/ngày đi (cache Redis). |
| `/tour/tours`, `/tour/tours/{id}` | `POST` / `PUT` / `DELETE` | Admin (`TOUR_*`) | CRUD tour; từ chối xóa tour đã có lịch sử booking/dời lịch; tự động tăng cache `generation` khi ghi. |
| `/tour/tour-departures/tour/{id}`, `/tour/itineraries/tour/{id}` | `GET` | Công khai | Lấy danh sách lịch khởi hành còn mở (`available_seats`) và lịch trình từng ngày. |
| `/tour/departures/{id}/confirm-departure` | `POST` | HDV được gán / Điều hành | Chuyển trạng thái vận hành chuyến sang `IN_PROGRESS` (idempotent; yêu cầu lý do nếu xác nhận trễ giờ `OVERDUE_UNCONFIRMED`). |
| `/tour/locations/**`, `/tour/vehicles/**`, `/tour/meeting-points/**` | `GET` / `POST` / `PUT` | Đọc công khai; Ghi cần quyền Admin | Quản lý địa điểm (`DEPARTURE`/`DESTINATION`), phương tiện và điểm đón tập trung. |
| `/pricing/prices`, `/pricing/prices/batch` | `GET` / `POST` / `PUT` | Đọc công khai; Ghi cần quyền Giá | Tạo/sửa bảng giá qua `VndPricePolicy`; `/prices/batch` lấy giá nhiều tour trong 1 lời gọi tránh N+1. |
| `/file/media/uploadTour/**`, `/media/uploadAvt/**`, `/media/download/**` | `POST` / `GET` | JWT (tải xuống giới hạn `60/phút/IP`) | Kiểm tra tệp bằng `ImageUploadPolicy`, đẩy ảnh lên Cloudinary và ghi metadata vào `file_mgmt`. |
| `/internal/tour/**`, `/internal/pricing/**`, `/internal/file/**` | Nội bộ Docker | `X-Internal-*-Key` | Giữ/trả ghế nguyên tử cho `order-service`, lấy giá nội bộ cho quote, dọn media khi xóa tài khoản/tour. |

---

## 3. Giải phẫu Logic Code & Các cơ chế cốt lõi

### 3.1. Giữ chỗ & Hoàn ghế nguyên tử (Chống bán quá chỗ — Oversell)
Đây là điểm giao thoa quan trọng nhất giữa `order-service` và `catalog-service`:
1. Khi khách đặt tour, `order-service` gọi đồng bộ `InternalTourDepartureController` (đi qua `InternalCatalogAuthFilter` kiểm tra `X-Internal-Tour-Key`).
2. Trong 1 transaction DB trên `sgu_catalog`, hệ thống **khóa dòng `tour_departure`** (pessimistic lock / kiểm tra điều kiện nguyên tử), xác minh:
   - `operational_status == OPEN`, `departure_date` ở tương lai.
   - `available_seats >= requestedSeats` (sức chứa `1..32767`).
   - Kiểm tra `holdId` chưa tồn tại trong `departure_hold` (chống trừ ghế 2 lần khi gọi retry).
3. Nếu hợp lệ: cập nhật `available_seats = available_seats - requestedSeats` và `INSERT` bản ghi `departure_hold` (`status = HELD`, `expires_at`).
4. Khi booking hủy hoặc hết hạn 15 phút: `order-service` gọi API hoàn ghế → tìm đúng `holdId`, chỉ cộng lại `available_seats` nếu `departure_hold.status == HELD` rồi đổi thành `RELEASED`/`EXPIRED` (đảm bảo **idempotent** 100%).

### 3.2. Kiểm soát Bảng giá (`VndPricePolicy` & Batch API)
- Mọi giá tiền đều lưu và tính bằng **số nguyên VND** trong phạm vi `0 – 9.999.999.999` (`adult_price > 0`), loại bỏ hoàn toàn sai số làm tròn của `float`/`double` khi nhân nhiều hành khách và đối chiếu với VNPay.
- Khi trang danh sách tour hiển thị 10–20 tour, thay vì gọi 10–20 lần API lấy giá lẻ (N+1), hệ thống sử dụng `POST /pricing/prices/batch` (kiểm soát kích thước payload bởi `PriceBatchBodyFilter`).

### 3.3. Phòng thủ Upload Media (`ImageUploadPolicy` & Tombstone)
- **Xác thực Magic Bytes:** Đọc trực tiếp các byte đầu tệp để xác nhận định dạng `JPEG`, `PNG`, `WebP`; không tin header `Content-Type` do client gửi.
- **Chống XSS & Image Bomb:** Chặn hoàn toàn file `SVG` (có thể nhúng `<script>`), giới hạn tối đa **10 ảnh/lượt**, **5 MiB/ảnh** (tổng 25 MiB), avatar ≤ **2 MiB**, độ phân giải tối đa **20 triệu pixel** và giới hạn số luồng giải mã ảnh đồng thời để tránh tràn bộ nhớ JVM.
- **Tombstone & Orphan Cleanup:** Khi xóa tài khoản (`auth.account.deleted.v1`) hoặc xóa ảnh tour (`tour.gallery.detach.requested.v1`), `FileService` kiểm tra `file_reference` còn tham chiếu hay không trước khi xóa trên Cloudinary và dùng `avatar_media_lock`/`tour_media_lock` ngăn sự kiện đến trễ tái tạo ảnh đã xóa.

### 3.4. Tìm kiếm MySQL FULLTEXT + Redis Cache Generation & High Availability ×2
- **Tìm kiếm & Vô hiệu hóa Cache $O(1)$:** Truy vấn FULLTEXT kết hợp bộ lọc trực tiếp trên MySQL 8.4 (không có độ trễ đồng bộ index như Elasticsearch). Kết quả cache vào Redis 7.2 với key chứa số `generation`. Khi có thao tác ghi lên tour/giá/lịch, tăng `generation` để toàn bộ cache cũ tự động hết hiệu lực mà không cần quét `KEYS *`.
- **High Availability (`deploy.replicas: 2`):** Hai container `sgu-tour-catalog-service-1` và `sgu-tour-catalog-service-2` cùng phục vụ tên miền nội bộ `catalog-service:8082`. Docker DNS tự động phân tải; dừng 1 replica không làm gián đoạn dịch vụ.

---

## 4. Hướng dẫn tự thực hành E2E phân hệ Catalog

1. **Kiểm chứng tìm kiếm & chi tiết tour:**
   - Truy cập `http://localhost/tours` → tìm từ khóa *"Hà Giang"* hoặc lọc khoảng giá → mở `/tours/detail/15` → kiểm tra Network tab thấy `/tour/tours/15`, `/itineraries/tour/15`, `/tour-departures/tour/15`, `/pricing/prices/batch` đều `200 OK` trong < 50ms và 100% ảnh Cloudinary tải thành công.
2. **Kiểm chứng trừ ghế & hoàn ghế nguyên tử:**
   - Ghi nhận `available_seats` của 1 lịch khởi hành (VD: `36`).
   - Đặt 1 booking (1 khách) → kiểm tra `available_seats` giảm xuống `35` và có bản ghi `HELD` trong `sgu_catalog.departure_hold`.
   - Hủy booking (khi đang `HELD`) hoặc chờ hết hạn → xác nhận `available_seats` quay về đúng `36`.
3. **Kiểm chứng Zero-Downtime High Availability (×2 Replicas):**
   - Chạy `docker stop sgu-tour-catalog-service-2`.
   - Mở lại `http://localhost/tours` và gọi `curl -s http://localhost:8888/api/v1/tour/tours/list | head -c 200` → xác nhận hệ thống vẫn trả **`HTTP 200`** mượt mà.
   - Mở Grafana (`:3000`) thấy `Catalog HA Replicas Up` chuyển `2 → 1`, sau đó chạy `docker start sgu-tour-catalog-service-2` để thấy phục hồi về `2`.
4. **Kiểm chứng bảo vệ `/internal/**`:**
   - Gọi thử `/api/v1/internal/tour/...` qua Gateway `:8888` → xác nhận bị chặn hoàn toàn.

---

## 5. Câu hỏi mở rộng chuyên sâu & Đáp án

1. **Khi 2 người cùng bấm đặt chiếc ghế cuối cùng trong cùng 1 mili-giây, cơ chế nào đảm bảo không bị âm ghế?**
   → Transaction trong `catalog-service` khóa dòng `tour_departure` trước khi kiểm tra `available_seats >= qty` và trừ ghế. Transaction thứ hai phải đợi khóa nhả, đọc lại thấy `available_seats = 0` và bị từ chối ngay.
2. **Nếu `order-service` gọi hoàn ghế 2 lần cho cùng 1 `holdId` do mạng timeout và retry, ghế có bị cộng thừa không?**
   → Không. `departure_hold` lưu trạng thái theo `holdId` duy nhất; lần đầu chuyển `HELD → RELEASED` và cộng ghế, lần thứ hai thấy không còn `HELD` nên bỏ qua (idempotent).
3. **Tại sao bảng `tour` chỉ lưu tham chiếu `price_id` thay vì gộp thẳng 4 cột giá vào bảng `tour`?**
   → Tách bảng `prices` giúp quản lý tập trung biểu giá theo 4 nhóm tuổi + phụ thu phòng đơn, dễ áp dụng chung cho nhiều lịch và kiểm tra đồng bộ qua `VndPricePolicy`. Còn giá đã bán cho khách được chụp cứng vào `sgu_order.booking_price_snapshot` nên không bị ảnh hưởng khi bảng giá thay đổi.
4. **Tại sao không dùng kiểu `double`/`float` cho tiền tệ VND?**
   → Số thực dấu phẩy động có sai số biểu diễn nhị phân (ví dụ `0.1 + 0.2 != 0.3`), có thể gây lệch 1 đồng khi đối chiếu chữ ký `vnp_Amount` của VNPay. Dùng số nguyên VND (`VndPricePolicy`) đảm bảo tính toán chính xác tuyệt đối.
5. **So sánh ưu và nhược điểm của MySQL FULLTEXT + Redis so với Elasticsearch trong đồ án này?**
   → *Ưu điểm:* Không mất > 1.5 GB RAM cho Elasticsearch, không có độ trễ đồng bộ dữ liệu (sửa tour thấy ngay), đơn giản hóa vận hành. *Nhược điểm:* Không hỗ trợ tốt tìm kiếm mờ (fuzzy typo tolerance) hay phân tích ngữ nghĩa phức tạp ở quy mô hàng triệu bản ghi — khi quy mô tăng lớn có thể tách lại lớp search mà không đổi API hợp đồng.
6. **Vì sao xóa cache Redis bằng cách tăng biến `generation` lại tốt hơn `KEYS *` + `DEL`?**
   → Redis xử lý lệnh trên 1 luồng chính; lệnh `KEYS *` quét toàn bộ keyspace ($O(N)$) làm đóng băng Redis với mọi request khác. Tăng `generation` chỉ tốn $O(1)$ và vô hiệu hóa tức thì tất cả cache key cũ (key cũ tự hết hạn theo TTL).
7. **Tại sao `ImageUploadPolicy` phải đọc magic bytes thay vì kiểm tra đuôi file `.jpg`/`.png` hoặc `Content-Type`?**
   → Đuôi file và header `Content-Type` do client gửi lên nên rất dễ giả mạo (ví dụ đổi đuôi `.html`/`.svg`/`.exe` thành `.jpg`). Đọc magic bytes đầu tệp xác nhận đúng cấu trúc nhị phân của ảnh thật; đồng thời giới hạn 20 triệu pixel giúp chống tấn công image bomb gây OOM.
8. **Tại sao chỉ scale `catalog-service` lên 2 replicas mà không scale `order-service` trong cấu hình mặc định?**
   → Trong hệ thống đặt tour, traffic đọc/tìm kiếm/xem chi tiết ở `catalog-service` chiếm 80–90% tổng tải; scale `catalog-service` mang lại hiệu quả HA rõ rệt nhất trong ngân sách tài nguyên hợp lý. Tuy nhiên `order-service` vẫn đã gắn sẵn `@SchedulerLock` trên toàn bộ 11 worker để sẵn sàng scale đa replica khi cần.
9. **Vì sao không cho xóa một tour hoặc lịch khởi hành đã có lịch sử booking?**
   → Xóa bản ghi `tour` hoặc `tour_departure` đang được `sgu_order.booking` tham chiếu logic sẽ làm hỏng trang lịch sử đơn hàng, hóa đơn và báo cáo doanh thu của khách hàng/quản trị. Thay vào đó hệ thống chỉ cho tạm dừng mở bán (`SUSPENDED`).
10. **Nếu 1 ảnh vừa bị xóa bởi sự kiện `auth.account.deleted.v1` nhưng 1 request cũ đến trễ cố ghi lại metadata ảnh đó thì điều gì xảy ra?**
    → Bảng khóa tombstone (`avatar_media_lock` / `tour_media_lock`) ghi nhận trạng thái đã xóa, ngăn request cũ tái tạo lại bản ghi ảnh mồ côi.
