# Luồng hoạt động của applet `BusCardApplet`

Mã nguồn: thư mục [card-applet/src/main/java/com/buscard/applet/](../card-applet/src/main/java/com/buscard/applet/). Phía host gọi applet qua `BusCardClient` trong module `common`; hằng số ở `CardConstants` phải khớp với `AppletConstants`.

| Tệp | Nội dung |
|---|---|
| [BusCardApplet.java](../card-applet/src/main/java/com/buscard/applet/BusCardApplet.java) | Toàn bộ trạng thái thẻ, khởi tạo, xóa phiên khi select/deselect, phân phối APDU, các kiểm tra dùng chung (trạng thái, PIN, hạn thẻ) |
| [AppletConstants.java](../card-applet/src/main/java/com/buscard/applet/AppletConstants.java) | Hằng số: INS, status word, trạng thái thẻ, mã nghiệp vụ, kích thước, bố cục bản ghi và bộ nhớ tạm |
| [IdentityCommands.java](../card-applet/src/main/java/com/buscard/applet/IdentityCommands.java) | `GET_INFO`, `GET_PUBLIC_KEY`, `INTERNAL_AUTH` |
| [IssuerAuth.java](../card-applet/src/main/java/com/buscard/applet/IssuerAuth.java) | `GET_CHALLENGE` và kiểm tra chữ ký Backend cho lệnh cần ủy quyền |
| [LifecycleCommands.java](../card-applet/src/main/java/com/buscard/applet/LifecycleCommands.java) | `PERSONALIZE`, `ACTIVATE`, `SET_STATUS`, `UPDATE_PARAMS` |
| [PinCommands.java](../card-applet/src/main/java/com/buscard/applet/PinCommands.java) | `VERIFY_PIN`, `CHANGE_PIN`, `UNBLOCK_PIN`, bọc/mở khóa dữ liệu (DEK) bằng khóa từ PIN |
| [ProfileCommands.java](../card-applet/src/main/java/com/buscard/applet/ProfileCommands.java) | `READ/UPDATE_PROFILE`, `READ/WRITE_PHOTO` (mã hóa AES) |
| [WalletCommands.java](../card-applet/src/main/java/com/buscard/applet/WalletCommands.java) | `TOP_UP`, `BUY_PASS`, `GET_LAST_TX`, ghi và ký bản ghi giao dịch |
| [TripCommands.java](../card-applet/src/main/java/com/buscard/applet/TripCommands.java) | `TAP_IN`, `TAP_OUT`, kiểm tra vé tháng |
| [Util32.java](../card-applet/src/main/java/com/buscard/applet/Util32.java) | Số học 32-bit không dấu bằng byte/short |

Các lớp `*Commands` không giữ trạng thái: trường dữ liệu nằm hết trong `BusCardApplet` để ảnh thẻ JCardSim đã lưu (`cards/`) vẫn nạp được.

- Java Card 3.0.5 classic: chỉ dùng `byte`/`short`, số tiền 32 bit xử lý bằng `Util32` (mảng 4 byte big-endian).
- Mọi bộ nhớ cấp phát trong constructor (lúc `install`), không cấp phát thêm khi chạy.
- AID: `F0 42 55 53 43 41 52 44 01` ("BUSCARD" + phiên bản 01). `CLA = 0x80`.

## 1. Dữ liệu trên thẻ

### Bộ nhớ bền (EEPROM)

| Nhóm | Trường | Kích thước |
|---|---|---|
| Vòng đời | `state`, `lockReason`, `stateBeforeLock` | 1 byte mỗi trường |
| Định danh | `cardId` | 16 byte |
| | `cardExpiry` (YYYY MM DD) | 4 byte |
| | `category` (0 thường, 1 HSSV, 2 cao tuổi, 3 khuyết tật) | 1 byte |
| Ví | `balance`, `maxBalance` (10.000.000 đ) | 4 byte mỗi trường |
| | `txCounter` (bộ đếm giao dịch, chỉ tăng) | 4 byte |
| Vé tháng | `passType` (0 không, 1 một tuyến, 2 liên tuyến), `passRoute`, `passExpiry` | 1 + 2 + 4 byte |
| Chuyến hiện tại | `onBoard`, `tripRoute`, `tripStation`, `tripTime` | 1 + 2 + 2 + 6 byte |
| Bản ghi cuối | `lastRecord` | 40 byte |
| PIN | `OwnerPIN` (5 lần thử, tối đa 8 ký tự), `pinSalt` | 16 byte salt |
| Mã hóa | `wrappedDek` (DEK đã bọc bằng KEK) | 16 byte |
| | `profileIv` + `profileCt` (hồ sơ ≤ 192 byte) | 16 + 192 byte |
| | `photoIv` + `photoCt` (ảnh ≤ 37 × 224 = 8.288 byte) | 16 + 8.288 byte |
| Khóa | `cardKeyPair` RSA-1024 CRT (sinh trên thẻ), `issuerKey` (khóa công khai nhà phát hành) | |

