# 01. TÀI LIỆU CHUYÊN SÂU PHÂN HỆ: `api_gateway` & `ai-service`

> **Phạm vi tài liệu:** Tài liệu kỹ thuật chuyên sâu cho 2 dịch vụ stateless của hệ thống SGU Tour: **`api_gateway`** (lớp biên định tuyến, bảo mật, rate-limit, circuit breaker) và **`ai-service`** (trợ lý AI tư vấn tour theo dữ liệu thật & hỗ trợ tra cứu đơn hàng). Bao gồm kiến trúc nội bộ, giải phẫu logic code từng class, kịch bản tự thực hành E2E và bộ câu hỏi mở rộng chuyên sâu.

---

## PHẦN A: `api_gateway` (`:8888` · Actuator nội bộ `:8889`)

### 1. Vai trò & Kiến trúc xử lý Reactive (Spring Cloud Gateway / WebFlux)
`api_gateway` là cửa ngõ duy nhất tiếp nhận toàn bộ HTTP request `/api/v1/**` từ Frontend (thông qua Nginx proxy `/api/` → `api_gateway:8888`). Khác với 4 microservice còn lại dùng Spring MVC (Tomcat blocking thread-per-request), `api_gateway` chạy trên **Spring WebFlux (Netty event-loop non-blocking)** để xử lý lượng kết nối đồng thời lớn với mức RAM thấp (`GATEWAY_JAVA_XMX=256m`).

### 2. Bản đồ Định tuyến (`api_gateway/src/main/resources/application.yml`)
Gateway áp dụng `StripPrefix=2` (loại bỏ `/api/v1`) trước khi chuyển tiếp xuống microservice đích. Thứ tự route được kiểm soát chặt để không bị route rộng nuốt route hẹp:

| Nhóm đường dẫn công khai qua Gateway | Service đích | Lưu ý định tuyến & Bảo mật |
|---|---|---|
| `/api/v1/auth/**` | `auth-service:8080` | Whitelist có chọn lọc: `/login`, `/register`, `/google`, `/refresh`, `/logout`, `GET /reviews/tour/{id}`. **Chặn hoàn toàn** `/auth/users/introspect` từ bên ngoài. |
| `/api/v1/tour/**`, `/pricing/**`, `/file/**`, `/search/**` | `catalog-service:8082` | Docker DNS tự cân bằng tải giữa **2 replicas HA** (`catalog-service-1`, `catalog-service-2`). Mở đọc công khai; yêu cầu JWT + quyền RBAC cho thao tác ghi. |
| `/api/v1/booking/**`, `/payment/**`, `/invoice/**`, `/operations/**` | `order-service:8081` | Bảo vệ bằng JWT; riêng callback `/payment/vnpay/bookings/return`, `/payment/vnpay/ipn`, `/payment/momo/ipn` mở công khai nhưng được xác thực bằng chữ ký HMAC ở `order-service`. |
| `/api/v1/admin/audit-logs`, `/api/v1/admin/audit-logs/actors`, `/api/v1/admin/audit-logs/{id}` | `order-service:8081` | Khai báo tường minh `/actors` (không phụ thuộc wildcard `{id}`); yêu cầu `SGU_SUPER_ADMIN`. |
| `/api/v1/ai/**` | `ai-service:8091` | Đi qua `AiAdmissionFilter`. `/conversations`, `/chat`, `/policies` công khai; `/booking-help` yêu cầu JWT chính chủ. |

### 3. Giải phẫu chuỗi Filter & Logic Code cốt lõi

Mọi request đi vào Gateway đều đi qua chuỗi xử lý theo đúng thứ tự:

```mermaid
flowchart LR
    REQ["Client Request"] --> CORS["WebClientConfiguration\nCORS allowCredentials"]
    CORS --> RL["LoginRateLimitFilter /\nAiAdmissionFilter"]
    RL -->|"Vượt ngưỡng"| E429["HTTP 429\ncode: 1429 + Retry-After"]
    RL -->|"Hợp lệ"| AUTH["AuthenticationFilter\nWhitelist / JWT / IntrospectionCache"]
    AUTH -->|"Thiếu / Sai JWT"| E401["HTTP 401\ncode: 1401"]
    AUTH -->|"Auth lỗi hạ tầng\nCircuit Breaker OPEN"| E503["HTTP 503\ncode: 1503 + Retry-After"]
    AUTH -->|"Hợp lệ"| ROUTE["StripPrefix=2\nĐịnh tuyến Service đích"]
```

