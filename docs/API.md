# Hợp đồng REST

JSON, lỗi dạng `{"error":"..."}`. Ngày `yyyy-MM-dd`, ngày giờ `yyyy-MM-ddTHH:mm:ss`. Mọi API trừ mục "Công khai" cần `Authorization: Bearer <token>`; thiếu/sai token: 401, sai vai trò: 403.
Vai trò: `ADMIN` (toàn quyền), `KIOSK` (máy bán vé), `TERMINAL` (máy quẹt), `PASSENGER` (hành khách, chỉ vào được `/api/portal/**`, `/api/auth/me|change-password|logout`). Các mục ghi "mọi vai trò" ở dưới nghĩa là mọi vai trò nhân viên, không gồm `PASSENGER`. Danh sách phân trang: `?page=0&size=50` trả `{"items":[...],"total":n}`; `size` tối đa 500, `page` âm, `size` < 1 hoặc page×size vượt 2^31: 400. Thân yêu cầu trên 1 MB: 413.

## Công khai
- `GET /api/health` → `{"status":"UP"}`
- `POST /api/auth/login` `{username,password}` → `{token,username,role,expiresAt,fullName,mustChangePassword,routeId,passengerId}`; sai: 401 (ghi nhật ký); sai 5 lần liên tiếp: khóa tên đó 5 phút, trả 429. Tên đăng nhập không phân biệt hoa thường. Đúng mật khẩu nhưng tài khoản bị vô hiệu hóa: 401 "Tài khoản đã bị vô hiệu hóa..." (`LOGIN_DISABLED`)
- `POST /api/auth/logout` (có token) → 204. Các lệnh không có dữ liệu trả về khác (`DELETE`, `PUT .../photo`) cũng trả 204

## Tài khoản của chính mình (mọi tài khoản đã đăng nhập, kể cả `PASSENGER`)
- `GET /api/auth/me` → `{username,role,fullName,mustChangePassword,routeId,passengerId}`
- `POST /api/auth/change-password` `{oldPassword,newPassword}` → 204. Sai mật khẩu cũ: 400 (đếm chung với 5 lần đăng nhập sai, quá thì 429); mật khẩu mới dài 8-200 ký tự, không trùng tên đăng nhập, khác mật khẩu cũ (400). Thành công: tắt `mustChangePassword`, thu hồi mọi phiên khác của tài khoản, giữ phiên đang dùng. Nhật ký `PASSWORD_CHANGE`.
- `mustChangePassword = true` (tài khoản Admin mới tạo hoặc vừa đặt lại mật khẩu): mọi API khác ngoài mục này và `logout` trả 403 `"Cần đổi mật khẩu trước khi tiếp tục"`.

Tài khoản dev được tạo khi CSDL trống: `admin`, `kiosk`, `terminal`; mật khẩu từ `BUSCARD_ADMIN_PASSWORD`, `BUSCARD_KIOSK_PASSWORD`, `BUSCARD_TERMINAL_PASSWORD`, mặc định `admin123`, `kiosk123`, `terminal123` (chỉ cho demo, log cảnh báo).

## Quản lý tài khoản (ADMIN)
`User = {username, fullName, role, enabled, mustChangePassword, routeId, passengerId, createdAt, updatedAt}` (không bao giờ trả mật khẩu hay hash)
- `GET /api/users?q=&role=&enabled=&page=&size=` (`q` khớp tên đăng nhập, họ tên), `GET /api/users/{username}` (không có: 404)
- `POST /api/users` `{username,fullName,role,password,routeId}` → User với `mustChangePassword=true`. `username` 3-32 ký tự `[a-z0-9._-]` (được đưa về chữ thường), trùng: 409. `role` chỉ `ADMIN|KIOSK|TERMINAL` (`PASSENGER`: 400, tạo tại quầy). `routeId` chỉ cho `TERMINAL` và phải là tuyến có thật (400); null là mọi tuyến. Nhật ký `USER_CREATE`.
- `PUT /api/users/{username}` `{fullName,role,enabled,routeId}` → User. Đổi vai trò, đổi tuyến hoặc vô hiệu hóa: thu hồi mọi phiên đăng nhập (và phiên chủ thẻ) của tài khoản. Không tự đổi vai trò hay tự vô hiệu hóa (409); không làm mất Admin hoạt động cuối cùng (409); không chuyển giữa `PASSENGER` và vai trò nhân viên (400). Nhật ký `USER_UPDATE` kèm các thay đổi.
- `POST /api/users/{username}/reset-password` `{password}` → User với `mustChangePassword=true`, thu hồi mọi phiên. Không áp dụng cho chính mình (400, dùng đổi mật khẩu) và cho `PASSENGER` (400, đặt lại tại quầy). Nhật ký `PASSWORD_RESET`.
- Máy quẹt có `routeId`: bản ghi TAP_IN/TAP_OUT của tuyến khác vẫn được nhận (có chữ ký thẻ, phải đối soát đủ) nhưng ghi nhật ký `TERMINAL_ROUTE_MISMATCH`. Tuyến đang gán cho tài khoản nào: `DELETE /api/routes/{id}` trả 409.

