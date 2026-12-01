# Module Hướng dẫn viên (HDV) & Điều hành chuyến đi

Tài liệu kỹ thuật mô tả máy trạng thái vận hành, cơ chế phân công hướng dẫn viên (HDV), ma trận phân quyền RBAC và danh sách API của phân hệ **Vận hành & HDV** trong hệ thống SGU Tour.

---

## 1. Vòng đời vận hành chuyến đi

```mermaid
flowchart LR
    DRAFT["DRAFT"] -->|"Mở bán (đủ điểm đón)"| OPEN["OPEN"]
    OPEN -->|"Trước giờ đi > 90p"| SCHEDULED["SCHEDULED"]
    SCHEDULED -->|"Trong [T-90p, T)"| BOARDING["BOARDING"]
    BOARDING -->|"confirm-departure"| IN_PROGRESS["IN_PROGRESS"]
    BOARDING -->|"Quá giờ chưa xác nhận"| OVERDUE["OVERDUE_UNCONFIRMED"]
    OVERDUE -->|"confirm-departure + lý do"| IN_PROGRESS
    IN_PROGRESS -->|"Quá giờ về"| CLOSEOUT["AWAITING_CLOSEOUT"]
    CLOSEOUT -->|"Điều hành chốt chuyến"| COMPLETED["COMPLETED"]
```

## 2. Luồng phân công hướng dẫn viên

```mermaid
flowchart LR
    START(("Điều hành gán HDV")) --> ASSIGNED["ASSIGNED"]
    ASSIGNED -->|"HDV xác nhận"| ACKNOWLEDGED["ACKNOWLEDGED"]
    ASSIGNED -->|"HDV từ chối (kèm lý do)"| DECLINED["DECLINED"]
    DECLINED -->|"Điều hành gán HDV khác"| ASSIGNED
```

- **Chống xung đột & nghỉ phép:** Hệ thống tự động chặn phân công (`HTTP 409`) khi HDV đang ở trạng thái `ON_LEAVE` hoặc có khoảng lịch bận (`guide_unavailability`) trùng lịch khởi hành.
- **Chống IDOR:** Toàn bộ API thực địa của HDV kiểm tra quyền sở hữu chuyến qua `departure_guide_assignment`; truy cập trái phép chuyến của HDV khác trả `HTTP 404`.

---

## 3. Ma trận phân quyền RBAC

| Vai trò | `GUIDES_READ` | `GUIDES_MANAGE` | `DEPARTURES_OPERATE` | `TRIP_REPORTS_REVIEW` | `TOUR_GUIDE_OPERATE` | Quản trị / Tài chính |
|---|:---:|:---:|:---:|:---:|:---:|:---:|
| **Admin** (`SGU_SUPER_ADMIN`) | ✓ | ✓ | ✓ | ✓ | ✓ | Toàn quyền |
| **Điều hành viên** | ✓ | ✓ | ✓ | ✓ | — | — |
| **Hướng dẫn viên** | — | — | — | — | ✓ *(chỉ chuyến được gán)* | — |
| **Khách hàng** | — | — | — | — | — | — |

---

## 4. Danh sách API chính

### Hồ sơ & Lịch bận HDV (`auth-service`)
| Endpoint | Method | Quyền yêu cầu | Mô tả |
|---|---|---|---|
| `/api/v1/auth/users/tour-guides` | `GET` / `POST` | `GUIDES_READ` / `GUIDES_MANAGE` | Danh sách & tạo hồ sơ HDV |
| `/api/v1/auth/users/tour-guides/{userId}` | `GET` / `PUT` | `GUIDES_READ` / `GUIDES_MANAGE` | Chi tiết & cập nhật hồ sơ HDV |
| `/api/v1/auth/users/tour-guides/{userId}/status` | `PATCH` | `GUIDES_MANAGE` | Đổi trạng thái (`ACTIVE`, `ON_LEAVE`, `INACTIVE`) |
| `/api/v1/auth/users/tour-guides/me` | `GET` / `PUT` | `TOUR_GUIDE_OPERATE` | HDV tự xem & cập nhật thông tin cá nhân |
| `/api/v1/auth/users/tour-guides/me/unavailability` | `GET` / `POST` / `DELETE` | `TOUR_GUIDE_OPERATE` | Quản lý lịch bận cá nhân |

### Vận hành chuyến, Điểm danh & Báo cáo (`order-service`)
| Endpoint | Method | Quyền yêu cầu | Mô tả |
|---|---|---|---|
| `/api/v1/operations/departures/assigned/summary` | `GET` | `TOUR_GUIDE_OPERATE` | Tổng quan chuyến được giao của HDV |
| `/api/v1/operations/departures/{id}/manifest/guide/acknowledge` | `POST` | HDV được gán | Xác nhận nhận lịch dẫn đoàn |
| `/api/v1/operations/departures/{id}/manifest/guide/decline` | `POST` | HDV được gán | Từ chối nhận lịch (bắt buộc lý do) |
| `/api/v1/operations/departures/{id}/manifest/passengers/batch` | `PUT` | HDV / `DEPARTURES_OPERATE` | Điểm danh hành khách (state machine 1 chiều) |
| `/api/v1/operations/departures/{id}/manifest/qr-resolve` | `POST` | HDV / `DEPARTURES_OPERATE` | Xác thực vé điện tử QR (HMAC-SHA256) |
| `/api/v1/operations/departures/{id}/manifest/incidents` | `GET` / `POST` | HDV / `DEPARTURES_OPERATE` | Ghi nhận & theo dõi sự cố (`VEHICLE`, `MEDICAL`, `WEATHER`, `CUSTOMER`, `SAFETY`, `OTHER`) |
| `/api/v1/operations/departures/{id}/manifest/export?format=csv` | `GET` | HDV / `DEPARTURES_OPERATE` | Xuất danh sách đoàn định dạng CSV |
| `/api/v1/operations/guides/schedule` & `/stats` | `GET` | `DEPARTURES_OPERATE` / `GUIDES_READ` | Lịch trực & thống kê hiệu suất HDV |
| `/api/v1/booking/bookings/{id}/ticket-token` | `GET` | Chủ booking (`CONFIRMED`) | Sinh token QR vé điện tử cho khách hàng |
