# Backend

Backend (module `backend`) là máy chủ trung tâm: lưu hồ sơ hành khách, sổ thẻ, lịch sử giao dịch và chuyến đi; ký các lệnh cần bên phát hành cho phép; đối soát mọi giao dịch có chữ ký thẻ; cung cấp báo cáo. Ứng dụng Desktop (Admin, máy bán vé, máy quẹt) gọi Backend qua REST/JSON. Hợp đồng chi tiết nằm ở [API.md](API.md).

**Công nghệ.** Spring Boot 3, Java 21, Spring Security, JPA/Hibernate. CSDL là **PostgreSQL 16** ([application.properties](../backend/src/main/resources/application.properties), đọc `BUSCARD_DB_URL`, `BUSCARD_DB_USER`, `BUSCARD_DB_PASSWORD`); chạy cục bộ bằng docker compose qua `scripts/db.sh`. Hibernate tự tạo và cập nhật bảng (`ddl-auto=update`). Test tự động của module dùng H2 trong RAM (mỗi Spring context một CSDL mới).

## 1. Cấu trúc mã nguồn

| Gói | Vai trò |
|---|---|
| `api/` | Controller REST (`CardController`, `TransactionController`, `IssuerController`, `ReportController`…), xử lý lỗi chung (`RestExceptionHandler` trả `{"error":"..."}`), giới hạn kích thước body |
| `service/` | Toàn bộ nghiệp vụ: thẻ, hành khách, đối soát giao dịch, chuyến đi, giá vé, báo cáo, danh sách đen, nhật ký |
| `domain/` | Entity JPA: `CardEntity`, `PassengerEntity`, `TransactionEntity`, `TripEntity`, `BusRouteEntity`, `BlacklistEntity`, `AuditLogEntity`… |
| `repo/` | Repository Spring Data; `RouteSeeder` tạo tuyến mẫu khi CSDL trống |
| `security/` | Đăng nhập, bearer token, phân quyền, mã hóa khóa bí mật |

Controller chỉ nhận và trả dữ liệu, nghiệp vụ đặt trong `service/`, nên test được bằng test Spring Boot thông thường.

## 2. Đăng nhập và phân quyền

- **Bốn vai trò** ([Role.java](../backend/src/main/java/com/buscard/backend/domain/Role.java)): `ADMIN` toàn quyền, `KIOSK` (máy bán vé), `TERMINAL` (máy quẹt) và `PASSENGER` (hành khách, chỉ vào được `/api/portal/**`). Khi CSDL trống, `UserSeeder` tạo ba tài khoản `admin`, `kiosk`, `terminal`, mật khẩu lấy từ biến môi trường hoặc mặc định cho demo.
- **Quản lý tài khoản** ([UserService.java](../backend/src/main/java/com/buscard/backend/service/UserService.java), `/api/users`, chỉ ADMIN): tạo nhân viên (phải đổi mật khẩu ở lần đăng nhập đầu), đổi vai trò, khóa/mở, đặt lại mật khẩu, gán tuyến cho máy quẹt. Khóa, đổi vai trò hoặc đổi tuyến thì thu hồi mọi phiên của tài khoản. Admin không tự hạ quyền hay tự khóa mình, và luôn còn ít nhất một Admin hoạt động. Mọi tài khoản tự đổi mật khẩu bằng `POST /api/auth/change-password`; khi còn cờ `mustChangePassword`, tài khoản đăng nhập được nhưng không có vai trò, nên mọi API khác trả 403.
- **Tài khoản hành khách** (đặc tả 11): chỉ mở hoặc đặt lại mật khẩu tại quầy khi có phiên chủ thẻ của chính thẻ đó (thẻ ký sau khi nhập đúng PIN), kể cả với Admin. Cổng hành khách ([PortalService.java](../backend/src/main/java/com/buscard/backend/service/PortalService.java)) chỉ đọc các thẻ của hành khách đó (thẻ người khác trả 404) và cho tự báo mất sau khi nhập lại mật khẩu; không API nào ở đây đổi số dư hay vé tháng.
- **Mật khẩu** được băm **BCrypt**. `POST /api/auth/login` trả một **bearer token** ngẫu nhiên, hết hạn sau 12 giờ. Mọi API (trừ `/api/health` và đăng nhập) yêu cầu header `Authorization: Bearer <token>`: thiếu hoặc sai token trả 401, sai vai trò trả 403 ([SecurityConfig.java](../backend/src/main/java/com/buscard/backend/security/SecurityConfig.java)).
- **Chống dò mật khẩu** ([LoginThrottle.java](../backend/src/main/java/com/buscard/backend/security/LoginThrottle.java)): sai 5 lần liên tiếp thì tên đăng nhập bị khóa 5 phút (HTTP 429). Nhập sai mật khẩu cũ khi đổi mật khẩu hoặc khi xác nhận báo mất cũng được đếm chung.
- **Phiên chủ thẻ (PIN được bảo đảm cả ở Backend).** Máy bán vé chỉ được xem/sửa hồ sơ hoặc lịch sử của một hành khách khi chứng minh được chủ thẻ vừa nhập đúng PIN:
  1. Máy lấy chuỗi thử thách ngẫu nhiên 16 byte từ `GET /api/cards/{id}/challenge`. Chuỗi chỉ dùng được một lần và hết hạn sau 2 phút.
  2. Sau khi PIN đúng, thẻ ký chuỗi đó bằng lệnh `INTERNAL_AUTH P1=01`. Thẻ chỉ ký lệnh này khi PIN đã được xác thực.
  3. Backend kiểm tra chữ ký bằng khóa công khai của thẻ và mở **phiên 10 phút** cho đúng thẻ đó (header `X-Card-Session`). [HolderSessionInterceptor](../backend/src/main/java/com/buscard/backend/api/HolderSessionInterceptor.java) chặn mọi yêu cầu của KIOSK không có phiên hợp lệ.