## Tài khoản hành khách tại quầy (ADMIN, KIOSK; luôn cần `X-Card-Session` của chính thẻ đó, kể cả ADMIN: 403)
`PortalAccount = {username, enabled, createdAt}`. Thẻ phải có hành khách (409) và không ở `LOST|REVOKED|REPLACED` (409).
- `GET /api/cards/{id}/portal-account` → PortalAccount; hành khách chưa có tài khoản: 404
- `POST /api/cards/{id}/portal-account` `{username,password}` → PortalAccount. Mỗi hành khách tối đa một tài khoản (409); tên đăng nhập đã dùng: 409; quy tắc tên và mật khẩu như trên; không phải đổi mật khẩu khi đăng nhập (hành khách tự nhập). Nhật ký `PORTAL_ACCOUNT_CREATE`.
- `POST /api/cards/{id}/portal-account/reset-password` `{password}` → PortalAccount; thu hồi mọi phiên của tài khoản. Chưa có tài khoản: 404. Nhật ký `PORTAL_PASSWORD_RESET`.

## Cổng hành khách (PASSENGER)
Chỉ thấy các thẻ có `passengerId` của tài khoản; thẻ của người khác hoặc không tồn tại: 404. Không API nào ở đây đổi số dư, vé tháng hay bộ đếm.
`PortalCard = {cardId, status, statusReason, category, cardExpiry, balance, lowBalance, balanceAsOf, passType, passRoute, passRouteCode, passExpiry, passActive, replacedBy, canReportLost}`. `balance` là số dư đã đối soát tới `balanceAsOf` (thời điểm bản ghi mới nhất, null nếu chưa có); `lowBalance` khi dưới 20.000đ. Thẻ còn hiệu lực mà nằm trong danh sách đen chỉ báo `"Thẻ đang bị chặn, vui lòng liên hệ quầy"`, không lộ lý do đối soát.
- `GET /api/portal/me` → `{username, fullName, passengerId, category, cards: [PortalCard]}` (mọi thẻ của hành khách, kể cả thẻ cũ đã thay thế; mới nhất trước)
- `GET /api/portal/cards/{id}/transactions?from=&to=&page=&size=` → trang `{txCounter, txType, amount, balanceAfter, routeId, routeCode, stationId, stationName, txTime}` (mới nhất trước; không có cờ bất thường)
- `GET /api/portal/trips?cardId=&from=&to=&page=&size=` → trang Trip như `/api/trips`; không có `cardId`: mọi thẻ của hành khách
- `POST /api/portal/cards/{id}/report-lost` `{password, reason?}` (reason tối đa 150 ký tự) → PortalCard. Xác nhận bằng mật khẩu tài khoản (sai: 400, nhật ký `PORTAL_REPORT_LOST` thất bại; đếm chung giới hạn đăng nhập). Giống `report-lost` của Admin: thẻ `LOST` và vào danh sách đen `LOST`, nhật ký `CARD_REPORT_LOST` mang tên tài khoản hành khách. Đã báo mất: 409. Hủy báo mất chỉ tại quầy (Admin).

## Hành khách (ADMIN ghi; KIOSK đọc, sửa)
`Passenger = {id, fullName, dateOfBirth, phone, category, hasPhoto, createdAt, updatedAt}`
- `POST /api/passengers`, `PUT /api/passengers/{id}` `{fullName,dateOfBirth,phone,category}` (đổi category: chỉ ADMIN)
- `GET /api/passengers?q=&page=&size=`, `GET /api/passengers/{id}`
- `PUT|GET /api/passengers/{id}/photo` `{photoBase64}` (JPEG tối đa 8 KB)