### Bộ nhớ tạm (RAM, xóa khi deselect)

| Trường | Ý nghĩa |
|---|---|
| `flags[0]` | Đang có thử thách issuer hợp lệ (dùng một lần) |
| `flags[1]` | DEK đã được mở khóa bằng PIN trong phiên |
| `challenge` | 16 byte thử thách issuer |
| `kek`, `dek` | Khóa AES tạm (`TYPE_AES_TRANSIENT_DESELECT`) |
| `scratch` | Vùng đệm 288 byte: digest, khóa/IV, số tiền, dữ liệu mã hóa |

`select()` và `deselect()` đều gọi `clearSession()`: reset PIN đã xác thực, xóa cờ, thử thách, khóa AES và vùng đệm. Gọi tường minh vì ảnh thẻ JCardSim lưu ra đĩa có thể khôi phục mảng transient như mảng thường.

## 2. Máy trạng thái vòng đời

```mermaid
stateDiagram-v2
    [*] --> INSTALLED: install()
    INSTALLED --> PERSONALIZED: PERSONALIZE<br/>(sinh RSA, đặt PIN)
    PERSONALIZED --> ACTIVE: ACTIVATE (issuer ký)
    ACTIVE --> LOCKED: SET_STATUS LOCKED (issuer)<br/>hoặc sai PIN 5 lần
    PERSONALIZED --> LOCKED: sai PIN 5 lần
    LOCKED --> ACTIVE: SET_STATUS ACTIVE (khóa Admin)<br/>UNBLOCK_PIN (khóa PIN)
    LOCKED --> PERSONALIZED: UNBLOCK_PIN<br/>(nếu bị khóa khi chưa kích hoạt)
    ACTIVE --> REVOKED: SET_STATUS REVOKED
    LOCKED --> REVOKED: SET_STATUS REVOKED
    REVOKED --> [*]
```

| Mã | Trạng thái | Cho phép |
|---|---|---|
| 1 | INSTALLED (thẻ trắng) | GET_INFO, PERSONALIZE, GET_CHALLENGE |
| 2 | PERSONALIZED | + PIN, hồ sơ, INTERNAL_AUTH, ACTIVATE, UNBLOCK_PIN, UPDATE_PARAMS |
| 3 | ACTIVE | + nạp tiền, quẹt, mua vé, SET_STATUS |
| 4 | LOCKED | Chỉ đọc công khai, INTERNAL_AUTH, GET_LAST_TX, lệnh issuer (SET_STATUS, UNBLOCK_PIN, UPDATE_PARAMS) |
| 5 | REVOKED | Chỉ GET_INFO, GET_CHALLENGE; lệnh khác bị từ chối (`6A92`, hoặc `6985` với lệnh vòng đời) |

Quy tắc khóa:
- `lockReason`: `0` không khóa, `1` khóa do PIN, `2` khóa do Admin.
- `stateBeforeLock` ghi trạng thái trước khi khóa; mở khóa trả về đúng trạng thái đó, nên thẻ **không bao giờ** thành ACTIVE nếu chưa ACTIVATE.
- Khóa PIN chỉ gỡ bằng UNBLOCK_PIN. SET_STATUS ACTIVE bị từ chối (`6985`) khi PIN đang bị khóa, kể cả khi Admin đã khóa đè lên; UNBLOCK_PIN giữ nguyên khóa Admin.

## 3. Bảng lệnh APDU

