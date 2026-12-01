# SGU Tour Du Lịch — Database (`data_seed/`)

Hệ thống sử dụng **MySQL 8.4** (`utf8mb4_unicode_ci`) với kiến trúc **3 schema cô lập (82 bảng)** phục vụ 5 microservice (`api_gateway` và `ai_service` là stateless):

- **`sgu_auth`** (12 bảng) — `auth_service` (`sgu_auth_user`)
- **`sgu_catalog`** (21 bảng) — `catalog_service` (`sgu_catalog_user`)
- **`sgu_order`** (49 bảng) — `order_service` (`sgu_order_user`)

## Khởi tạo nhanh 1 bước

```bash
# Linux / macOS (Docker mặc định, hoặc thêm --mode local)
./data_seed/import-db.sh
```

```powershell
# Windows PowerShell
.\data_seed\import-db.ps1
```

Hoặc import trực tiếp 1 file SQL gộp duy nhất:

```bash
mysql --default-character-set=utf8mb4 -u root -p < data_seed/sgu_tour_all.sql
```

## Tài liệu đầy đủ

Xem hướng dẫn chi tiết (kiến trúc 5 service → 3 schema, kiểm kê 82 bảng, sơ đồ ERD, tài khoản demo, hướng dẫn import tự động & thủ công bằng MySQL Workbench/CLI) tại:

👉 **[DATABASE.md](DATABASE.md)**