## Thẻ
`Card = {cardId, passengerId, passengerName, publicKeyX509, state, lockReason, adminStatus, status, statusReason, category, cardExpiry, balance, passType, passRoute, passExpiry, lastTxCounter, blacklisted, replacedBy, replaces, pendingTransfer, transferPass, issuedAt, updatedAt}`
- `state`: trạng thái trên chip. `adminStatus`: `NORMAL|LOCKED|LOST|REVOKED|REPLACED`. `status` (tính ra): `NOT_ACTIVATED|ACTIVE|EXPIRED|LOCKED|LOST|REVOKED|REPLACED`.
- `POST /api/cards` (ADMIN) `{cardId,publicKeyBase64,category,cardExpiry,passengerId}`; trùng cardId hoặc **trùng khóa công khai**: 409. Category phải khớp hành khách, thẻ ưu tiên bắt buộc có hành khách (409).
- `GET /api/cards?q=&status=&page=&size=` (ADMIN, KIOSK); `GET /api/cards/{id}` (mọi vai trò; TERMINAL không nhận tên/hành khách)
- `POST /api/cards/{id}/lock|unlock|report-lost|cancel-lost|revoke` (ADMIN) `{reason}` → Card. `report-lost` và `revoke` tự thêm vào danh sách đen; `cancel-lost` gỡ mục do báo mất. Thẻ REVOKED/REPLACED không đổi được nữa (409).
- `POST /api/cards/{id}/reissue` (ADMIN) `{newCardId,publicKeyBase64,cardExpiry,reason}` → Card mới. Thẻ cũ phải có hành khách, thành `REPLACED` và vào danh sách đen; thẻ mới có `pendingTransfer` = số dư thẻ cũ đã đối soát, vé tháng còn hạn trả về trong `transferPass {passType,passRoute,passExpiry}` hoặc null. `transferPass` được lưu kèm thẻ mới và cũng có trong Card cho tới khi dùng: một bản ghi BUY_PASS giá 0 khớp đúng loại/tuyến/hạn sẽ được chấp nhận không gắn cờ và xóa `transferPass`; `pendingTransfer` về 0 khi nhận bản ghi TOP_UP khớp phiếu TRANSFER. Chuyển tiền trên chip bằng lệnh TOP_UP do issuer ký với `"purpose":"TRANSFER"`.
  Thẻ đang có mục `FRAUD`: 409, phải gỡ khỏi danh sách đen trước khi cấp lại.
- `PUT /api/cards/{id}/passenger` (ADMIN) `{passengerId}` → Card. Chỉ khi thẻ chưa có hành khách (409 nếu đã có); category thẻ phải khớp hành khách (409). Thẻ REVOKED/REPLACED: 409.
- `PUT /api/cards/{id}/sync` (ADMIN, KIOSK) `{state,lockReason,category,cardExpiry}`: **không** nhận số dư, bộ đếm, vé tháng; KIOSK chỉ đổi được state/lockReason; không đổi `adminStatus`. Chip đã REVOKED, hoặc đã kích hoạt mà báo PERSONALIZED: 409.

## Danh sách đen
`Entry = {cardId, reason, source, createdBy, createdAt}`, `source`: `MANUAL|LOST|REVOKED|REPLACED|FRAUD`
- `GET /api/blacklist` (mọi vai trò) → mảng; `POST /api/blacklist` (ADMIN) `{cardId,reason}`; `DELETE /api/blacklist/{cardId}` (ADMIN). Mỗi thẻ một mục, lý do nặng hơn thay lý do nhẹ (LOST < MANUAL < FRAUD < REPLACED < REVOKED). Đã có mục nặng bằng hoặc hơn: POST trả 409; thẻ LOST/REVOKED/REPLACED: DELETE trả 409

## Issuer
- `GET /api/issuer/public-key` (ADMIN, KIOSK)
- `POST /api/issuer/sign` `{cardId,ins,challengeBase64,payloadBase64,purpose?}` → `{signatureBase64}`. ADMIN: mọi lệnh cho phép. KIOSK: chỉ `TOP_UP` và `purpose` khác TRANSFER. TERMINAL: chỉ `SET_STATUS` sang LOCKED với thẻ đang trong danh sách đen. `TOP_UP` bị từ chối (409) khi thẻ không `ACTIVE` hoặc trong danh sách đen; số tiền 1.000–5.000.000 (trừ TRANSFER, phải đúng bằng `pendingTransfer`). Số tiền ngoài khoảng: 400; TRANSFER sai số tiền: 409. Thẻ REVOKED/REPLACED chỉ ký được SET_STATUS sang LOCKED/REVOKED (409). Mọi lần ký đều ghi nhật ký. Mỗi lần ký TOP_UP lưu một phiếu (thẻ, số tiền, thời điểm trong payload, có phải TRANSFER). Được ký lại TRANSFER khi lần trước gián đoạn, nhưng nhận xong một bản ghi TRANSFER thì mọi phiếu TRANSFER còn lại của thẻ mất hiệu lực. Bản ghi được coi là TRANSFER theo phiếu, không theo số tiền trùng nhau. Cấp lại tiếp một thẻ chưa chuyển xong tiền cũng hủy các phiếu TRANSFER của thẻ đó. Thời điểm trong payload không hợp lệ: 400.

