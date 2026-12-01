# SGU Tour Du Lịch — Tài Liệu Cơ Sở Dữ Liệu & Hướng Dẫn Khởi Tạo (MySQL 8.4)

> **Hệ quản trị CSDL:** MySQL 8.4 (`utf8mb4` / `utf8mb4_unicode_ci`)  
> **Kiến trúc dữ liệu:** 5 Microservices → **3 Schema độc lập** (`sgu_auth`, `sgu_catalog`, `sgu_order`) — **82 bảng**  
> **Cô lập bảo mật:** 3 tài khoản MySQL đặc quyền tối thiểu (*Least-Privilege DML*), **0 khóa ngoại liên-schema** (*Zero Cross-Schema FK*)

---

## 1. Kiến Trúc Ánh Xạ: Tại Sao 5 Microservices Dùng 3 Schema MySQL?

Hệ thống **SGU Tour Du Lịch** gồm **5 microservice** (theo kiến trúc Bounded Context tinh gọn), nhưng chỉ cần **3 schema MySQL cô lập** vì 2 dịch vụ là **stateless** (không lưu trữ dữ liệu quan hệ riêng):

| # | Microservice | Vai trò | Schema MySQL | Tài khoản DB | Số bảng |
|---|---|---|---|---|---:|
| 1 | `api_gateway` | Cổng định tuyến, xác thực JWT, rate limiting | *(Không có — Stateless)* | — | 0 |
| 2 | `ai_service` | Trợ lý AI tư vấn tour (Gemini + RAG qua Catalog API) | *(Không có — Stateless)* | — | 0 |
| 3 | `auth_service` | Xác thực, phân quyền RBAC, hồ sơ khách hàng, đánh giá, hồ sơ HDV | `sgu_auth` | `sgu_auth_user` | **12** |
| 4 | `catalog_service` | Danh mục tour, bảng giá, lịch khởi hành, điểm đón, media Cloudinary, đồng bộ Elasticsearch | `sgu_catalog` | `sgu_catalog_user` | **21** |
| 5 | `order_service` | Đặt tour, giữ chỗ, thanh toán VNPay/MoMo, hóa đơn, vận hành chuyến đi (HDV), thông báo email, báo cáo & đối soát | `sgu_order` | `sgu_order_user` | **49** |
| | **Tổng cộng** | | **3 Schema** | **3 User cô lập** | **82** |

### Nguyên tắc cô lập dữ liệu (*Database-per-Bounded-Context*)
1. **Cô lập mức quyền MySQL:** Mỗi tài khoản (`sgu_auth_user`, `sgu_catalog_user`, `sgu_order_user`) **chỉ** được cấp 4 quyền DML cơ bản (`SELECT, INSERT, UPDATE, DELETE`) trên đúng schema của dịch vụ mình — **không có** `DROP`, `ALTER`, `CREATE`, `SUPER`, và bị từ chối truy cập chéo sang schema khác.
2. **Không có khóa ngoại xuyên schema (0 Cross-Schema FK):** Mọi ràng buộc toàn vẹn vật lý (`FOREIGN KEY`) chỉ nằm trong cùng một schema (22 khóa ngoại nội-schema). Liên kết giữa các dịch vụ (ví dụ `sgu_order.booking.account_id → sgu_auth.users.id`, `sgu_order.booking.tour_departure_id → sgu_catalog.tour_departure.id`) là **tham chiếu logic**, được đồng bộ nhất quán qua **Transactional Outbox / Inbox + Kafka** và **Saga Pattern**.
3. **Chống thay đổi schema ngoài kiểm soát:** Các service Spring Boot chạy với Hibernate `ddl-auto: none` (hoặc `validate`), toàn bộ DDL được quản lý tập trung trong bộ SQL hợp nhất tại `data_seed/`.

---

## 2. Cấu Trúc Thư Mục `data_seed/`