| INS | Lệnh | Điều kiện | Dữ liệu vào | Dữ liệu ra |
|---|---|---|---|---|
| 10 | GET_INFO | — | — | 52 byte thông tin công khai |
| 11 | GET_PUBLIC_KEY | ≥ PERSONALIZED | — | `modLen(2) mod expLen(2) exp` |
| 12 | INTERNAL_AUTH | ≥ PERSONALIZED; P1=01 cần PIN | challenge 8..32 byte | chữ ký 128 byte |
| 13 | GET_CHALLENGE | — | — | 16 byte |
| 20 | VERIFY_PIN | PERSONALIZED/ACTIVE | PIN | — |
| 21 | CHANGE_PIN | PIN | PIN mới | — |
| 22 | UNBLOCK_PIN | issuer | `pinLen(1) pin` + chữ ký | — |
| 30 / 31 | READ_PROFILE / UPDATE_PROFILE | PIN | hồ sơ 1..192 byte | hồ sơ đã giải mã |
| 32 / 33 | READ_PHOTO / WRITE_PHOTO | PIN; P1P2 = số khối | khối ≤ 224 byte, bội 16 | khối đã giải mã |
| 40 | TOP_UP | ACTIVE + PIN + issuer | `amount(4) dateTime(6)` + chữ ký | bản ghi + chữ ký |
| 41 | TAP_IN | ACTIVE | `route(2) station(2) dateTime(6) fare(4) penalty(4) mode(1)` | bản ghi + chữ ký |
| 42 | TAP_OUT | ACTIVE, đang trên xe | `route(2) station(2) dateTime(6) fare(4)` | bản ghi + chữ ký |
| 43 | BUY_PASS | ACTIVE + PIN + issuer | `passType(1) route(2) newExpiry(4) price(4) dateTime(6)` + chữ ký | bản ghi + chữ ký |
| 44 | GET_LAST_TX | ≥ PERSONALIZED | — | bản ghi cuối + chữ ký |
| 50 | SET_STATUS | ACTIVE/LOCKED + issuer | `newState(1)` + chữ ký | — |
| 51 | UPDATE_PARAMS | ≥ PERSONALIZED + issuer | `category(1) cardExpiry(4)` + chữ ký | — |
| 60 | PERSONALIZE | INSTALLED | xem mục 4 | khóa công khai thẻ |
| 61 | ACTIVATE | PERSONALIZED + issuer | chỉ chữ ký | — |

`dateTime` = `YYYY(2) MM(1) DD(1) HH(1) mm(1)`. **Thẻ không có đồng hồ**: máy đọc gửi thời gian trong lệnh, Backend đối soát thời gian khi nhận bản ghi.

Cấu trúc GET_INFO (52 byte):

```
state(1) lockReason(1) cardId(16) cardExpiry(4) category(1) balance(4)
passType(1) passRoute(2) passExpiry(4) onBoard(1) tripRoute(2) tripStation(2)
tripTime(6) txCounter(4) pinTries(1) photoLen(2)
```

## 4. Luồng phát hành thẻ

```mermaid
sequenceDiagram
    autonumber
    participant A as Desktop (Admin)
    participant C as Thẻ (applet)
    participant B as Backend

    A->>B: GET /api/issuer/public-key
    B-->>A: khóa công khai issuer
    A->>C: PERSONALIZE cardId, expiry, category, issuerKey, PIN
    Note over C: Kiểm tra toàn bộ dữ liệu trước khi ghi<br/>Đặt PIN, sinh salt + DEK ngẫu nhiên, bọc DEK<br/>genKeyPair() RSA-1024, balance = 0, txCounter = 0
    C-->>A: khóa công khai của thẻ (state = PERSONALIZED)
    A->>B: POST /api/cards {cardId, publicKey, ...}
    Note over B: Trùng cardId hoặc trùng khóa công khai: 409
    A->>C: GET_CHALLENGE
    C-->>A: challenge 16 byte
    A->>B: POST /api/issuer/sign (ACTIVATE)
    B-->>A: chữ ký issuer
    A->>C: ACTIVATE + chữ ký
    Note over C: state = ACTIVE
    A->>B: PUT /api/cards/{id}/sync
    A->>C: VERIFY_PIN, UPDATE_PROFILE, WRITE_PHOTO (khối 0..n)
    Note over C: Hồ sơ, ảnh mã hóa AES bằng DEK
```