## 3. Bên phát hành (issuer) và khóa RSA

- [IssuerService](../backend/src/main/java/com/buscard/backend/service/IssuerService.java) giữ **cặp khóa RSA-1024 của bên phát hành**. Khóa công khai được nạp vào thẻ lúc phát hành. Khóa riêng được niêm phong bằng **AES-256-GCM** với khóa chủ lấy từ `BUSCARD_MASTER_KEY` hoặc file `data/master.key` ([KeyVault.java](../backend/src/main/java/com/buscard/backend/security/KeyVault.java)).
- Các lệnh làm thay đổi tiền hoặc trạng thái trên thẻ (nạp tiền `TOP_UP`, mua vé tháng `BUY_PASS`, đổi trạng thái, mở khóa PIN, đổi tham số…) phải mang **chữ ký issuer** trên `chuỗi thử thách của thẻ ‖ dữ liệu`. Máy gọi `POST /api/issuer/sign`, và Backend chỉ ký khi hợp lệ:
  - KIOSK chỉ được ký nạp tiền (1.000–5.000.000 đ) và mua vé tháng. TERMINAL chỉ được ký lệnh khóa thẻ đang nằm trong danh sách đen.
  - Thẻ phải đang hoạt động và không nằm trong danh sách đen.
  - Giá vé tháng phải đúng giá Backend tính theo đối tượng của thẻ, và hạn mới phải đúng quy tắc cộng dồn.
- Mỗi lần ký nạp tiền hoặc mua vé, Backend lưu một **phiếu** ([TopUpVoucherService](../backend/src/main/java/com/buscard/backend/service/TopUpVoucherService.java)). Về sau, bản ghi nạp tiền nào không khớp với một phiếu chưa dùng bị coi là nạp tiền trái phép.

## 4. Đối soát giao dịch có chữ ký thẻ

Đây là phần cốt lõi ([TransactionService.java](../backend/src/main/java/com/buscard/backend/service/TransactionService.java)). Mỗi lần nạp tiền, mua vé hoặc quẹt lên/xuống, thẻ tạo một **bản ghi giao dịch** (mã thẻ, bộ đếm `txCounter`, loại, số tiền, số dư sau, tuyến, trạm, thời gian) và **ký bằng khóa riêng RSA của thẻ**. Máy gửi bản ghi lên `POST /api/transactions`, có thể gửi muộn nếu đang ngoại tuyến. Backend xử lý như sau:

1. **Kiểm tra chữ ký** bằng khóa công khai của thẻ đã lưu lúc phát hành. Chữ ký sai trả 403 và được ghi nhật ký.
2. **Khóa dòng thẻ** (`SELECT ... FOR UPDATE`), để các bản ghi của cùng một thẻ được xử lý lần lượt.
3. **Chống gửi trùng/sao chép.** Gửi lại y hệt một bản ghi thì Backend trả bản cũ. Cùng một bộ đếm mà nội dung khác thì thẻ bị coi là bị sao chép: Backend trả 409 và tự đưa thẻ vào **danh sách đen** (`FRAUD`).
4. **Gắn cờ bất thường** ([Anomaly](../backend/src/main/java/com/buscard/backend/service/Anomaly.java)):
   - `BALANCE_MISMATCH`: số dư không khớp với bản ghi liền kề.
   - `COUNTER_GAP`: còn thiếu bộ đếm phía trước; cờ tự gỡ khi bản ghi thiếu đến nơi.
   - `UNAUTHORIZED_TOP_UP` / `UNAUTHORIZED_PASS`: nạp tiền hoặc mua vé không có phiếu.
   - `FARE_MISMATCH`: số tiền khác giá tính theo tuyến, trạm và đối tượng.
   - `PASS_NOT_FOUND`: dùng vé tháng mà Backend không thấy vé nào phủ tuyến và ngày đó.
   - `FUTURE_TIME`, `TIME_REGRESSION`: đồng hồ máy bất thường.
   - `BLACKLISTED_CARD`: thẻ đang nằm trong danh sách đen.

   Các lỗi nặng (lệch số dư, nạp tiền hoặc mua vé không phiếu, dùng vé tháng không tồn tại) tự đưa thẻ vào danh sách đen.