| Đường dẫn | Mục đích |
|---|---|
| `sgu_tour_all.sql` | **File SQL tổng hợp duy nhất** (~347 KB): tạo và nạp đầy đủ cả 3 schema (`sgu_auth`, `sgu_catalog`, `sgu_order`) + toàn bộ dữ liệu demo trong 1 lệnh import. |
| `consolidated/01_sgu_auth.sql` | Schema & dữ liệu nền `sgu_auth` (12 bảng, gồm `users.date_of_birth`, `reviews.moderation_status`, 4 tài khoản HDV/Điều hành, `tour_guide_profile`, `guide_unavailability`). |
| `consolidated/02_sgu_catalog.sql` | Schema & dữ liệu nền `sgu_catalog` (21 bảng, 15 tour, bảng giá, lịch khởi hành động đến tháng 01 năm sau + 6 chuyến demo HDV `9001..9006`). |
| `consolidated/03_sgu_order.sql` | Schema & dữ liệu nền `sgu_order` (49 bảng, đơn hàng mẫu, đầy đủ hóa đơn & thanh toán cho `user1` `#7, #9, #11` và `user2` `#8, #10`, hồ sơ vận hành HDV). |
| `import-db.sh` | **Script tự động 1 bước cho Linux / macOS** (hỗ trợ Docker & MySQL local, tự cấp quyền 3 user và in bảng kiểm chứng). |
| `import-db.ps1` | **Script tự động 1 bước cho Windows PowerShell** (tương đương `import-db.sh`). |
| `provision-consolidated-users.sh` | Hook tự động của Docker Compose (`/docker-entrypoint-initdb.d/04-users.sh`) để tạo 3 user least-privilege khi khởi tạo volume trống. |
| `seed-hdv-demo.sql` | Script bổ sung idempotent cho luồng HDV (dữ liệu đã được tích hợp sẵn vào `01..03` và `sgu_tour_all.sql`; giữ lại để chạy riêng khi cần). |
| `erd/sgu_tour_erd_overview.png` | Ảnh sơ đồ ERD tổng thể 82 bảng. |
| `erd/sgu_tour_erd.dbml` | Mã nguồn DBML chuẩn (có thể mở trực tiếp trên [dbdiagram.io](https://dbdiagram.io)). |

---

## 3. Kiểm Kê Chi Tiết 3 Schema (82 Bảng)

### 3.1. Schema `sgu_auth` — 12 bảng (`auth_service`)

| Nhóm nghiệp vụ | Bảng | Mô tả chức năng |
|---|---|---|
| **Tài khoản & RBAC (6)** | `users`, `roles`, `permissions`, `permission_role`, `invalidated_token`, `user_account_event` | Quản lý người dùng (gồm `date_of_birth`, `must_change_password`, `avatar_version`), vai trò (`ADMIN`, `USER`, `Hướng dẫn viên`, `Điều hành viên`), phân quyền chi tiết `PERM:<CODE>`, blacklist JWT và lịch sử khóa/mở tài khoản. |
| **Hướng dẫn viên (2)** | `tour_guide_profile`, `guide_unavailability` | Hồ sơ thẻ HDV (quốc tế/nội địa, ngày hết hạn thẻ, ngoại ngữ, chuyên tuyến) và lịch nghỉ phép / bận của HDV. |
| **Đánh giá (1)** | `reviews` | Đánh giá tour của khách hàng kèm cột kiểm duyệt `moderation_status` (`APPROVED`, `PENDING`, `HIDDEN`). |
| **Hạ tầng Event & Audit (3)** | `auth_outbox`, `auth_inbox`, `operation_audit` | Transactional Outbox/Inbox cho Kafka và nhật ký thao tác quản trị. |

### 3.2. Schema `sgu_catalog` — 21 bảng (`catalog_service`)

| Nhóm nghiệp vụ | Bảng | Mô tả chức năng |
|---|---|---|
| **Danh mục Tour & Giá (6)** | `tour`, `prices`, `itinerary`, `location`, `vehicles`, `tour_image_ids` | Thông tin 15 tour mẫu, bảng giá theo độ tuổi (người lớn, trẻ em, trẻ nhỏ, em bé, phụ thu phòng đơn), lịch trình từng ngày, địa điểm đi/đến, phương tiện và danh sách ảnh. |
| **Lịch khởi hành & Điểm đón (4)** | `tour_departure`, `departure_hold`, `departure_meeting_point`, `departure_extra_meeting_point` | Đợt khởi hành, kiểm soát tồn chỗ lạc quan (`version`), giữ chỗ tạm thời, điểm đón chính và điểm đón phụ. |
| **Quản lý Media (4)** | `file_mgmt`, `file_reference`, `tour_media_lock`, `avatar_media_lock` | Quản lý tài nguyên Cloudinary, liên kết đối tượng và khóa chống tranh chấp khi tải/xóa ảnh. |
| **Hạ tầng Event & Audit (7)** | `tour_outbox`, `tour_inbox`, `pricing_outbox`, `pricing_inbox`, `file_outbox`, `file_inbox`, `operation_audit` | Outbox/Inbox theo từng sub-domain (Tour, Pricing, File) và audit thao tác giá/tour. |

### 3.3. Schema `sgu_order` — 49 bảng (`order_service`)

| Nhóm nghiệp vụ | Bảng | Mô tả chức năng |
|---|---|---|
| **Đặt chỗ & Hành khách (7)** | `booking`, `booking_reservation`, `customer`, `booking_price_snapshot`, `booking_pickup_snapshot`, `booking_change`, `booking_change_event` | Đơn đặt tour, giữ chỗ có thời hạn (15 phút), danh sách hành khách, snapshot bất biến về giá & điểm đón tại thời điểm đặt, quy trình dời lịch/hủy đơn. |
| **Vận hành chuyến & HDV (9)** | `departure_manifest`, `departure_guide_assignment`, `departure_guide_lock`, `departure_attendance`, `departure_itinerary_progress`, `departure_incident`, `departure_trip_report`, `departure_operation_event`, `departure_change` | Điều phối phân công HDV (xác nhận/từ chối), điểm danh hành khách (QR/thủ công: `BOARDED`, `RETURNED`, `SEPARATED`, `NO_SHOW`), tiến độ lịch trình, báo cáo sự cố, báo cáo kết thúc chuyến (`SUBMITTED`/`APPROVED`) và nhật ký vận hành. |
| **Thanh toán & Hóa đơn (7)** | `invoice`, `payment`, `vnpay_transaction`, `momo_transaction`, `payment_reconciliation`, `payment_reconciliation_event`, `payment_saga` | Hóa đơn, bản ghi thanh toán, giao dịch cổng VNPay/MoMo, đối soát giao dịch và điều phối Saga thanh toán. |
| **Thông báo & Email (5)** | `mail_template`, `mail_outbox`, `mail_delivery_attempt`, `mail_suppression`, `user_notification` | Mẫu email, hàng đợi gửi mail bất đồng bộ (tích hợp SMTP / n8n), theo dõi retry và thông báo trong ứng dụng. |
| **Báo cáo Read-Model (6)** | `ops_booking`, `ops_invoice`, `ops_payment`, `ops_refund`, `ops_tour`, `ops_user` | Các bảng chiếu (CQRS Projection) phục vụ dashboard thống kê doanh thu & vận hành mà không cần truy vấn chéo schema. |
| **Hạ tầng Event, Saga & DLQ (15)** | `booking_saga`, `booking_outbox`, `booking_inbox`, `booking_dead_letter`, `payment_outbox`, `payment_inbox`, `invoice_outbox`, `invoice_inbox`, `invoice_dead_letter`, `notification_outbox`, `notification_inbox`, `notification_dead_letter`, `reporting_outbox`, `reporting_inbox`, `operation_audit` | Đảm bảo giao tiếp bất đồng bộ tin cậy (At-Least-Once + Idempotent Consumer + Dead-Letter Queue). |

---

## 4. Sơ Đồ Quan Hệ Thực Thể (ERD)

> **Tệp ERD đầy đủ:** Xem ảnh độ phân giải cao tại [erd/sgu_tour_erd_overview.png](erd/sgu_tour_erd_overview.png) hoặc mở mã nguồn DBML [erd/sgu_tour_erd.dbml](erd/sgu_tour_erd.dbml) trên `dbdiagram.io`.

![SGU Tour ERD Overview](erd/sgu_tour_erd_overview.png)

### Sơ đồ Mermaid cốt lõi (3 Schema & Quan hệ liên-dịch vụ)

```mermaid
erDiagram
    %% ===== sgu_auth =====
    ROLES ||--o{ USERS : "role_id (FK)"
    ROLES ||--o{ PERMISSION_ROLE : "role_id (FK)"
    PERMISSIONS ||--o{ PERMISSION_ROLE : "permission_id (FK)"
    USERS ||--o| TOUR_GUIDE_PROFILE : "user_id (FK)"
    USERS ||--o{ GUIDE_UNAVAILABILITY : "user_id (FK)"
    USERS ||--o{ REVIEWS : "user_id (FK)"

    %% ===== sgu_catalog =====
    LOCATION ||--o{ TOUR : "departure / destination (FK)"
    VEHICLES ||--o{ TOUR : "vehicle_id (FK)"
    PRICES ||--|| TOUR : "price_id (FK)"
    TOUR ||--o{ TOUR_DEPARTURE : "tour_id (FK)"
    TOUR ||--o{ ITINERARY : "tour_id (FK)"
    TOUR ||--o{ TOUR_IMAGE_IDS : "tour_id (FK)"
    TOUR_DEPARTURE ||--o| DEPARTURE_MEETING_POINT : "departure_id (FK)"
    TOUR_DEPARTURE ||--o{ DEPARTURE_EXTRA_MEETING_POINT : "departure_id (FK)"

    %% ===== sgu_order =====
    BOOKING ||--o{ CUSTOMER : "booking_id (FK)"
    BOOKING ||--|| BOOKING_PRICE_SNAPSHOT : "booking_id (FK)"
    BOOKING ||--o| BOOKING_RESERVATION : "booking_id (FK)"
    BOOKING ||--o| BOOKING_PICKUP_SNAPSHOT : "booking_id (FK)"
    BOOKING ||--o| INVOICE : "booking_id (logical)"
    BOOKING ||--o{ PAYMENT : "booking_id (logical)"
    BOOKING ||--o{ VNPAY_TRANSACTION : "booking_id (logical)"
    DEPARTURE_MANIFEST ||--o| DEPARTURE_GUIDE_ASSIGNMENT : "departure_id"
    DEPARTURE_MANIFEST ||--o{ DEPARTURE_ATTENDANCE : "departure_id"
    DEPARTURE_MANIFEST ||--o| DEPARTURE_TRIP_REPORT : "departure_id"
    DEPARTURE_MANIFEST ||--o{ DEPARTURE_INCIDENT : "departure_id"

    %% ===== Cross-Schema Logical References (0 Physical FK) =====
    USERS }o..o{ BOOKING : "account_id (logical)"
    USERS }o..o{ DEPARTURE_GUIDE_ASSIGNMENT : "guide_account_id (logical)"
    TOUR_DEPARTURE }o..o{ BOOKING : "tour_departure_id (logical)"
    TOUR_DEPARTURE }o..o| DEPARTURE_MANIFEST : "departure_id (logical)"
```

---

## 5. Tài Khoản Demo Cài Sẵn (Out-of-the-Box)

Toàn bộ tài khoản sau đã được nạp sẵn ngay khi import database:

| Vai trò | Email đăng nhập | Username | Mật khẩu | Ghi chú nghiệp vụ |
|---|---|---|---|---|
| **Quản trị viên (Admin)** | `admin@example.com` | `admin` | `admin123` *(hoặc theo cấu hình demo)* | Toàn quyền hệ thống (RBAC full permissions) |
| **Khách hàng mẫu** | `user1@gmail.com` | `user1` | `user12345` | Có sẵn 3 đơn `CONFIRMED/PAID` (`#7, #9, #11`) kèm đầy đủ **Hóa đơn (`invoice`)** và **Thanh toán (`payment`)** |
| **Khách hàng mẫu** | `user2@gmail.com` .. `user10@gmail.com` | `user2` .. `user10` | `user12345` | `user2` có sẵn đơn `#8, #10` kèm hóa đơn `PAID` |
| **Điều hành viên** | `dieu.hanh@sgu-tour.example` | `dieu_hanh` | `user12345` | 4 quyền điều phối: `GUIDES_READ`, `GUIDES_MANAGE`, `DEPARTURES_OPERATE`, `TRIP_REPORTS_REVIEW` |
| **Hướng dẫn viên 1** | `hdv.an@sgu-tour.example` | `hdv_an` | `user12345` | Mã `HDV-0001`, thẻ Quốc tế còn hạn 365 ngày; phụ trách chuyến `BOARDING`, `IN_PROGRESS`, `COMPLETED` |
| **Hướng dẫn viên 2** | `hdv.binh@sgu-tour.example` | `hdv_binh` | `user12345` | Mã `HDV-0002`, thẻ Nội địa sắp hết hạn (+20 ngày); có báo cáo `SUBMITTED` chờ duyệt & 1 chuyến `DECLINED` |
| **Hướng dẫn viên 3** | `hdv.chi@sgu-tour.example` | `hdv_chi` | `user12345` | Mã `HDV-0003`, trạng thái `ON_LEAVE` (có lịch nghỉ phép đang hiệu lực) |

---

## 6. Hướng Dẫn Import 1 Bước Tự Động (Khuyến Nghị)

> **Lưu ý khi dùng Docker Compose:** Nếu chạy `docker compose up -d` lần đầu trên volume trống, MySQL **tự động** chạy `01_sgu_auth.sql`, `02_sgu_catalog.sql`, `03_sgu_order.sql` và `provision-consolidated-users.sh` — **không cần** chạy thêm thao tác nào.  
> Các script 1 bước dưới đây dùng khi cần **import lại / nạp vào MySQL local / kiểm thử trên container độc lập**.

### 6.1. Trên Linux / macOS (`import-db.sh`)

```bash
cd Backend_TourDuLich

# Cách A: Nạp vào container Docker đang chạy (tự đọc mật khẩu từ file .env nếu có)
./data_seed/import-db.sh

# Cách B: Reset sạch 3 schema và nạp lại vào container chỉ định
./data_seed/import-db.sh --mode docker --container sgu-tour-mysql-1 --password <MYSQL_ROOT_PASSWORD> --reset

# Cách C: Nạp trực tiếp vào MySQL 8.4 cài local (XAMPP / MySQL Server)
./data_seed/import-db.sh --mode local --host 127.0.0.1 --port 3306 --user root --password <ROOT_PASS>

# Tùy chọn nâng cao: nạp từ 3 file tách rời thay vì file gộp
./data_seed/import-db.sh --source split --reset
```

### 6.2. Trên Windows PowerShell (`import-db.ps1`)

```powershell
cd Backend_TourDuLich

# Cách A: Nạp vào container Docker đang chạy (tự đọc .env nếu có)
.\data_seed\import-db.ps1

# Cách B: Reset sạch và nạp lại vào container chỉ định
.\data_seed\import-db.ps1 -Mode docker -Container sgu-tour-mysql-1 -Password "<MYSQL_ROOT_PASSWORD>" -Reset

# Cách C: Nạp trực tiếp vào MySQL 8.4 local
.\data_seed\import-db.ps1 -Mode local -HostName 127.0.0.1 -Port 3306 -User root -Password "<ROOT_PASS>"
```

Script tự động thực hiện đủ 4 bước:
1. Kiểm tra kết nối MySQL 8.4 sẵn sàng.
2. Import toàn bộ 3 schema + dữ liệu mẫu (`sgu_tour_all.sql` hoặc `consolidated/01..03_*.sql`).
3. Khởi tạo và cấp đúng quyền tối thiểu (`SELECT, INSERT, UPDATE, DELETE`) cho 3 user `sgu_auth_user`, `sgu_catalog_user`, `sgu_order_user`.
4. Chạy kiểm chứng tự động và in báo cáo: số bảng (`12 / 21 / 49 = 82`), số bản ghi demo, hóa đơn `user1` (`#7, #9, #11`), và kiểm tra cô lập quyền (`sgu_order_user` bị từ chối truy cập `sgu_auth.users`).

---

## 7. Hướng Dẫn Import Thủ Công Từng Bước

### 7.1. Bằng MySQL CLI (Khuyên dùng khi chấm bài nhanh)

#### Phương án 1 — Import 1 file gộp duy nhất (`sgu_tour_all.sql`)
```bash
mysql --default-character-set=utf8mb4 -h 127.0.0.1 -P 3306 -u root -p < data_seed/sgu_tour_all.sql
```

#### Phương án 2 — Import tuần tự 3 file schema tách rời
```bash
mysql --default-character-set=utf8mb4 -h 127.0.0.1 -P 3306 -u root -p < data_seed/consolidated/01_sgu_auth.sql
mysql --default-character-set=utf8mb4 -h 127.0.0.1 -P 3306 -u root -p < data_seed/consolidated/02_sgu_catalog.sql
mysql --default-character-set=utf8mb4 -h 127.0.0.1 -P 3306 -u root -p < data_seed/consolidated/03_sgu_order.sql
```

#### Bước cấp quyền 3 tài khoản cô lập (bắt buộc khi chạy backend)
```sql
CREATE USER IF NOT EXISTS 'sgu_auth_user'@'%' IDENTIFIED BY '<MYSQL_AUTH_PASSWORD>';
CREATE USER IF NOT EXISTS 'sgu_catalog_user'@'%' IDENTIFIED BY '<MYSQL_CATALOG_PASSWORD>';
CREATE USER IF NOT EXISTS 'sgu_order_user'@'%' IDENTIFIED BY '<MYSQL_ORDER_PASSWORD>';

GRANT SELECT, INSERT, UPDATE, DELETE ON sgu_auth.*    TO 'sgu_auth_user'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON sgu_catalog.* TO 'sgu_catalog_user'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON sgu_order.*   TO 'sgu_order_user'@'%';
FLUSH PRIVILEGES;
```

### 7.2. Bằng MySQL Workbench (Giao diện đồ họa)

1. Mở **MySQL Workbench** và kết nối tới MySQL 8.4 bằng tài khoản `root`.
2. Vào menu **Server → Data Import**.
3. Chọn **Import from Self-Contained File** → trỏ tới `Backend_TourDuLich/data_seed/sgu_tour_all.sql` (hoặc import lần lượt 3 file trong `data_seed/consolidated/`).
4. Để trống *Default Target Schema* (vì file SQL đã tự có lệnh `CREATE DATABASE IF NOT EXISTS` và `USE` cho cả 3 schema).
5. Bấm **Start Import** và chờ hoàn tất (khoảng 3–5 giây).
6. Mở **Query Tab**, chạy đoạn SQL cấp quyền 3 user ở mục 7.1.
7. Bấm **Refresh** ở panel *Schemas* để thấy 3 database `sgu_auth` (12 bảng), `sgu_catalog` (21 bảng), `sgu_order` (49 bảng).

---

## 8. Truy Vấn Kiểm Chứng Nhanh Sau Import

```sql
-- 1. Kiểm tra đúng 12 / 21 / 49 = 82 bảng
SELECT table_schema, COUNT(*) AS table_count
FROM information_schema.tables
WHERE table_schema IN ('sgu_auth', 'sgu_catalog', 'sgu_order')
  AND table_type = 'BASE TABLE'
GROUP BY table_schema
ORDER BY table_schema;

-- 2. Kiểm tra dữ liệu tài khoản & HDV
SELECT id, username, email, status FROM sgu_auth.users ORDER BY id;
SELECT guide_code, full_name, license_type, availability_status FROM sgu_auth.tour_guide_profile;

-- 3. Kiểm tra hóa đơn demo của user1 (#7, #9, #11)
SELECT i.id, i.booking_id, i.account_id, i.status, i.total_booking_tour_expense
FROM sgu_order.invoice i
WHERE i.booking_id IN (7, 9, 11)
ORDER BY i.booking_id;

-- 4. Kiểm tra quyền cô lập (chạy bằng user sgu_order_user — PHẢI báo lỗi Access Denied)
-- mysql -u sgu_order_user -p -e "SELECT COUNT(*) FROM sgu_auth.users;"
```