Dữ liệu PERSONALIZE: `cardId(16) cardExpiry(4) category(1) issuerModulus(128) issuerExpLen(1) issuerExp pinLen(1) pin`. Đối tượng ngoài `0..3` ⇒ `6A80`, thẻ không đổi.

Nếu rút thẻ giữa chừng, Desktop lưu "phiếu phát hành dở" và lần sau tiếp tục từ bước còn thiếu (thẻ đã PERSONALIZED thì bỏ qua bước 3–5).

## 5. Lệnh do nhà phát hành ký (issuer)

Áp dụng cho ACTIVATE, SET_STATUS, UPDATE_PARAMS, UNBLOCK_PIN, TOP_UP, BUY_PASS.

```mermaid
sequenceDiagram
    participant H as Desktop
    participant C as Thẻ
    participant B as Backend
    H->>C: GET_CHALLENGE
    Note over C: rng → challenge(16), flags[0] = true
    C-->>H: challenge
    H->>B: POST /api/issuer/sign {cardId, ins, challenge, payload}
    Note over B: Kiểm tra quyền, trạng thái thẻ, số tiền, giá vé...<br/>Ký SHA256withRSA(challenge ‖ cardId ‖ INS ‖ payload)
    B-->>H: chữ ký 128 byte
    H->>C: INS: payload ‖ chữ ký
    Note over C: flags[0] = false (tiêu thử thách)<br/>verify bằng issuerKey
    alt chữ ký đúng
        C-->>H: 9000 / bản ghi
    else sai hoặc thiếu chữ ký
        C-->>H: 6A96, thẻ không đổi
    end
```

- Chưa lấy thử thách hoặc thử thách đã dùng ⇒ `6985`.
- Mọi lần thử, kể cả thất bại, đều tiêu thử thách: không thể phát lại chữ ký cũ.
- Chữ ký gắn với `cardId` và `INS` nên không dùng được cho thẻ khác hoặc lệnh khác.
- Gửi payload không kèm chữ ký (TOP_UP, BUY_PASS) ⇒ `6A96` chứ không phải lỗi độ dài.

## 6. PIN và khóa dữ liệu

```mermaid
flowchart TD
    V[VERIFY_PIN] --> S{state?}
    S -- LOCKED do PIN --> E1[6983]
    S -- LOCKED do Admin / REVOKED --> E2[6A92]
    S -- PERSONALIZED / ACTIVE --> T{còn lượt thử?}
    T -- 0 --> E1
    T -- còn --> K{pin.check đúng?}
    K -- sai, còn x lượt --> E3[63Cx]
    K -- sai, hết lượt --> L[state = LOCKED, lockReason = PIN<br/>stateBeforeLock = state] --> E1
    K -- đúng --> D[KEK = SHA-256 PIN ‖ salt 0..16<br/>DEK = AES-ECB-decrypt KEK, wrappedDek<br/>flags 1 = true]
```

| Lệnh | Hành động trên khóa |
|---|---|
| VERIFY_PIN đúng | Mở DEK vào RAM cho phiên hiện tại |
| CHANGE_PIN | Cần PIN; đặt PIN mới, salt mới, **bọc lại cùng DEK** ⇒ hồ sơ vẫn đọc được |
| UNBLOCK_PIN (issuer) | PIN mới, salt mới, **DEK mới**; hồ sơ và ảnh cũ bị xóa (`profileLen = photoLen = 0`), host ghi lại từ Backend; gỡ khóa PIN |
| PERSONALIZE | Như UNBLOCK_PIN, lần đầu |

Các bước đổi PIN/DEK nằm trong một giao dịch nguyên tử của Java Card.

## 7. Hồ sơ và ảnh mã hóa

- **UPDATE_PROFILE:** sinh IV ngẫu nhiên, đệm 0 đến bội 16, mã hóa AES-128-CBC bằng DEK, ghi `profileIv`, `profileCt`, `profileLen` trong một giao dịch.
- **READ_PROFILE:** giải mã, trả đúng `profileLen` byte, xóa bản rõ trong vùng đệm.
- **WRITE_PHOTO:** ghi tuần tự theo khối 224 byte; khối 0 sinh `photoIv` mới và đặt lại `photoLen = 0`; khối `i` phải bắt đầu đúng tại `photoLen` hiện tại. IV của từng khối = `photoIv` XOR chỉ số khối ở 2 byte cuối.
- **READ_PHOTO:** khối vượt `photoLen` ⇒ `6A83`. Ảnh ghi dở (rút thẻ giữa chừng) thì `BusCardClient.readPhoto()` trả `null`.