## Giao dịch & đối soát
`Tx = {id, cardId, txCounter, txType, amount, balanceAfter, routeId, stationId, txTime, flags, verified, anomaly, recordedAt}`; `anomaly`: null hoặc mã, nhiều mã nối bằng dấu phẩy.
- `POST /api/transactions` (mọi vai trò) `{rawBase64,signatureBase64,passType?,passRoute?,passExpiry?}`
  - gửi lại y hệt: 200, trả bản ghi cũ. Cùng bộ đếm nhưng nội dung khác và chữ ký hợp lệ: 409, tự đưa thẻ vào danh sách đen (`FRAUD`). Chữ ký sai: 403. Thẻ không tồn tại: 404.
  - bộ đếm nhỏ hơn bộ đếm cuối nhưng chưa có: **chấp nhận** (đồng bộ offline muộn), không hạ số dư/bộ đếm của thẻ.
  - `BALANCE_MISMATCH` (không khớp bản ghi liền kề), `COUNTER_GAP` (còn thiếu bộ đếm trước; tự xóa khi bù đủ), `BLACKLISTED_CARD`, `FUTURE_TIME`, `UNAUTHORIZED_TOP_UP` (không khớp phiếu TOP_UP chưa dùng nào của thẻ theo số tiền và thời điểm; thẻ phát hành trước khi có phiếu: bỏ qua với bản ghi có thời điểm trước lúc nâng cấp; thẻ vào danh sách đen `FRAUD`), `PASS_PRICE_MISMATCH` (giá vé tháng thấp hơn giá tính ở Backend, hoặc hạn khai vượt quá một tháng; vé trả thiếu tiền không được ghi nhận). Loại vé và tuyến lấy từ bản ghi đã ký. Vé tháng của thẻ được tính lại từ mọi bản ghi BUY_PASS theo thứ tự bộ đếm mỗi khi nhận bản ghi: mỗi lần mua cộng tối đa 31 ngày vào vé đang gia hạn; khi còn thiếu bản ghi trước thì hạn khai dài hơn bị cắt nhưng chưa gắn cờ, bù đủ thì gắn cờ.
  - Cờ của bản ghi lên/xuống: `PASS_USED` chỉ nói về lượt hiện tại (`TxRecord.passUsed()`), `PENALTY` là tiền phạt của chuyến trước; với BUY_PASS byte cờ là loại vé (`purchasedPassType()`). Bản ghi từ applet cũ (trước S5) có thể đặt `PASS_USED` khi vé chỉ phủ chuyến bị quên: Backend coi lượt có trả tiền là không dùng vé, nhưng lượt giá 0 (người cao tuổi, khuyết tật, lên tuyến theo chặng) từ applet cũ vẫn có thể bị tính là lượt vé tháng. `BALANCE_MISMATCH` tự đưa vào danh sách đen (`FRAUD`).
- `GET /api/transactions?cardId=&type=&from=&to=&anomaly=true&page=&size=` (ADMIN), `GET /api/transactions/card/{cardId}` (ADMIN, KIOSK) → mảng

## Chuyến đi, báo cáo, nhật ký (ADMIN; chuyến của một thẻ: KIOSK đọc được)
`Trip = {id, cardId, routeId, routeCode, boardStation, boardStationName, boardTime, alightStation, alightStationName, alightTime, stops, fare, penalty, passUsed, status}`, `status`: `COMPLETED|OPEN|UNCLOSED`. Tiền phạt thuộc về chuyến bị quên quẹt xuống.
- `GET /api/trips?cardId=&routeId=&from=&to=&page=&size=`
- `GET /api/reports/ridership?from=&to=&routeId=` → `[{date,routeId,routeCode,rides,passRides}]`
- `GET /api/reports/revenue?from=&to=&routeId=` → `[{date,routeId,routeCode,fareRevenue,penaltyRevenue,passRevenue}]` (vé liên tuyến: `routeId=0`)
- `GET /api/reports/summary?from=&to=` → `{rides,passRides,fareRevenue,penaltyRevenue,passRevenue,topUpTotal,activeCards,blacklistedCards,anomalies}`. Nạp tiền không phải doanh thu; TRANSFER và `UNAUTHORIZED_TOP_UP` không tính vào `topUpTotal`.
- `GET /api/audit-logs?q=&action=&from=&to=&page=&size=` → `{id,time,username,role,action,target,detail,success}`