1. **`AuthenticationFilter.java` (`com.example.api_gateway.config`):**
   - **Whitelist tường minh:** So khớp đúng cả `HttpMethod` lẫn `Path` (ví dụ `GET /api/v1/tour/tours/**` là công khai, nhưng `POST /api/v1/tour/tours` bắt buộc có JWT).
   - **Kiểm tra header nghiêm ngặt:** Chỉ chấp nhận đúng 1 header `Authorization: Bearer <token>`; thiếu hoặc gửi lặp 2 header trả ngay `HTTP 401` (`code: 1401`).
   - **`IntrospectionCache` (TTL 10 giây — `AUTH_INTROSPECT_CACHE_SECONDS`):** Cache kết quả kiểm tra token hợp lệ trong bộ nhớ để giảm độ trễ và giảm tải gọi sang `auth-service`.
   - **Circuit Breaker tách biệt `401` và `503`:** Khi `auth-service` bị timeout/lỗi kết nối liên tiếp **5 lần trong 10 giây** (`AUTH_BREAKER_FAILURES`, `AUTH_BREAKER_OPEN_MS`), mạch mở trong 10 giây và trả **`HTTP 503` (`code: 1503`) + `Retry-After`**. Lỗi `4xx` (token hết hạn/sai) được coi là từ chối nghiệp vụ hợp lệ, không tính vào ngưỡng lỗi hạ tầng. Nhờ đó Frontend không bị đá đăng xuất oan khi `auth-service` đang restart.
2. **`LoginRateLimitFilter.java`:**
   - Bộ đếm lưu trong bộ nhớ theo từng cặp `(Client IP, Endpoint)` có giới hạn số bucket chống tràn RAM: Đăng nhập (`20/phút`), Đăng ký (`5/phút`), Google (`10/phút`), Refresh (`30/phút`), Đổi mật khẩu (`10/phút`).
   - Vượt ngưỡng trả `HTTP 429` (`code: 1429`) kèm `Retry-After` và thông điệp tiếng Việt.
3. **`AiAdmissionFilter.java`:**
   - Bảo vệ hạn mức Groq API với giới hạn kép: Tạo phiên (`20 lượt/30 phút/IP`), Chat (`6 lượt/phút` và `40 lượt/ngày/IP`), Reset (`10/phút`), Booking-help (`10/phút`).
4. **`WebClientConfiguration.java` & Cấu hình Bảo mật / Tracing (`application.yml`):**
   - **CORS cho `HttpOnly` Cookie:** Bật `allowCredentials: true` và chỉ cho phép danh sách origin tường minh trong `CORS_ALLOWED_ORIGINS` (không dùng `*`).
   - **Actuator nội bộ (`management.server.port: 8889`):** Toàn bộ `/actuator/prometheus` và `/actuator/health` lắng nghe ở cổng `8889` nội bộ mạng Docker (không publish ra host), đóng hoàn toàn trên cổng công khai `8888`.
   - **Log-to-Trace WebFlux (`spring.reactor.context-propagation: auto`):** Đảm bảo MDC `[traceId,spanId]` không bị rơi rớt khi Reactor chuyển thread Netty.

---

## PHẦN B: `ai-service` (`:8091` · Stateless)

### 1. Tư duy thiết kế: Controlled & Grounded AI
Khi tích hợp LLM (Groq qua Spring AI) vào hệ thống đặt tour, rủi ro lớn nhất là **ảo giác (hallucination — bịa tour/sai giá)** và **lộ dữ liệu qua Prompt Injection**. `ai-service` xử lý triệt để bằng kiến trúc **Zero Direct DB Access & Zero Dangerous Tools**:
- `ai-service` không có kết nối MySQL, không thể chạy SQL/code, không có quyền đặt tour, thu tiền hay gửi email.
- Mọi dữ liệu tour, giá, sức chứa và trạng thái booking đều lấy qua API có kiểm soát từ `catalog-service` và `order-service`.

### 2. Giải phẫu các Class & Luồng xử lý (`com.example.ai_service.*`)