## 8. Bản ghi giao dịch có chữ ký

Mọi lệnh đổi số dư (TOP_UP, TAP_IN, TAP_OUT, BUY_PASS) gọi `recordTx()` **trong cùng giao dịch** với việc đổi số dư, rồi `sendLastRecord()` ký và trả về:

```
cardId(16) counter(4) type(1) amount(4) balanceAfter(4) route(2) station(2) dateTime(6) flags(1)   = 40 byte
‖ RSA-SHA256(40 byte trên) bằng khóa riêng của thẻ                                             = 128 byte
```

| `type` | Giao dịch | `flags` |
|---|---|---|
| 1 | TOP_UP | 0 |
| 2 | TAP_IN | `0x01` PASS_USED (lượt này dùng vé tháng), `0x02` PENALTY (có thu phạt chuyến trước) |
| 3 | TAP_OUT | `0x01` PASS_USED |
| 4 | BUY_PASS | Mã loại vé đã mua (1 một tuyến, 2 liên tuyến) |

`txCounter` tăng 1 ở mỗi bản ghi. **GET_LAST_TX** gửi lại bản ghi cuối (thẻ chưa có giao dịch ⇒ `6A88`): Desktop dùng để khôi phục bản ghi thẻ đã ghi nhưng chưa kịp gửi lên Backend (ứng dụng chết, mất mạng).

## 9. Luồng quẹt thẻ (máy quẹt trên xe)

### 9.1. Toàn cảnh một lần quẹt

```mermaid
sequenceDiagram
    autonumber
    participant T as Máy quẹt (TerminalService)
    participant C as Thẻ
    participant B as Backend / bộ đệm ngoại tuyến

    T->>C: GET_INFO
    C-->>T: state, balance, vé tháng, chuyến hiện tại, txCounter
    T->>B: GET /api/cards/{id} (ngoại tuyến: đọc bộ đệm)
    T->>C: GET_PUBLIC_KEY
    Note over T: So với khóa đã đăng ký ở Backend
    T->>C: INTERNAL_AUTH P1=00 (challenge ngẫu nhiên)
    C-->>T: ký challenge ‖ cardId ‖ txCounter
    Note over T: Xác minh chữ ký bằng khóa đã đăng ký<br/>txCounter ≥ bộ đếm đã biết? danh sách đen? trạng thái?
    T->>C: TAP_IN / TAP_OUT (giá do máy tính theo tuyến, đối tượng)
    Note over C: Kiểm tra lại trên chip, trừ tiền nguyên tử
    C-->>T: bản ghi + chữ ký thẻ
    T->>B: POST /api/transactions (ngoại tuyến: xếp hàng đợi)
    Note over T: Hiển thị kết quả và số dư còn lại
```

Không có bước PIN: quẹt thẻ cần nhanh. Thẻ giả không có khóa riêng nên không ký được; ảnh thẻ sao chép có khóa thật nhưng bị lộ qua `txCounter` nhỏ hơn bộ đếm Backend (bộ đếm nằm trong dữ liệu được ký nên không sửa được).

### 9.2. TAP_IN trên chip

Máy gửi `fare` (đã giảm theo đối tượng) và `penalty` (giá trần của tuyến cũ, nếu thẻ đang có chuyến theo chặng chưa đóng).