## Tuyến & giá
`Route = {routeId, code, name, mode, baseFare, farePerStation, maxFare, monthlyPassPrice, stations:[{stationId,sequenceOrder,name}]}`
- `GET /api/routes`, `GET /api/fares/quote`, `GET /api/passes/pricing` (mọi vai trò, giữ như hiện có)
- `POST /api/routes`, `PUT /api/routes/{id}`, `DELETE /api/routes/{id}` (ADMIN; xóa tuyến đã có giao dịch hoặc vé tháng: 409; tuyến đã có giao dịch không đổi được `mode`, không bỏ được trạm đã dùng: 409)

## Bổ sung sau kiểm định H4 (ưu tiên hơn các mục trên nếu mâu thuẫn)

### Thẻ (applet)
- `BUY_PASS` trở thành lệnh do issuer ký, giống `TOP_UP`: cần PIN + `GET_CHALLENGE`; dữ liệu `passType(1) route(2) newExpiry(4) price(4) dateTime(6) || chữ ký issuer(128)`. Không có chữ ký hợp lệ: `6A96`, thẻ không đổi.
- `INTERNAL_AUTH` với `P1=01`: chỉ trả lời khi PIN đã xác thực trong phiên (nếu không: `6982`), ký `challenge ‖ cardId ‖ txCounter ‖ 01`. `P1=00` giữ nguyên như cũ.

### Thử thách từ Backend
- `GET /api/cards/{id}/challenge` (mọi vai trò) → `{challengeBase64, expiresAt}`: 16 byte, dùng một lần, hết hạn sau 2 phút.

### Phiên chủ thẻ (yêu cầu PIN của đặc tả 2, 3, 4 được bảo đảm ở Backend)
- `POST /api/cards/{id}/holder-session` (KIOSK, ADMIN) `{challengeBase64, signatureBase64, txCounter}`: chữ ký `INTERNAL_AUTH P1=01` của thẻ trên thử thách vừa lấy → `{token, expiresAt}` (10 phút, chỉ cho thẻ đó và hành khách của nó). Gửi kèm header `X-Card-Session: <token>`.
- KIOSK **bắt buộc** có phiên chủ thẻ đúng thẻ/hành khách cho: `GET/PUT /api/passengers/{id}`, ảnh, `GET /api/transactions/card/{id}`, `GET /api/trips?cardId=`. KIOSK không được `GET /api/passengers` (danh sách) và `GET /api/cards` (danh sách): 403. `GET /api/cards/{id}` với KIOSK không có phiên: bỏ thông tin hành khách như TERMINAL. ADMIN không đổi.

### Mua vé tháng
- `POST /api/issuer/sign` nhận `INS_BUY_PASS` (ADMIN, KIOSK). Backend chỉ ký khi: thẻ ACTIVE, không trong danh sách đen; `price` đúng giá Backend tính theo đối tượng **của thẻ ở Backend**; `newExpiry` đúng quy tắc (cộng dồn tối đa 30 ngày khi cùng loại và tuyến với vé còn hạn đã đối soát, nếu không thì từ ngày trong payload). Vé chuyển khi cấp lại: chỉ ADMIN, `purpose:"TRANSFER"`, giá 0, đúng `transferPass`.
- Mỗi lần ký lưu một phiếu như TOP_UP. Bản ghi BUY_PASS không khớp phiếu chưa dùng: `UNAUTHORIZED_PASS`, thẻ vào danh sách đen `FRAUD`, vé không được công nhận.

### Đối soát giá vé
- `FARE_MISMATCH`: lượt có trừ tiền mà số tiền khác giá tính từ tuyến, trạm, đối tượng (và tiền phạt nếu có cờ phạt). Quẹt xuống: theo số trạm từ trạm lên của chuyến. Lượt có `PASS_USED` mà Backend không có vé đã đối soát phủ tuyến và ngày đó (khi không còn bộ đếm thiếu phía trước): `PASS_NOT_FOUND`.
- Đưa vào danh sách đen `FRAUD` khi số tiền thấp hơn giá của **mọi** đối tượng mà thẻ có trong 30 ngày qua, và với `PASS_NOT_FOUND`. Các trường hợp khác chỉ gắn cờ.
- Giới hạn đã biết: đầu đọc giả khai trạm xuống sớm hơn với đúng giá của trạm đó thì không phát hiện được.

