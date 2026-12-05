# VietBus Card – Hệ thống thẻ xe buýt thông minh dùng Java Card

Applet Java Card (chạy trên JCardSim) + ứng dụng Desktop Swing (Quản trị, máy bán vé, máy quẹt trên xe) + Backend Spring Boot (PostgreSQL). Đặc tả 10 tính năng nằm trong `CLAUDE.md`, hợp đồng REST trong `docs/API.md`.

## Cấu trúc

| Module | Nội dung |
|---|---|
| `card-applet` | `BusCardApplet` — Java Card 3.0.5 classic (chỉ byte/short, không cấp phát sau install) |
| `common` | Giao thức phía host: `BusCardClient`, `CardInfo`, `TxRecord`, `PassengerProfile`, RSA |
| `backend` | Spring Boot 3 / Java 21 / JPA: REST, phân quyền, đối soát, báo cáo, nhật ký |
| `desktop` | Swing + FlatLaf + JCardSim; nghiệp vụ ở `com.buscard.desktop.service` (không phụ thuộc Swing) |
| `e2e` | Kịch bản đầu-cuối: Backend thật (jar) + dịch vụ desktop + thẻ JCardSim |

## Yêu cầu

- JDK 21, Maven 3.9+, Git (trên Windows dùng Git Bash cho các script `.sh`).
- Python 3 và `curl` (chỉ cho `scripts/e2e.sh`).
- Docker, để chạy PostgreSQL 16 (`docker-compose.yml`); hoặc một PostgreSQL có sẵn, trỏ tới bằng `BUSCARD_DB_URL`.
- Màn hình đồ họa cho ứng dụng Desktop.

## Cài đặt một lần: jcardsim đã vá

```bash
scripts/setup-jcardsim.sh
```

Script tải mã nguồn jcardsim (commit cố định) và bộ Oracle Java Card SDK, chép `api_classic.jar` vào `lib/` (không đưa lên git), vá rồi cài `com.licel:jcardsim:3.0.5-vietbus` vào `~/.m2`. Cần mạng cho lần chạy này.

**Vì sao phải vá:** jcardsim gốc sinh khóa bằng một nguồn ngẫu nhiên không có seed, nên *mọi thẻ mô phỏng có cùng cặp khóa RSA* và một thẻ sao chép vẫn qua được xác thực thử thách. Bản vá dùng `java.security.SecureRandom`, mỗi thẻ có khóa riêng. Không dùng bản jcardsim khác.

## Build và kiểm thử

```bash
scripts/verify.sh            # build sạch + toàn bộ test các module
scripts/e2e.sh               # Backend thật (database PostgreSQL tạm, khóa chủ tạm, cổng trống) + desktop + thẻ, 22 bước
E2E_SKIP_BUILD=1 scripts/e2e.sh   # dùng artifact đã build
mvn -o -q -pl desktop test   # một module (sau khi đã install common, card-applet)
```

Bảng truy vết test theo 10 tính năng: `docs/TEST_MATRIX.md`.

## Chạy hệ thống

Một lệnh chạy tất cả. CSDL là PostgreSQL 16 chạy bằng docker compose. Thư mục `./data/` chỉ còn chứa `master.key` và log Backend.

```bash
./run-all.sh                  # Windows: run-all.bat — build, bật PostgreSQL, Backend (cổng 8080) rồi mở Desktop
./run-all.sh --skip-build     # Windows: run-all.bat -SkipBuild — dùng jar đã build
./run-all.sh --keep-db        # Windows: -KeepDb — khi thoát vẫn để PostgreSQL chạy
./run-all.sh --stop           # Windows: -Stop — từ cửa sổ khác: tắt mọi Desktop, Backend VietBus và PostgreSQL
PORT=9090 ./run-all.sh        # Windows: set PORT=9090 rồi run-all.bat — đổi cổng Backend
```

Đóng Desktop hoặc Ctrl+C thì Backend và PostgreSQL cũng tắt (dữ liệu vẫn giữ trong volume Docker). Nếu cổng đã có Backend chạy sẵn, script dùng luôn Backend đó và khi thoát không tắt nó cũng như PostgreSQL. Khi cần tắt riêng Backend trong lúc Desktop vẫn mở (phần 9 của kịch bản test/demo), chạy hai cửa sổ: `./run-all.sh --backend-only` (Ctrl+C để tắt) và `./run-all.sh --desktop-only` (Windows: `-BackendOnly`, `-DesktopOnly`).

Biến môi trường đặt trước khi chạy (xem dưới):