```mermaid
flowchart TD
    A[TAP_IN] --> B{state = ACTIVE?}
    B -- LOCKED/REVOKED --> X1[6A92]
    B -- khác --> X0[6985]
    B -- có --> C{mode hợp lệ?}
    C -- không --> X2[6A80]
    C -- có --> D{ngày ≤ cardExpiry?}
    D -- không --> X3[6A91]
    D -- có --> E{onBoard và vé tháng KHÔNG phủ<br/>tuyến cũ vào ngày lên chuyến cũ?}
    E -- có --> F[phạt = penalty, cờ PENALTY]
    E -- không --> G[phạt = 0]
    F --> H{vé tháng phủ tuyến này hôm nay?}
    G --> H
    H -- có --> I[cờ PASS_USED<br/>cần = phạt]
    H -- không --> J[cần = phạt + fare]
    I --> K{balance ≥ cần?}
    J --> K
    K -- không --> W{vé còn hạn nhưng sai tuyến<br/>và đủ tiền trả phạt?}
    W -- có --> X4[6A94 vé tháng sai tuyến]
    W -- không --> X5[6A90 không đủ số dư]
    K -- có --> M{tuyến đồng giá và không có vé?}
    M -- có --> N[trừ = phạt + fare]
    M -- không --> O[trừ = phạt<br/>tuyến theo chặng: fare chỉ là số dư tối thiểu]
    N --> P
    O --> P[BEGIN TRANSACTION<br/>balance -= trừ<br/>onBoard = 1 nếu theo chặng, 0 nếu đồng giá<br/>ghi tripRoute, tripStation, tripTime<br/>recordTx TAP_IN<br/>COMMIT]
    P --> Q[trả bản ghi + chữ ký]
```

### 9.3. TAP_OUT trên chip

```mermaid
flowchart TD
    A[TAP_OUT] --> B{ACTIVE?}
    B -- không --> X1[6A92 / 6985]
    B -- có --> C{onBoard = 1 và route = tripRoute?}
    C -- không --> X2[6A93 chưa quẹt lên]
    C -- có --> D{vé tháng phủ tripRoute<br/>vào NGÀY LÊN XE?}
    D -- có --> E[trừ = 0, cờ PASS_USED]
    D -- không --> F[trừ = fare do máy tính<br/>giá mở cửa + số trạm × giá/trạm, tối đa giá trần]
    E --> G{balance ≥ trừ?}
    F --> G
    G -- không --> X3[6A90]
    G -- có --> H[BEGIN TRANSACTION<br/>balance -= trừ, onBoard = 0<br/>recordTx TAP_OUT<br/>COMMIT]
    H --> I[trả bản ghi + chữ ký]
```

TAP_OUT không kiểm tra hạn thẻ: thẻ hết hạn vẫn đóng được chuyến đang đi.

### 9.4. Phía máy quẹt kiểm tra thêm

Trước khi gửi lệnh tới chip, `TerminalService` và `CardVerifier` từ chối khi:
- Thẻ trắng hoặc không ACTIVE; thẻ hết hạn (khi lên xe).
- Khóa công khai thẻ khác khóa đã đăng ký, hoặc chữ ký INTERNAL_AUTH sai ⇒ thẻ giả/sao chép.
- `txCounter` của chip nhỏ hơn bộ đếm Backend (hoặc bộ đếm cao nhất máy đã thấy khi ngoại tuyến) ⇒ thẻ sao chép/quay lui.
- Thẻ trong danh sách đen ⇒ máy online xin issuer ký SET_STATUS LOCKED và khóa luôn chip.
- Vé tháng một tuyến còn hạn nhưng khác tuyến ⇒ không gửi gì tới chip, hỏi hành khách có "Trả bằng số dư" không.
- Ngoại tuyến mà máy chưa từng xác minh thẻ này, hoặc chưa từng tải danh sách đen.

Sau khi nhận bản ghi, máy kiểm tra chữ ký bằng khóa đã đăng ký và nội dung khớp lệnh vừa gửi (`cardId`, `counter = txCounter + 1`, loại, tuyến, trạm) rồi mới chấp nhận; nếu không khớp thì báo "Phát hiện gian lận".

## 10. Nạp tiền và mua vé tháng (máy bán vé)

```mermaid
sequenceDiagram
    autonumber
    participant K as Máy bán vé
    participant C as Thẻ
    participant B as Backend
    K->>C: VERIFY_PIN
    Note over C: Mở DEK, phiên PIN hợp lệ
    K->>C: GET_CHALLENGE
    K->>B: POST /api/issuer/sign {ins: TOP_UP | BUY_PASS, payload}
    Note over B: TOP_UP: 1.000–5.000.000 đ, thẻ ACTIVE, không trong danh sách đen<br/>BUY_PASS: đúng giá theo đối tượng, đúng hạn mới<br/>Lưu phiếu để đối soát bản ghi sau này
    B-->>K: chữ ký issuer
    K->>C: TOP_UP / BUY_PASS ‖ chữ ký
    Note over C: requireActive, requirePin, verifyIssuer<br/>kiểm tra hạn thẻ, hạn mức / số dư<br/>BEGIN TRANSACTION … COMMIT
    C-->>K: bản ghi + chữ ký thẻ
    K->>B: POST /api/transactions
    Note over B: Đối chiếu phiếu, bộ đếm, số dư liền kề
```

