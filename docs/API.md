# Hợp đồng REST

JSON, lỗi dạng `{"error":"..."}`. Ngày `yyyy-MM-dd`, ngày giờ `yyyy-MM-ddTHH:mm:ss`. Mọi API trừ mục "Công khai" cần `Authorization: Bearer <token>`; thiếu/sai token: 401, sai vai trò: 403.
Vai trò: `ADMIN` (toàn quyền), `KIOSK` (máy bán vé), `TERMINAL` (máy quẹt). Danh sách phân trang: `?page=0&size=50` trả `{"items":[...],"total":n}`; `size` tối đa 500, `page` âm, `size` < 1 hoặc page×size vượt 2^31: 400. Thân yêu cầu trên 1 MB: 413.

## Công khai
- `GET /api/health` → `{"status":"UP"}`
- `POST /api/auth/login` `{username,password}` → `{token,username,role,expiresAt}`; sai: 401 (ghi nhật ký); sai 5 lần liên tiếp: khóa tên đó 5 phút, trả 429
- `POST /api/auth/logout` (có token) → 204. Các lệnh không có dữ liệu trả về khác (`DELETE`, `PUT .../photo`) cũng trả 204

Tài khoản dev được tạo khi CSDL trống: `admin`, `kiosk`, `terminal`; mật khẩu từ `BUSCARD_ADMIN_PASSWORD`, `BUSCARD_KIOSK_PASSWORD`, `BUSCARD_TERMINAL_PASSWORD`, mặc định `admin123`, `kiosk123`, `terminal123` (chỉ cho demo, log cảnh báo).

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