```bash
export BUSCARD_MASTER_KEY="$(head -c 32 /dev/urandom | base64)"   # giữ lại giá trị này!
export BUSCARD_ADMIN_PASSWORD=... BUSCARD_KIOSK_PASSWORD=... BUSCARD_TERMINAL_PASSWORD=...
```

Kết nối đọc `BUSCARD_DB_URL`, `BUSCARD_DB_USER`, `BUSCARD_DB_PASSWORD` (mặc định `jdbc:postgresql://localhost:5432/buscard`, `buscard` / `buscard_dev`). Đặt `BUSCARD_DB_URL` thì script không bật Docker. Xem và quản lý CSDL:

```bash
scripts/db.sh psql      # psql vào database buscard, dùng được cả khi Backend đang chạy
scripts/db.sh backup    # sao lưu ra backups/<thời điểm>/buscard.sql
scripts/db.sh reset     # sao lưu rồi làm trống database (tắt Backend trước)
```

**Khóa chủ `BUSCARD_MASTER_KEY`** (base64 của 32 byte) mã hóa AES-256-GCM khóa riêng của nhà phát hành trong CSDL. Không đặt biến này thì Backend tạo và dùng tệp `./data/master.key`. Mất khóa chủ thì không giải mã được khóa issuer: mọi thẻ đã phát hành không nhận được lệnh issuer nữa. Hãy sao lưu nó tách khỏi CSDL.

**Tài khoản dev** `admin`, `kiosk`, `terminal` được tạo khi CSDL còn trống, mật khẩu lấy từ `BUSCARD_ADMIN_PASSWORD`, `BUSCARD_KIOSK_PASSWORD`, `BUSCARD_TERMINAL_PASSWORD`; không đặt thì là `admin123`, `kiosk123`, `terminal123` và Backend ghi cảnh báo. Mật khẩu mặc định chỉ dùng để demo: đặt biến môi trường trước lần chạy đầu tiên. Đăng nhập sai 5 lần liên tiếp khóa tài khoản đó 5 phút. Phiên đăng nhập có hạn 12 giờ. Admin tạo thêm tài khoản nhân viên ở tab **Tài khoản** (người dùng mới phải đổi mật khẩu lần đầu); hành khách tự mở tài khoản tại máy bán vé sau khi nhập PIN thẻ, rồi đăng nhập để xem thẻ và tự báo mất.

## Desktop

`run-all` chạy Desktop với các cờ `--add-opens` mà JCardSim cần trên Java 21. `--desktop-only` nối tới `BACKEND_URL` (mặc định `http://localhost:8080`); địa chỉ máy chủ cũng sửa được ở màn hình đăng nhập.

Ứng dụng lưu dữ liệu trong thư mục `cards/` ở gốc repo (đã có trong `.gitignore`): ảnh thẻ ảo `slot_1..3` và các khe khác, hàng đợi giao dịch ngoại tuyến (`pending_tx_queue.json`), danh sách giao dịch bị Backend từ chối (`rejected_tx.json`), bộ đệm tuyến, thẻ, danh sách đen, phiếu phát hành dở. Không xóa tệp hàng đợi khi còn giao dịch chưa đồng bộ.

Thẻ ảo do phiên bản applet cũ lưu có thể không đọc được nữa: ứng dụng báo và đề nghị làm trắng khe (Reset).

## Vai trò và màn hình

| Vai trò | Màn hình |
|---|---|
| ADMIN (thấy tất cả) | Quản trị thẻ (phát hành, cấp lại, tiếp tục phát hành dở, gia hạn, đổi đối tượng, đặt lại PIN, ghi lại hồ sơ, thu hồi), Hành khách và thẻ (đăng ký, sửa, ảnh; khóa/mở/báo mất/hủy báo mất/thu hồi/gắn hành khách không cần cắm thẻ), Danh sách đen, Báo cáo (biểu đồ lượt khách, doanh thu), Chuyến đi, Nhật ký hệ thống, Cảnh báo gian lận, Tuyến và giá |
| KIOSK | Máy bán vé: nạp tiền, mua/gia hạn vé tháng, đổi PIN, xem/sửa hồ sơ, lịch sử giao dịch và chuyến đi |
| TERMINAL | Máy quẹt trên xe: quẹt lên/xuống, nút "Trả bằng số dư" khi vé tháng sai tuyến |
| mọi vai trò | Hàng đợi và APDU: giao dịch chờ đồng bộ, giao dịch bị từ chối (gửi lại được), nhật ký APDU đã che PIN và dữ liệu cá nhân |

Màn hình đăng nhập có nút "Chạy máy quẹt ngoại tuyến": máy quẹt hoạt động không cần đăng nhập, giao dịch xếp hàng đợi đến khi đăng nhập lại. Phiên hết hạn thì ứng dụng hỏi đăng nhập lại, hàng đợi được giữ nguyên.