Kiểm tra trên chip:
- **TOP_UP:** số tiền khác 0 (`6A80`); `balance + amount` không tràn và ≤ 10.000.000 (`6A95`); ngày trong lệnh ≤ `cardExpiry` (`6A91`).
- **BUY_PASS:** `passType` là 1 hoặc 2; `newExpiry` phải sau ngày trong lệnh; `balance ≥ price` (`6A90`). Ghi `passType`, `passRoute`, `passExpiry` cùng lúc với trừ tiền.

## 11. INTERNAL_AUTH và phiên chủ thẻ

| P1 | Điều kiện | Dữ liệu được ký | Dùng cho |
|---|---|---|---|
| `00` | ≥ PERSONALIZED | `challenge ‖ cardId ‖ txCounter` | Máy quẹt xác thực thẻ thật |
| `01` | + PIN đã xác thực trong phiên (nếu không: `6982`) | `challenge ‖ cardId ‖ txCounter ‖ 01` | Máy bán vé chứng minh với Backend rằng chủ thẻ đã nhập PIN |
| khác | | | `6A86` |

Luồng phiên chủ thẻ: máy bán vé lấy `GET /api/cards/{id}/challenge` (16 byte, dùng một lần, hạn 2 phút) → thẻ ký `INTERNAL_AUTH P1=01` → `POST /api/cards/{id}/holder-session` → token 10 phút, gửi trong header `X-Card-Session` khi đọc/sửa hồ sơ, xem lịch sử.

## 12. Tính nguyên tử và an toàn khi rút thẻ

- Kiểm tra toàn bộ điều kiện **trước** khi ghi; lệnh bị từ chối không đổi gì trên thẻ.
- Mọi thay đổi nhiều trường (số dư + bộ đếm + bản ghi, trạng thái + lý do khóa, PIN + salt + DEK, bản mã + độ dài) nằm giữa `JCSystem.beginTransaction()` và `commitTransaction()`. Mất điện giữa chừng ⇒ Java Card khôi phục về trước giao dịch.
- Thẻ ghi xong nhưng host chưa nhận được phản hồi ⇒ host đọc lại bằng `GET_LAST_TX` ở lần tiếp xúc sau.

## 13. Status word

| SW | Ý nghĩa |
|---|---|
| `9000` | Thành công |
| `6A90` | Không đủ số dư |
| `6A91` | Thẻ hết hạn |
| `6A92` | Thẻ bị khóa (Admin) hoặc thu hồi |
| `6A93` | Chưa quẹt lên (hoặc khác tuyến đang đi) |
| `6A94` | Vé tháng sai tuyến |
| `6A95` | Vượt hạn mức số dư |
| `6A96` | Sai hoặc thiếu chữ ký issuer |
| `6A88` | Thẻ chưa có giao dịch nào (GET_LAST_TX) |
| `63Cx` | Sai PIN, còn x lần |
| `6983` | PIN bị khóa |
| `6982` | Chưa xác thực PIN |
| `6985` | Sai trạng thái / chưa lấy thử thách |
| `6A80` | Dữ liệu sai (đối tượng, loại vé, số tiền 0, độ dài PIN...) |
| `6A83` | Khối ảnh không tồn tại |
| `6A86` | P1/P2 sai |
| `6700` | Độ dài sai |
| `6E00` / `6D00` | CLA / INS không hỗ trợ |

## 14. Giới hạn đã biết

- RSA-1024 để chữ ký vừa một APDU ngắn; thẻ thật nên dùng RSA-2048 + extended APDU hoặc ECDSA P-256.
- JCardSim lưu ảnh thẻ (gồm khóa riêng, PIN) **không mã hóa** trong `cards/`. Chép thư mục một khe là "sao chép thẻ"; hệ thống phát hiện qua bộ đếm.
- `passValidOn` chỉ so ngày hết hạn, không so ngày mua vé (lỗi thấp N7-1 trong [HANDOFF.md](HANDOFF.md)).
