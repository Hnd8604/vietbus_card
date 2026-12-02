# VietBus Card – Hệ thống thẻ xe buýt thông minh ứng dụng Java Card

Java Card applet (chạy trên JCardSim) + Desktop Swing (máy bán vé, máy quẹt trên xe, Admin) + Backend Spring Boot/PostgreSQL.

## Cấu trúc

| Module | Nội dung |
|---|---|
| `card-applet` | `BusCardApplet` — Java Card 3.0.5 classic (chỉ byte/short) |
| `common` | Giao thức phía host: `BusCardClient`, `CardInfo`, `TxRecord`, `PassengerProfile`, RSA helpers |
| `backend` | *(giai đoạn 3)* Spring Boot REST + PostgreSQL |
| `desktop` | *(giai đoạn 4)* Swing + JCardSim |

## Yêu cầu

- JDK 21, Maven 3.9+
- Docker (cho PostgreSQL): `docker compose up -d`
- **jcardsim 3.0.5-SNAPSHOT** trong `~/.m2` (không có trên Maven Central — bản Central 2.2.2 quá cũ):

```bash
git clone --depth 1 https://github.com/licel/jcardsim.git
git clone --depth 1 https://github.com/martinpaljak/oracle_javacard_sdks.git
cd jcardsim
JC_CLASSIC_HOME=$PWD/../oracle_javacard_sdks/jc305u3_kit mvn install -DskipTests -Djava.version=1.8
```

Applet được biên dịch với Java Card 3.0.5 API của Oracle SDK. File này không được đưa lên git, hãy tự chép vào `lib/`:

```bash
mkdir -p lib && cp ../oracle_javacard_sdks/jc305u3_kit/lib/api_classic.jar lib/
```

## Build & test

```bash
mvn -pl common,card-applet test
```

## Giao thức APDU (CLA = 0x80)

| INS | Lệnh | Điều kiện |
|---|---|---|
| 10 | GET_INFO — 52 byte thông tin công khai | — |
| 11 | GET_PUBLIC_KEY | đã cá nhân hóa |
| 12 | INTERNAL_AUTH — ký challenge ‖ cardId ‖ txCounter | đã cá nhân hóa |
| 13 | GET_CHALLENGE — cho 1 lệnh issuer | — |
| 20 / 21 / 22 | VERIFY_PIN / CHANGE_PIN / UNBLOCK_PIN | — / PIN / issuer |
| 30 / 31 | READ_PROFILE / UPDATE_PROFILE (AES) | PIN |
| 32 / 33 | READ_PHOTO / WRITE_PHOTO (khối 224 byte, AES) | PIN |
| 40 | TOP_UP | PIN + issuer |
| 41 / 42 | TAP_IN / TAP_OUT | thẻ ACTIVE |
| 43 | BUY_PASS | PIN |
| 44 | GET_LAST_TX | — |
| 50 / 51 | SET_STATUS / UPDATE_PARAMS | issuer |
| 60 / 61 | PERSONALIZE / ACTIVATE | INSTALLED / PERSONALIZED + issuer |

Lệnh **issuer**: thẻ phát challenge 16 byte; Backend ký `SHA256withRSA(challenge ‖ cardId ‖ INS ‖ payload)` bằng khóa riêng nhà phát hành; thẻ xác minh bằng khóa công khai nạp lúc cá nhân hóa. Challenge dùng một lần.

Mọi lệnh thay đổi số dư trả về bản ghi 40 byte + chữ ký RSA của thẻ:
`cardId(16) counter(4) type(1) amount(4) balanceAfter(4) route(2) station(2) dateTime(6) flags(1)`.

`flags` của TAP_IN / TAP_OUT: bit `0x01` PASS_USED = chính lượt đi này được vé tháng chi trả (không nói gì về chuyến quên quẹt trước đó); bit `0x02` PENALTY = số tiền có cộng phí phạt của chuyến theo chặng bị quên quẹt xuống. Bản ghi BUY_PASS thì `flags` là mã loại vé đã mua (`1` một tuyến, `2` liên tuyến); phía host đọc bằng `TxRecord.purchasedPassType()`, còn `passUsed()` / `penaltyApplied()` luôn `false` với bản ghi mua vé.

Status word riêng: `6A90` không đủ số dư · `6A91` thẻ hết hạn · `6A92` thẻ bị khóa/thu hồi · `6A93` chưa quẹt lên · `6A94` vé tháng sai tuyến · `6A95` vượt hạn mức · `6A96` sai chữ ký issuer · `6A88` thẻ chưa có giao dịch nào · `63Cx` sai PIN còn x lần · `6983` PIN bị khóa.

Quy tắc thẻ:
- GET_LAST_TX trên thẻ chưa có giao dịch trả `6A88`; `BusCardClient.getLastTx()` trả `null`.
- PERSONALIZE / UPDATE_PARAMS từ chối đối tượng ngoài `0..3` bằng `6A80`, không ghi gì lên thẻ.
- Vé tháng cho chuyến theo chặng được xét theo **ngày lên xe**: chuyến lên xe trong ngày cuối của vé và quẹt xuống sau nửa đêm vẫn miễn phí (TAP_OUT), giống như khi quên quẹt xuống.
- Phí phạt: chuyến theo chặng chưa quẹt xuống được xét theo **ngày lên xe của chính chuyến đó**; vé tháng khi ấy phủ tuyến thì không phạt. Tổng phạt + giá vé tràn 32 bit hoặc vượt số dư ⇒ `6A90`. `6A94` chỉ khi vé tháng còn hạn nhưng không phủ tuyến này và số dư đủ trả phần phạt; thiếu tiền phạt ⇒ `6A90`.
- Khóa PIN (sai 5 lần) chỉ gỡ bằng UNBLOCK_PIN; thẻ trở về trạng thái trước khi khóa (PERSONALIZED hoặc ACTIVE, không bao giờ ACTIVE nếu chưa ACTIVATE). SET_STATUS ACTIVE bị từ chối `6985` khi PIN đang bị khóa, kể cả khi Admin đã khóa đè lên; UNBLOCK_PIN giữ nguyên khóa Admin. VERIFY_PIN trên thẻ thu hồi trả `6A92`.
- Ảnh ghi dở (rút thẻ giữa chừng): `BusCardClient.readPhoto()` trả `null`, không bao giờ đệm số 0.

## Ghi chú bảo mật

- Hồ sơ/ảnh mã hóa AES-128-CBC bằng DEK ngẫu nhiên; DEK được bọc bằng `KEK = SHA-256(PIN ‖ salt)[0..16]`. Đổi PIN chỉ bọc lại DEK. Admin reset PIN ⇒ DEK mới, hồ sơ cũ bị xóa và ghi lại từ Backend.
- Khóa riêng RSA của thẻ sinh trên thẻ, không có lệnh xuất.
- Thẻ không có đồng hồ: máy đọc gửi ngày giờ trong lệnh; Backend đối soát thời gian và bộ đếm giao dịch.
- RSA-1024 để chữ ký vừa một APDU ngắn; trên thẻ thật nên dùng RSA-2048 + extended APDU hoặc ECDSA P-256.