Ảnh chụp: `docs/screenshots/` (Backend giả lập) và `docs/screenshots/real/` (Backend thật).

## Dữ liệu demo

```bash
scripts/seed-demo.sh       # hoặc ./run-all.sh --seed (seed rồi chạy luôn)
scripts\seed-demo.bat      # Windows (cmd/PowerShell, không cần Git Bash); thêm -SkipBuild để dùng jar đã build
```

Tắt Backend và Desktop trước khi seed. Script sao lưu database `buscard` và chuyển `data/`, `cards/` hiện có sang `backups/<thời điểm>/`, làm trống database, bật một Backend tạm, rồi `DemoSeeder` (module desktop) chạy đúng luồng thật: Admin phát hành thẻ, máy bán vé nạp tiền/bán vé tháng, máy quẹt ghi các chuyến đi của 7 ngày gần nhất. Mọi giao dịch đều do thẻ JCardSim ký, và script dừng với lỗi nếu đối soát có bất thường. Bộ sinh ngẫu nhiên có seed cố định; số chuyến của hôm nay phụ thuộc giờ chạy seed (không tạo chuyến trong tương lai).

| Khe | Thẻ | Dùng để demo |
|---|---|---|
| Slot 1 | `VB26000001` Nguyễn Minh Anh, HSSV | quẹt (giảm 50 %), nạp tiền, hồ sơ, đổi PIN |
| Slot 2 | `VB26000002` Trần Quốc Bảo | vé tháng tuyến 32: quẹt tuyến 32 không trừ tiền, tuyến khác thì "Trả bằng số dư" |
| Slot 3 | trống | phát hành thẻ cho hành khách "Lê Thu Hà" đã đăng ký sẵn |
| `demo-10` | `VB26000010`, HSSV, số dư 6.000 đ | tuyến 01/32: đi được kèm cảnh báo số dư thấp; tuyến 86: từ chối vì không đủ số dư |
| `demo-11` | `VB26000011`, bị khóa | từ chối thẻ bị khóa |
| `demo-12` | `VB26000012`, báo mất | máy quẹt từ chối và khóa luôn chip |
| `demo-13` | `VB26000013`, danh sách đen | từ chối thẻ trong danh sách đen |
| `demo-14` | `VB26000014`, hết hạn hôm qua | từ chối thẻ hết hạn |

Các thẻ `demo-04`..`demo-09` (người cao tuổi, người khuyết tật, vé liên tuyến, tuyến 86 theo chặng...) tạo số liệu cho *Báo cáo* và *Chuyến đi*. Mọi thẻ có PIN `123456`.

## Demo nhanh 10 tính năng

Chạy Backend, rồi Desktop, đăng nhập `admin`:

1. **Phát hành & quản lý:** tab *Hành khách và thẻ* → thêm hành khách (có ảnh). Cắm *Thẻ ảo Slot 1* (thẻ trắng) → *Quản trị thẻ* → chọn hành khách, mã thẻ, PIN → *Phát hành và kích hoạt*. Trong *Thẻ đã phát hành*: khóa, báo mất (không cần thẻ), thu hồi; *Cấp lại...* chuyển số dư và vé tháng sang thẻ trắng khác.
2. **PIN:** *Máy bán vé* → *Đổi mã PIN*. Nhập sai 5 lần thì thẻ khóa; mở bằng *Đặt lại PIN, ghi lại hồ sơ* ở *Quản trị thẻ*. Quẹt thẻ không hỏi PIN.
3. **Hồ sơ mã hóa:** *Máy bán vé* → *Hồ sơ hành khách* → *Nhập PIN để xem hồ sơ*, sửa, chọn ảnh, lưu (ghi lên chip và Backend).
4. **Ví:** *Máy bán vé* → nạp tiền (cần PIN, Backend ký). Số dư dưới 20.000 đ có cảnh báo ở máy bán vé và máy quẹt. *Lịch sử giao dịch* xem sau khi nhập PIN.
5. **Quẹt thẻ:** *Máy quẹt trên xe*, chọn tuyến 01 (đồng giá, trừ khi lên) hoặc 86 (theo chặng, trừ khi xuống theo số trạm). Học sinh - sinh viên giảm 50 %, người cao tuổi và người khuyết tật miễn phí. Quên quẹt xuống thì lần lên sau bị thu giá tối đa của tuyến cũ.
6. **Vé tháng:** *Máy bán vé* → chọn một tuyến hoặc liên tuyến; cùng loại và cùng tuyến thì cộng dồn 30 ngày, đổi loại thì tính từ hôm nay và phải xác nhận. Còn hạn thì quẹt không trừ tiền.
7. **Kiểm tra khi quẹt:** thẻ hết hạn, bị khóa, trong danh sách đen, thiếu tiền hoặc vé tháng sai tuyến đều bị từ chối, màn hình vẫn hiện số dư.
8. **Chống gian lận:** mỗi lần quẹt, máy gửi thử thách để thẻ ký RSA; thẻ sao chép hoặc ảnh thẻ bị quay lui (bộ đếm nhỏ hơn số máy đã biết) bị chặn. Máy quẹt online khóa luôn chip của thẻ trong danh sách đen. Giao dịch nào cũng có chữ ký thẻ, Backend đối soát và đánh dấu bất thường (tab *Cảnh báo gian lận*).
9. **Thống kê:** tab *Báo cáo*, *Chuyến đi*, *Nhật ký hệ thống*.
10. **Giao tiếp APDU:** tab *Hàng đợi và APDU* hiện từng lệnh APDU gửi tới thẻ JCardSim.