### Đối tượng ưu tiên
- ADMIN đổi `category` của hành khách thì Backend đổi category của các thẻ chưa thu hồi của người đó, lưu lịch sử đổi, và đặt `categoryPendingOnChip=true` (thêm vào Card) cho tới khi `/sync` báo chip đã đúng. Máy quẹt online tính giá theo category Backend khi khác chip; máy bán vé/admin tự ghi `UPDATE_PARAMS` lên chip ở lần chạm kế tiếp.

### Báo gian lận từ máy quẹt
- `POST /api/cards/{id}/fraud-report` (mọi vai trò) `{challengeBase64, signatureBase64, txCounter, reason}`: chữ ký `INTERNAL_AUTH P1=00` trên thử thách vừa lấy. Nếu bộ đếm trong chữ ký nhỏ hơn `lastTxCounter`: thẻ vào danh sách đen `FRAUD`, trả Card (sau đó TERMINAL được ký SET_STATUS LOCKED). Không chứng minh được: 422, không đổi gì. Ghi nhật ký.

### Bộ đếm trong bằng chứng
- `txCounter` là bộ đếm thẻ báo trong GET_INFO lúc ký; Backend xác minh chữ ký với đúng giá trị đó (không dò). Phiên chủ thẻ: `txCounter` phải ≥ `lastTxCounter` của Backend, nếu không thì 409 (thẻ quay lui). Thử thách sai/đã dùng/hết hạn hoặc chữ ký không đúng: 422 (như báo gian lận); 403 chỉ dùng cho sai vai trò hoặc thiếu phiên. Mỗi thử thách bị hủy ngay cả khi lần thử thất bại.

### KIOSK ghi lại đối tượng lên chip
- KIOSK được ký `UPDATE_PARAMS` chỉ khi `categoryPendingOnChip=true`, category trong payload bằng category Backend của thẻ và hạn thẻ không đổi; ngoài ra 403.

### Khác
- PostgreSQL trong docker compose chỉ mở cổng 5432 trên `127.0.0.1`, không mở CSDL ra mạng.
- Giới hạn đã biết: hai lượt quẹt khác nhau cùng tuyến, trạm, số tiền, phút và bộ đếm cho bản ghi giống hệt; Backend coi là gửi lại.

### Bổ sung sau kiểm định lại (Q4)
- Đối soát giá vé không bao giờ bỏ qua một bản ghi vì thiếu bộ đếm phía trước. Mỗi bản ghi được xét với ngữ cảnh gần nhất đang có: quẹt xuống dùng bản ghi quẹt lên liền trước của chuyến đó, vé tháng tính từ các phiếu BUY_PASS đã ký. Thiếu ngữ cảnh thì giả định có lợi nhất cho hành khách mà vẫn khớp dữ liệu đã biết. Khoảng trống bộ đếm chưa được bù sau 72 giờ, trong khi thẻ đã có giao dịch mới hơn được nộp: `COUNTER_GAP_STALE` + nhật ký, không tự đưa vào danh sách đen.
- Đối tượng dùng khi đối soát: mọi đối tượng thẻ có trong khoảng từ 30 ngày trước đến 24 giờ sau thời điểm bản ghi (bù đồng hồ máy quẹt chỉ đến phút hoặc lệch giờ). `FARE_MISMATCH` chỉ gắn khi số tiền khác giá của mọi đối tượng thẻ có trong ±10 phút quanh thời điểm đó. Quy tắc FRAUD giữ nguyên, nhưng dùng khoảng thời gian mới này.
- Ký TOP_UP và BUY_PASS: thời điểm trong payload không được muộn hơn giờ máy chủ quá 5 phút (409). Vé tháng chỉ có hiệu lực từ ngày mua đến hạn; lượt `PASS_USED` trước ngày mua là `PASS_NOT_FOUND`.
- Phiên chủ thẻ gắn với phiên đăng nhập (token) đã mở nó, không phải tên tài khoản.
- Bản ghi `UNAUTHORIZED_PASS` không tính vào `passRevenue`.
- Số dư qua khoảng trống: tổng tiền bị trừ trong các bản ghi còn thiếu = số dư sau bản ghi đã biết liền trước + các khoản nạp có thể nằm trong khoảng trống (phiếu đã ký chưa khớp bản ghi) − số dư trước bản ghi đã biết liền sau. Nếu trước khoảng trống có chuyến theo chặng đang mở, và bản ghi liền sau là TAP_IN không có cờ phạt, thì phần còn thiếu phải gồm ít nhất một lần quẹt xuống. Tổng tiền thiếu nhỏ hơn giá quẹt xuống rẻ nhất có thể (theo mọi đối tượng trong khoảng thời gian đối soát): `FARE_MISMATCH` cho bản ghi liền sau, thẻ vào danh sách đen `FRAUD`.
- Ngày bắt đầu vé tháng có dung sai 15 phút: lượt `PASS_USED` trong vòng 15 phút trước thời điểm mua chỉ gắn `PASS_NOT_FOUND` (không FRAUD); sớm hơn nữa mới FRAUD.