5. **Cập nhật thẻ.** **Số dư và bộ đếm ở Backend chỉ đổi theo bản ghi có chữ ký thẻ** và chỉ khi bộ đếm lớn hơn bộ đếm cuối. API `/sync` từ máy không bao giờ được sửa số dư.
6. **Dựng lại vé tháng và chuyến đi.** Vé tháng được tính lại từ mọi bản ghi `BUY_PASS`, còn chuyến đi ([TripService](../backend/src/main/java/com/buscard/backend/service/TripService.java)) được ghép từ các lần quẹt lên/xuống. Cả hai luôn được phát lại theo thứ tự bộ đếm, nên bản ghi đến muộn hoặc sai thứ tự vẫn cho cùng kết quả.

Giá vé được xét theo **cấu hình tuyến có hiệu lực tại thời điểm đi** ([RouteHistoryService](../backend/src/main/java/com/buscard/backend/service/RouteHistoryService.java)), không theo bảng giá hôm nay. Đối tượng ưu tiên cũng được xét theo **ngày đi** ([CategoryHistoryService](../backend/src/main/java/com/buscard/backend/service/CategoryHistoryService.java)).

## 5. Các nhóm chức năng khác

- **Quản lý thẻ** ([CardService](../backend/src/main/java/com/buscard/backend/service/CardService.java)): đăng ký thẻ cùng khóa công khai của thẻ (trùng mã thẻ hoặc trùng khóa công khai bị từ chối), khóa, mở khóa, báo mất, hủy báo mất, thu hồi, gia hạn. **Cấp lại thẻ**: thẻ cũ chuyển thành `REPLACED` và vào danh sách đen; số dư đã đối soát và vé tháng còn hạn được chuyển sang thẻ mới bằng lệnh nạp tiền/mua vé đặc biệt (`TRANSFER`). Trạng thái hiển thị gồm `NOT_ACTIVATED`, `ACTIVE`, `EXPIRED`, `LOCKED`, `LOST`, `REVOKED`, `REPLACED`.
- **Danh sách đen** ([BlacklistService](../backend/src/main/java/com/buscard/backend/service/BlacklistService.java)): mỗi thẻ có một mục với nguồn `MANUAL`, `LOST`, `REVOKED`, `REPLACED` hoặc `FRAUD`; lý do nặng hơn thay lý do nhẹ. Máy quẹt tải danh sách này để từ chối thẻ cả khi ngoại tuyến. Máy quẹt còn có thể **báo gian lận** (`/fraud-report`) khi chứng minh được bộ đếm của thẻ thấp hơn mức đã đối soát, tức thẻ bị quay lui hoặc sao chép.
- **Tuyến và giá** ([FareService](../backend/src/main/java/com/buscard/backend/service/FareService.java)): tuyến đồng giá hoặc theo chặng (giá cơ bản + giá mỗi trạm, có trần), giá vé tháng một tuyến hoặc liên tuyến, giảm giá theo đối tượng ưu tiên, tiền phạt khi quên quẹt xuống. Mỗi lần sửa tuyến được lưu thành một phiên bản mới.
- **Báo cáo** ([ReportService](../backend/src/main/java/com/buscard/backend/service/ReportService.java)): lượt khách và doanh thu (vé lượt, tiền phạt, vé tháng) theo tuyến, theo ngày, cùng bảng tổng hợp. Tiền nạp không tính là doanh thu.
- **Nhật ký hệ thống** ([AuditService](../backend/src/main/java/com/buscard/backend/service/AuditService.java)): ghi ai làm gì, lúc nào, thành công hay bị từ chối. Thao tác thành công được ghi trong cùng giao dịch với thay đổi nó mô tả; lần từ chối được ghi riêng để không mất khi rollback. Nhật ký không bao giờ chứa PIN hay bí mật.

## 6. Tóm tắt nguyên tắc bảo mật

- Backend **không tin số liệu máy tự khai**: tiền, bộ đếm và vé tháng chỉ đổi theo bản ghi có chữ ký thẻ.
- Thẻ không đổi được tiền hay trạng thái nếu không có **chữ ký issuer**, và Backend chỉ ký khi đúng quyền, đúng giá.
- **Thử thách dùng một lần, có hạn** nên không phát lại được chữ ký cũ. Bộ đếm tăng dần nên phát hiện được thẻ bị sao chép hoặc quay lui.
- Khóa riêng của issuer được mã hóa khi lưu, mật khẩu băm BCrypt, thân yêu cầu giới hạn 1 MB.