## Giao thức APDU (CLA = 0x80)

| INS | Lệnh | Điều kiện |
|---|---|---|
| 10 | GET_INFO — 52 byte thông tin công khai | — |
| 11 | GET_PUBLIC_KEY | đã cá nhân hóa |
| 12 | INTERNAL_AUTH — P1=00: ký challenge ‖ cardId ‖ txCounter; P1=01: ký challenge ‖ cardId ‖ txCounter ‖ 01 | đã cá nhân hóa; P1=01 thêm PIN trong phiên |
| 13 | GET_CHALLENGE — cho 1 lệnh issuer | — |
| 20 / 21 / 22 | VERIFY_PIN / CHANGE_PIN / UNBLOCK_PIN | — / PIN / issuer |
| 30 / 31 | READ_PROFILE / UPDATE_PROFILE (AES) | PIN |
| 32 / 33 | READ_PHOTO / WRITE_PHOTO (khối 224 byte, AES) | PIN |
| 40 | TOP_UP | PIN + issuer |
| 41 / 42 | TAP_IN / TAP_OUT | thẻ ACTIVE |
| 43 | BUY_PASS | PIN + issuer |
| 44 | GET_LAST_TX | — |
| 50 / 51 | SET_STATUS / UPDATE_PARAMS | issuer |
| 60 / 61 | PERSONALIZE / ACTIVATE | INSTALLED / PERSONALIZED + issuer |

Lệnh **issuer**: thẻ phát challenge 16 byte; Backend ký `SHA256withRSA(challenge ‖ cardId ‖ INS ‖ payload)` bằng khóa riêng nhà phát hành; thẻ xác minh bằng khóa công khai nạp lúc cá nhân hóa. Challenge dùng một lần.

Mọi lệnh thay đổi số dư trả về bản ghi 40 byte + chữ ký RSA của thẻ:
`cardId(16) counter(4) type(1) amount(4) balanceAfter(4) route(2) station(2) dateTime(6) flags(1)`.

`flags` của TAP_IN / TAP_OUT: bit `0x01` PASS_USED = chính lượt đi này được vé tháng chi trả (không nói gì về chuyến quên quẹt trước đó); bit `0x02` PENALTY = số tiền có cộng phí phạt của chuyến theo chặng bị quên quẹt xuống. Bản ghi BUY_PASS thì `flags` là mã loại vé đã mua (`1` một tuyến, `2` liên tuyến); phía host đọc bằng `TxRecord.purchasedPassType()`, còn `passUsed()` / `penaltyApplied()` luôn `false` với bản ghi mua vé.

Status word riêng: `6A90` không đủ số dư · `6A91` thẻ hết hạn · `6A92` thẻ bị khóa/thu hồi · `6A93` chưa quẹt lên · `6A94` vé tháng sai tuyến · `6A95` vượt hạn mức · `6A96` sai chữ ký issuer · `6A88` thẻ chưa có giao dịch nào · `63Cx` sai PIN còn x lần · `6983` PIN bị khóa.