### Bổ sung sau kiểm định vòng 4 (Q6)
- Lịch sử cấu hình tuyến: mỗi lần `POST/PUT/DELETE /api/routes` Backend lưu một phiên bản cấu hình tuyến (`mode`, `baseFare`, `farePerStation`, `maxFare`, `monthlyPassPrice`, danh sách trạm và thứ tự) kèm thời điểm bắt đầu hiệu lực. Xóa tuyến chỉ đánh dấu phiên bản cuối là đã xóa; lịch sử vẫn giữ. Không đổi dạng JSON của `Route` hay các API tuyến hiện có.
- Đối soát giá vé (`FARE_MISMATCH`, quy tắc FRAUD, số dư qua khoảng trống) dùng mọi phiên bản cấu hình tuyến có hiệu lực tại một thời điểm bất kỳ trong khoảng từ 30 ngày trước đến 24 giờ sau thời điểm bản ghi, kết hợp với tập đối tượng như mục Q4. Giá của bản ghi hợp lệ nếu khớp một tổ hợp (phiên bản tuyến, đối tượng) bất kỳ; ngưỡng FRAUD là giá thấp nhất trên mọi tổ hợp. Máy quẹt dùng bảng giá cũ (cache, offline) sau khi Admin đổi giá không làm thẻ bị gắn cờ hay vào danh sách đen.
- `UNKNOWN_STOP`: bản ghi TAP_IN/TAP_OUT có tuyến, trạm (hoặc trạm lên của chuyến, với quẹt xuống) không tồn tại trong phiên bản nào của tuyến đó trong khoảng thời gian trên, hoặc trạm không thuộc tuyến. Gắn `UNKNOWN_STOP`, thẻ vào danh sách đen `FRAUD`, ghi nhật ký. Bản ghi `UNKNOWN_STOP` không mở hay đóng chuyến theo chặng hợp lệ, và tiền phạt kèm theo (cờ `PENALTY`) được đối soát với chuyến đang mở như mọi TAP_IN khác.
- Giới hạn đã biết: trong 30 ngày sau khi tăng giá, đầu đọc giả thu theo giá cũ không bị phát hiện.
- Phiên bản đầu tiên của một tuyến (kể cả tuyến có trước khi có lịch sử) được coi là có hiệu lực từ xưa (đồng hồ máy quẹt chạy chậm); tuyến bị xóa rồi tạo lại thì phiên bản mới chỉ có hiệu lực từ lúc tạo lại. Lượt `UNKNOWN_STOP` lúc quẹt lên vẫn được ghi thành chuyến để tính doanh thu nhưng không mở chuyến theo chặng; lúc quẹt xuống không đóng chuyến đang mở. Giá quẹt xuống theo chặng cần trạm lên và trạm xuống cùng nằm trong một phiên bản.