| Thành phần | Endpoint / Vai trò | Logic xử lý chi tiết |
|---|---|---|
| `web/ChatController.java` | `POST /ai/conversations` (`201`)<br>`POST /ai/chat` (`200`) | Tạo phiên hội thoại lưu RAM có TTL **30 phút** (tối đa 100 phiên). Nhận câu hỏi kèm `requestId` để đảm bảo **idempotent** theo cặp `(conversationId, requestId)` (gửi lặp cùng `requestId` trả kết quả cũ, không gọi LLM 2 lần). |
| `security/AiInputPolicy.java` | Lớp kiểm duyệt đầu vào | Kiểm tra giới hạn độ dài input, phát hiện và từ chối các mẫu prompt injection (đòi in secret/env, yêu cầu đổi vai trò hệ thống, chèn câu lệnh SQL/shell), từ chối các trường JSON lạ không khai báo bằng `HTTP 400`. |
| **Luồng Grounded Search** | Gọi Groq + `catalog-service` | Bước 1: LLM trích xuất tiêu chí có cấu trúc (địa điểm/vùng miền, ngân sách tối đa, thời lượng, ngày đi) và hợp nhất với ngữ cảnh các lượt trước.<br>Bước 2: Nếu câu hỏi quá mơ hồ, trả chế độ **`CLARIFICATION`** để hỏi lại người dùng thay vì đoán.<br>Bước 3: Khi đủ tiêu chí, backend gọi API thật của `catalog-service` lấy danh sách tour, giá thực tế và chỗ trống → tổng hợp phản hồi kèm mảng **thẻ tour thật** (có `tourId` bấm sang `/tours/detail/:id`). |
| `account/BookingHelpController.java` | `POST /ai/booking-help` | Yêu cầu JWT hợp lệ; chuyển tiếp nguyên header `Authorization: Bearer <JWT>` gọi sang `order-service` để chỉ đọc các đơn có `account_id == jwt.sub` (trạng thái đơn, hạn thanh toán, hướng dẫn bước tiếp theo). |
| `web/PolicyController.java` & `advisor/PolicyCatalog.java` | `GET /ai/policies` | Lưu trữ và cung cấp 18 mục chính sách chính thức của SGU Tour (phiên bản `v4`) làm nguồn tri thức chuẩn cho trang `/policies` và câu trả lời của AI. |

---

## PHẦN C: HƯỚNG DẪN TỰ THỰC HÀNH E2E PHÂN HỆ GATEWAY & AI

Để nắm vững luồng thực tế, thực hiện tuần tự 5 bài kiểm chứng sau trên stack đang chạy (`http://localhost` và `http://localhost:8888`):

1. **Kiểm chứng đóng Actuator công khai & mở nội bộ:**
   - Gọi `curl -i http://127.0.0.1:8888/actuator/prometheus` → xác nhận trả **`HTTP 404`** (không lộ metrics ra ngoài).
   - Mở Prometheus `http://127.0.0.1:9090/targets` → xác nhận target `api-gateway:8889` đang **`UP`**.
2. **Kiểm chứng chặn endpoint nội bộ & Rate Limit:**
   - Gọi `curl -i -X POST http://127.0.0.1:8888/api/v1/auth/users/introspect` → xác nhận bị chặn (không công khai ra ngoài).
   - Gửi sai mật khẩu liên tiếp > 20 lần vào `/api/v1/auth/users/login` → xác nhận `LoginRateLimitFilter` trả **`HTTP 429`** kèm header `Retry-After`.
3. **Kiểm chứng AI Grounding (Tour thật) & `CLARIFICATION`:**
   - Mở `http://localhost/`, mở widget AI góc dưới phải → hỏi *"Gợi ý tour miền Trung dưới 5 triệu"* → xác nhận AI trả thẻ tour thật, bấm vào mở đúng `/tours/detail/:id`.
   - Hỏi tiếp câu mơ hồ *"mình muốn đi chơi"* → xác nhận AI trả câu hỏi làm rõ (`CLARIFICATION`) thay vì bịa đặt.
4. **Kiểm chứng `AiInputPolicy` (Chống field lạ & Prompt Injection):**
   - Gọi `POST /api/v1/ai/chat` kèm một trường JSON không tồn tại (ví dụ `{"unknownField": 1}`) → xác nhận bị từ chối `HTTP 400`.
5. **Kiểm chứng `/ai/booking-help` theo quyền sở hữu:**
   - Đăng nhập `user1@gmail.com` / `user12345` → hỏi AI về đơn đặt chỗ của tôi → xác nhận chỉ trả thông tin các đơn thuộc `user1` (`#7`, `#9`, `#11`).

![Giao diện Trang chủ và Trợ lý AI tư vấn tour](images/01-home-ai-chatbot.png)

---

## PHẦN D: CÂU HỎI MỞ RỘNG CHUYÊN SÂU & ĐÁP ÁN

1. **Tại sao `api_gateway` dùng Spring WebFlux (Netty) thay vì Spring MVC (Tomcat) như các service khác?**
   → Gateway chủ yếu làm tác vụ I/O chờ mạng (forward request, chờ response từ downstream). Mô hình event-loop non-blocking của Netty xử lý hàng nghìn kết nối đồng thời chỉ với số lượng nhỏ thread, tiết kiệm RAM và tránh cạn thread pool khi một service phía sau phản hồi chậm.