Quy tắc thẻ:
- TOP_UP và BUY_PASS cần PIN + chữ ký issuer trên challenge vừa lấy (`GET_CHALLENGE`). Dữ liệu BUY_PASS: `passType(1) route(2) newExpiry(4) price(4) dateTime(6) ‖ chữ ký(128)`. Chữ ký sai hoặc thiếu (chỉ gửi phần payload) ⇒ `6A96`; chưa lấy challenge hoặc challenge đã dùng ⇒ `6985`. Mọi lần thử, kể cả thất bại, đều tiêu challenge; thẻ không đổi. Mục đích ký (ví dụ `TRANSFER`) đi theo `IssuerAuthority` truyền vào `BusCardClient.topUp` / `buyPass`.
- INTERNAL_AUTH `P1=01` (`BusCardClient.attestPin`) chỉ trả lời khi PIN đã xác thực trong phiên hiện tại, nếu không ⇒ `6982`. Chọn lại ứng dụng, reset thẻ hoặc nhập sai PIN đều kết thúc phiên. `P1` khác `00`/`01` ⇒ `6A86`. Kiểm tra cả hai dạng bằng `BusCardClient.verifyAuth(...)`.
- GET_LAST_TX trên thẻ chưa có giao dịch trả `6A88`; `BusCardClient.getLastTx()` trả `null`.
- PERSONALIZE / UPDATE_PARAMS từ chối đối tượng ngoài `0..3` bằng `6A80`, không ghi gì lên thẻ.
- Vé tháng cho chuyến theo chặng được xét theo **ngày lên xe**: chuyến lên xe trong ngày cuối của vé và quẹt xuống sau nửa đêm vẫn miễn phí (TAP_OUT), giống như khi quên quẹt xuống.
- Phí phạt: chuyến theo chặng chưa quẹt xuống được xét theo **ngày lên xe của chính chuyến đó**; vé tháng khi ấy phủ tuyến thì không phạt. Tổng phạt + giá vé tràn 32 bit hoặc vượt số dư ⇒ `6A90`. `6A94` chỉ khi vé tháng còn hạn nhưng không phủ tuyến này và số dư đủ trả phần phạt; thiếu tiền phạt ⇒ `6A90`.
- Khóa PIN (sai 5 lần) chỉ gỡ bằng UNBLOCK_PIN; thẻ trở về trạng thái trước khi khóa (PERSONALIZED hoặc ACTIVE, không bao giờ ACTIVE nếu chưa ACTIVATE). SET_STATUS ACTIVE bị từ chối `6985` khi PIN đang bị khóa, kể cả khi Admin đã khóa đè lên; UNBLOCK_PIN giữ nguyên khóa Admin. VERIFY_PIN trên thẻ thu hồi trả `6A92`.
- Ảnh ghi dở (rút thẻ giữa chừng): `BusCardClient.readPhoto()` trả `null`, không bao giờ đệm số 0.

## Ghi chú bảo mật và giới hạn

- Hồ sơ/ảnh mã hóa AES-128-CBC bằng DEK ngẫu nhiên; DEK được bọc bằng `KEK = SHA-256(PIN ‖ salt)[0..16]`. Đổi PIN chỉ bọc lại DEK. Admin đặt lại PIN ⇒ DEK mới, hồ sơ cũ bị xóa và được ghi lại từ bản ghi hành khách ở Backend.
- Khóa riêng RSA của thẻ sinh trên thẻ, không có lệnh xuất. Khóa riêng issuer chỉ nằm ở Backend, mã hóa bằng khóa chủ.
- Thẻ không có đồng hồ: máy đọc gửi ngày giờ trong lệnh; Backend đối soát thời gian, bộ đếm, số dư liền kề và phiếu ký nạp tiền.
- Số dư và bộ đếm ở Backend chỉ thay đổi theo bản ghi có chữ ký thẻ; `/sync` không nhận số dư, bộ đếm hay vé tháng.
- **Quẹt ngoại tuyến** chỉ chấp nhận thẻ mà chính máy đó đã từng xác minh online (khóa công khai, trạng thái, danh sách đen được lưu đệm). Thẻ mới phát hành phải quẹt online ở máy đó một lần.
- Ngoại tuyến, máy quẹt so bộ đếm của chip với bộ đếm Backend mà máy biết lần cuối. Hai bản sao cùng dùng ngoại tuyến trước khi máy biết bộ đếm mới chỉ bị phát hiện khi đồng bộ (409, thẻ vào danh sách đen `FRAUD`).
- RSA-1024 để chữ ký vừa một APDU ngắn; trên thẻ thật nên dùng RSA-2048 + extended APDU hoặc ECDSA P-256.
- JCardSim lưu ảnh thẻ ảo (gồm khóa riêng của thẻ và PIN) **không mã hóa** trong `cards/`: đây là mô phỏng, không bảo vệ được như chip thật. Chép thư mục một khe là "sao chép thẻ"; hệ thống phát hiện qua bộ đếm như trên.
- Nhật ký APDU che PIN, hồ sơ và ảnh; Backend không ghi payload UNBLOCK_PIN vào nhật ký.