### Bổ sung sau kiểm định vòng 5 (Q7)
- Thời điểm đối soát: thời điểm trong bản ghi do máy đọc khai, nên mọi khoảng thời gian dùng khi đối soát giá (phiên bản tuyến, đối tượng, vé tháng) tính quanh **thời điểm đối soát** = max(thời điểm bản ghi, thời điểm lớn nhất của các bản ghi đã nhận có bộ đếm nhỏ hơn của thẻ). Bản ghi có thời điểm sớm hơn thời điểm đó quá 24 giờ: gắn `TIME_REGRESSION` + nhật ký (chỉ gắn cờ). Doanh thu và chuyến vẫn theo thời điểm trong bản ghi.
- Quẹt xuống theo chặng mà không có phiên bản tuyến nào trong khoảng đối soát chứa cả trạm lên và trạm xuống (hai trạm đều tồn tại ở một phiên bản nào đó): không phải `UNKNOWN_STOP`; giá hợp lệ là bất kỳ giá quẹt xuống nào có thể của mọi phiên bản × đối tượng (nếu không khớp: `FARE_MISMATCH`). Ngưỡng FRAUD là giá quẹt xuống rẻ nhất có thể (giá cho 1 trạm hoặc giá cơ bản, tùy cách tính của tuyến) trên mọi phiên bản theo chặng × đối tượng trong khoảng đó. Chuyến được đóng.
- Kiểu chuyến của lượt quẹt lên: tuyến có cả phiên bản FLAT và DISTANCE trong khoảng đối soát thì lượt quẹt lên được coi là FLAT khi số tiền (trừ tiền phạt) khớp giá FLAT của một phiên bản × đối tượng và lớn hơn 0; coi là DISTANCE khi số tiền đó bằng 0 và không phải lượt `PASS_USED`; còn lại theo phiên bản có hiệu lực tại thời điểm đối soát. Ghép chuyến (`TripService`: mở chuyến theo chặng, chuyến UNCLOSED, tiền phạt thuộc chuyến bị quên) và luật số dư qua khoảng trống dùng cùng kết luận này. Máy dùng bảng giá cũ sau khi Admin đổi cách tính của tuyến không làm thẻ trung thực bị gắn cờ hay vào danh sách đen.
- Chuyến, lượt khách và doanh thu của tuyến đã xóa hiện `routeCode` theo phiên bản tuyến có hiệu lực lúc đi; tuyến được tạo lại với cùng `routeId` không đổi mã của dữ liệu cũ.
- Giới hạn đã biết: DB nâng cấp từ trước khi có lịch sử tuyến chỉ biết cấu hình lúc nâng cấp; bản ghi theo giá cũ hơn tới sau đó có thể bị gắn cờ.
- Khi tính thời điểm đối soát, thời điểm của một bản ghi trước chỉ được tính tới lúc Backend nhận nó cộng 5 phút (bản ghi ghi giờ tương lai không kéo theo các bản ghi sau). Vé tháng phải còn hiệu lực ở cả thời điểm trong bản ghi và thời điểm đối soát; quy tắc "lượt trước lúc mua" và dung sai 15 phút vẫn theo thời điểm trong bản ghi. `TIME_REGRESSION` áp cho mọi loại bản ghi.
- Báo cáo `ridership`/`revenue` có thể trả nhiều dòng cùng `date` và `routeId` khi mã tuyến đổi trong ngày (khác `routeCode`).

### Bổ sung sau kiểm định vòng 6 (Q9)
- Lượt `PASS_USED` có vé phủ ở thời điểm trong bản ghi nhưng không phủ ở thời điểm đối soát, và độ lùi (thời điểm đối soát − thời điểm bản ghi) không quá 24 giờ: chỉ gắn `PASS_NOT_FOUND`, không đưa vào danh sách đen (máy quẹt khác chạy nhanh giờ). Lùi quá 24 giờ: như cũ (`TIME_REGRESSION`, FRAUD).
- Quẹt xuống `PASS_USED` khi Backend chưa có bản ghi quẹt lên của chuyến (tới lệch thứ tự hoặc còn khoảng trống phía trước): vé được coi là phủ nếu phủ tuyến tại một thời điểm bất kỳ trong 24 giờ trước thời điểm quẹt xuống (giả định có lợi nhất cho hành khách); khi bản ghi quẹt lên tới thì chấm lại theo ngày lên xe như thường.
- Giới hạn đã biết: (1) đầu đọc giả ghi lùi lượt quẹt lên về lúc vé còn hạn khi thẻ chưa có bản ghi nào sau khi vé hết hạn được một chuyến theo chặng miễn phí, một lần mỗi lần vé hết hạn; (2) mỗi bản ghi đối soát lại theo toàn bộ lịch sử thẻ, khoảng 100 ms/bản ghi ở 3000 giao dịch một thẻ; bù một khoảng trống rất cũ có thể mất vài giây; (3) lượt quẹt lên giá 0 của người cao tuổi/khuyết tật trên tuyến vừa đổi kiểu giá có thể hiện chuyến "Quên quẹt xuống" với tiền phạt 0.
- Luật số dư qua khoảng trống dùng cùng ngoại lệ: lượt quẹt xuống bị thiếu được coi là có thể miễn phí khi vé phủ ngày lên xe và độ lùi không quá 24 giờ. Khoảng 24 giờ cho quẹt xuống chưa có quẹt lên tính trước thời điểm trong bản ghi quẹt xuống, và cũng áp dụng khi còn khoảng trống giữa lượt quẹt lên đã biết và lượt quẹt xuống.
- Giới hạn đã biết: lượt đi bằng vé ghi lùi dưới 24 giờ về lúc vé còn hạn chỉ bị gắn `PASS_NOT_FOUND`, không vào danh sách đen.