2. **Nếu `api_gateway` đã kiểm tra JWT qua `AuthenticationFilter`, tại sao các service phía sau vẫn cấu hình OAuth2 Resource Server kiểm tra lại?**
   → Theo nguyên tắc *Defense-in-Depth* (Zero Trust nội bộ): không giả định mạng nội bộ tuyệt đối an toàn, đồng thời từng service cần tự đọc claim `sub` và `scope` từ JWT đã xác thực chữ ký để kiểm tra `@PreAuthorize` và quyền sở hữu dữ liệu.
3. **Phân biệt hành vi của Gateway khi nhận `401` từ `auth-service` và khi `auth-service` bị timeout/sập?**
   → Khi `auth-service` trả `401`, Gateway chuyển tiếp `401` về client (token sai/hết hạn) và **không** tính là lỗi hạ tầng. Khi `auth-service` timeout/mất kết nối, Circuit Breaker đếm lỗi và mở mạch trả **`503 Service Unavailable + Retry-After`**, giúp Frontend giữ nguyên phiên người dùng thay vì tự đăng xuất.
4. **Bộ đếm Rate Limit hiện lưu trong bộ nhớ của Gateway có giới hạn gì khi mở rộng lên nhiều instance Gateway?**
   → Lưu in-memory (`ConcurrentHashMap`) phù hợp khi chạy 1 instance Gateway (độ trễ gần bằng 0, không phụ thuộc thêm mạng). Nếu triển khai nhiều instance Gateway sau Load Balancer ở production, cần chuyển bộ đếm sang **Redis (Token Bucket / Lua script)** để đồng bộ hạn mức giữa các node.
5. **Tại sao phải bật `spring.reactor.context-propagation: auto` riêng cho `api_gateway`?**
   → Trong Spring MVC, MDC log gắn với `ThreadLocal` của 1 thread cố định. Trong WebFlux Reactive, một request có thể nhảy qua nhiều thread Netty khác nhau; bật `context-propagation: auto` giúp Micrometer tự sao chép ngữ cảnh `traceId`/`spanId` xuyên suốt các operator `Mono`/`Flux`.
6. **Tại sao `ai-service` không cho LLM dùng Function Calling truy vấn thẳng SQL vào MySQL?**
   → Cho LLM sinh SQL trực tiếp tiềm ẩn rủi ro cực lớn về SQL Injection, rò rỉ dữ liệu người dùng khác (PII) và query nặng làm treo DB. Thay vào đó, LLM chỉ trích xuất JSON tiêu chí có kiểu, còn truy vấn dữ liệu hoàn toàn do code Java đã kiểm duyệt gọi qua API chuẩn của `catalog-service` và `order-service`.
7. **Nếu người dùng gửi lặp 2 request `/ai/chat` cùng lúc do mạng chậm (double click), `ai-service` xử lý ra sao?**
   → Mỗi lượt chat gửi kèm `requestId` duy nhất trong `conversationId`; hệ thống kiểm tra idempotency theo `(conversationId, requestId)` để trả kết quả đã xử lý và không trộn lẫn trạng thái 2 lượt chạy song song.
8. **Vì sao `CORS_ALLOWED_ORIGINS` không được cấu hình dấu `*` trong hệ thống này?**
   → Vì Frontend gửi `withCredentials: true` để trình duyệt đính kèm `HttpOnly` cookie `sgu_refresh_token`. Chuẩn bảo mật trình duyệt từ chối `Access-Control-Allow-Origin: *` khi `Access-Control-Allow-Credentials: true`, đồng thời khai báo origin tường minh giúp ngăn trang web độc hại gọi API kèm cookie.
9. **Làm sao kiểm soát chi phí API Groq khi mở tính năng AI Chatbot cho cả khách chưa đăng nhập?**
   → Kết hợp 3 lớp: (1) `AiAdmissionFilter` giới hạn 6 lượt/phút và 40 lượt/ngày/IP ngay tại Gateway; (2) `AiInputPolicy` giới hạn kích thước input & prompt; (3) `AI_MAX_COMPLETION_TOKENS` giới hạn số token đầu ra của mô hình.
10. **Khi `ai-service` gặp sự cố hoặc hết quota Groq API, các luồng đặt tour và vận hành có bị ảnh hưởng không?**
    → Hoàn toàn không. `ai-service` là dịch vụ độc lập, stateless và không nằm trên đường găng của luồng đặt chỗ, thanh toán hay vận hành HDV; lỗi AI được cô lập cục bộ ngay tại widget chat.
