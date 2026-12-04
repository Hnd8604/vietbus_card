# Trả lời 4 yêu cầu tối thiểu

Tài liệu chuẩn bị trả lời giảng viên về 4 yêu cầu tối thiểu của đề tài. Mỗi mục gồm: câu trả lời ngắn, chi tiết cách làm, vị trí trong mã nguồn, cách demo và câu hỏi có thể gặp.

| # | Yêu cầu | Trạng thái |
|---|---|---|
| 1 | Lên được giao diện cho phần mềm trên máy tính | Đã làm: ứng dụng Desktop Swing, 3 vai trò, 11 màn hình |
| 2 | Ý tưởng chung, mô tả rõ ràng, chi tiết các chức năng | Đã làm: 10 chức năng, tài liệu [CHUC-NANG.md](CHUC-NANG.md) |
| 3 | Tạo, thay đổi, kiểm tra mã PIN, giới hạn số lần nhập sai | Đã làm trên chip: `OwnerPIN`, sai 5 lần thì khóa thẻ |
| 4 | Triển khai lưu thông tin lên thẻ | Đã làm: hồ sơ + ảnh mã hóa AES trên chip, khóa sinh từ PIN |

Mục 5 ở cuối tài liệu giải thích phần code: APDU, cấu trúc applet, đi từng hàm quan trọng, câu hỏi về code.

---

## 1. Giao diện phần mềm trên máy tính

### Trả lời ngắn

Nhóm làm ứng dụng Desktop bằng **Java Swing + FlatLaf**. Ứng dụng mô phỏng 3 loại thiết bị: **máy quản trị (Admin)**, **máy bán vé (Kiosk)** và **máy quẹt trên xe (Terminal)**. Thẻ là **JCardSim** (trình mô phỏng Java Card) chạy applet thật, Desktop gửi lệnh tới thẻ bằng **APDU** giống như đầu đọc thẻ thật.

### Bố cục màn hình

- **Thanh khe thẻ** (trên cùng): chọn khe thẻ ảo, nút *Cắm thẻ*, *Rút thẻ*, *Reset*; góc phải hiện mã thẻ, trạng thái, số dư và **"PIN còn x/5 lần"**.
- **Thanh menu trái**: các tab theo vai trò đăng nhập.
- **Hình thẻ** (`SmartCardVisualPanel`): vẽ thẻ VIETBUS PASS với trạng thái, số dư, mã thẻ, dòng "HỒ SƠ ĐANG MÃ HÓA AES".
- **Thanh trạng thái** (dưới cùng): kết nối Backend, số giao dịch chờ đồng bộ, nút *Đồng bộ ngay*, *Đăng xuất*.

### Các màn hình theo vai trò

| Vai trò (tài khoản) | Màn hình |
|---|---|
| **ADMIN** (`admin`) | Quản trị thẻ, Hành khách và thẻ, Danh sách đen, Báo cáo, Chuyến đi, Nhật ký hệ thống, Cảnh báo gian lận, Tuyến và giá, và cả Máy bán vé, Máy quẹt |
| **KIOSK** (`kiosk`) | Máy bán vé: nạp tiền, mua vé tháng, **đổi PIN**, **hồ sơ hành khách** (nhập PIN để xem/sửa), lịch sử giao dịch |
| **TERMINAL** (`terminal`) | Máy quẹt trên xe: quẹt lên/xuống, hiện kết quả và số dư còn lại |
| Mọi vai trò | Hàng đợi và APDU: xem từng lệnh APDU gửi tới thẻ (PIN, hồ sơ được che) |

Ảnh chụp: [Đăng nhập](screenshots/real/01-dang-nhap.png) · [Quản trị thẻ](screenshots/real/02-quan-tri-the.png) · [Hành khách](screenshots/real/03-hanh-khach.png) · [Máy bán vé](screenshots/real/10-may-ban-ve.png) · [Hồ sơ](screenshots/real/11-ho-so.png) · [Máy quẹt](screenshots/real/13-may-quet-san-sang.png) · [Hàng đợi và APDU](screenshots/real/18-hang-doi-va-apdu.png)

### Mã nguồn

- Giao diện: [desktop/src/main/java/com/buscard/desktop/ui/](../desktop/src/main/java/com/buscard/desktop/ui/) (`KioskPanel`, `AdminCardPanel`, `TerminalPanel`, `CardSlotPanel`...).
- Nghiệp vụ tách riêng, không phụ thuộc Swing để viết test: [desktop/src/main/java/com/buscard/desktop/service/](../desktop/src/main/java/com/buscard/desktop/service/) (`KioskService`, `AdminService`, `TerminalService`).

### Demo

```bash
./run-backend.sh      # cửa sổ 1
./run-desktop.sh      # cửa sổ 2, đăng nhập admin / admin123
```

### Câu hỏi có thể gặp

- **Sao không làm giao diện web?** Đề yêu cầu phần mềm trên máy tính mô phỏng máy bán vé và máy quẹt. Desktop gọi trực tiếp JCardSim trong cùng tiến trình, giống máy thật có đầu đọc thẻ gắn vào.
- **Desktop nói chuyện với thẻ thế nào?** Qua lớp `BusCardClient` (module `common`): mỗi thao tác là một lệnh APDU `CLA=0x80`, thẻ trả dữ liệu và status word (`9000` thành công, `63Cx` sai PIN...).
- **Không có thẻ thật thì sao?** Mỗi khe thẻ ảo là một thẻ JCardSim, trạng thái thẻ được lưu ra đĩa giữa các lần chạy. Nếu có đầu đọc thật, chỉ cần thay lớp truyền APDU (`ApduTransport`).

---

## 2. Ý tưởng chung và mô tả chức năng

### Bài toán

Thẻ xe buýt điện tử thay vé giấy: hành khách quẹt thẻ lên xe thật nhanh, không cần mạng; tiền nằm trong ví trên chip; thẻ chống làm giả, sao chép; nhà vận hành có số liệu chuyến đi và doanh thu.

### Kiến trúc 3 phần

```mermaid
flowchart LR
    C["Thẻ thông minh<br/>(applet Java Card trên JCardSim)"] <-- APDU --> D["Ứng dụng Desktop<br/>Admin / Máy bán vé / Máy quẹt"]
    D <-- REST/JSON --> B["Backend Spring Boot<br/>CSDL H2 / PostgreSQL"]
```

| Thành phần | Vai trò |
|---|---|
| **Thẻ** (`card-applet`) | Lưu dữ liệu cốt lõi: trạng thái, số dư, vé tháng, chuyến đang đi, PIN, hồ sơ mã hóa, khóa RSA. Tự kiểm tra và trừ tiền nguyên tử. |
| **Desktop** (`desktop`) | Giao diện người dùng, gửi APDU tới thẻ, tính giá vé, gửi bản ghi giao dịch lên Backend. Máy quẹt chạy được khi mất mạng. |
| **Backend** (`backend`) | Quản lý hành khách, thẻ, danh sách đen; ký các lệnh nhạy cảm (nạp tiền, mua vé); đối soát giao dịch có chữ ký; báo cáo. |

### 10 chức năng

| # | Chức năng | Tóm tắt |
|---|---|---|
| 1 | Phát hành và quản lý thẻ | Đăng ký hành khách, phát hành, kích hoạt, khóa, cấp lại, thu hồi; danh sách đen |
| 2 | Xác thực PIN | Đổi PIN, sai 5 lần khóa thẻ; chỉ hỏi PIN khi thao tác nhạy cảm, quẹt xe không cần PIN |
| 3 | Thông tin hành khách | Họ tên, ngày sinh, SĐT, ảnh, đối tượng ưu tiên, mã hóa AES bằng khóa từ PIN |
| 4 | Ví trả trước | Nạp tiền, xem số dư, lịch sử; cộng/trừ nguyên tử trên chip; cảnh báo số dư thấp |
| 5 | Quẹt lên/xuống | Tuyến đồng giá trừ khi lên; tuyến theo chặng trừ khi xuống theo số trạm; giảm giá theo đối tượng |
| 6 | Vé tháng | Mua/gia hạn một tuyến hoặc liên tuyến bằng số dư; còn hạn thì quẹt không trừ tiền |
| 7 | Kiểm tra khi quẹt | Từ chối thẻ hết hạn, bị khóa, trong danh sách đen, thiếu tiền, vé sai tuyến |
| 8 | Chống gian lận | Thẻ tự sinh RSA, ký thử thách mỗi lần quẹt, mọi giao dịch có chữ ký thẻ |
| 9 | Thống kê | Lượt khách, doanh thu theo tuyến/ngày; nhật ký hệ thống |
| 10 | Giao tiếp APDU | Desktop mô phỏng máy bán vé, máy quẹt, nói chuyện với JCardSim qua APDU |

Mô tả chi tiết từng chức năng, thao tác trên giao diện: [CHUC-NANG.md](CHUC-NANG.md). Luồng lệnh trên thẻ: [LUONG-APPLET.md](LUONG-APPLET.md).

### Câu hỏi có thể gặp

- **Cái gì lưu trên thẻ, cái gì lưu ở Backend?** Thẻ chỉ giữ thứ cần cho lần quẹt tiếp theo (số dư, vé tháng, chuyến đang đi, bản ghi cuối) và hồ sơ cá nhân mã hóa. Lịch sử chi tiết, báo cáo lưu ở Backend vì bộ nhớ thẻ rất nhỏ.
- **Sao quẹt xe không hỏi PIN?** Để nhanh (dưới 1 giây). Thay vào đó máy quẹt xác thực thẻ thật bằng chữ ký RSA, và lệnh trừ tiền chỉ trừ theo giá vé.

---

## 3. Mã PIN: tạo, thay đổi, kiểm tra, giới hạn số lần sai

### Trả lời ngắn

PIN được **lưu và kiểm tra trên chip** bằng lớp chuẩn `javacard.framework.OwnerPIN` (5 lần thử, 4–8 chữ số). Không có lệnh nào đọc PIN ra khỏi thẻ. Sai **5 lần liên tiếp** thì thẻ tự chuyển sang trạng thái **LOCKED**, chỉ Admin mở được bằng lệnh có chữ ký của nhà phát hành.

### Thông số

| Thông số | Giá trị | Ở đâu |
|---|---|---|
| Độ dài | 4–8 chữ số | `PIN_MIN = 4`, `PIN_MAX = 8` trong [AppletConstants.java](../card-applet/src/main/java/com/buscard/applet/AppletConstants.java); Desktop kiểm tra `\d{4,8}` trong `Inputs.pin()` |
| Số lần thử | 5 | `PIN_TRY_LIMIT = 5`, `new OwnerPIN(PIN_TRY_LIMIT, PIN_MAX)` trong [BusCardApplet.java](../card-applet/src/main/java/com/buscard/applet/BusCardApplet.java) |
| Bộ đếm lần sai | Lưu trong EEPROM | Rút thẻ, tắt máy không làm mất số lần sai |

### Các lệnh APDU về PIN

Mã nguồn: [PinCommands.java](../card-applet/src/main/java/com/buscard/applet/PinCommands.java).

| INS | Lệnh | Ai dùng | Điều kiện |
|---|---|---|---|
| `60` | PERSONALIZE (**tạo PIN**) | Admin, lúc phát hành thẻ trắng | Thẻ đang INSTALLED |
| `20` | VERIFY_PIN (**kiểm tra PIN**) | Máy bán vé | Thẻ PERSONALIZED hoặc ACTIVE |
| `21` | CHANGE_PIN (**đổi PIN**) | Máy bán vé | Đã nhập đúng PIN trong phiên |
| `22` | UNBLOCK_PIN (**mở khóa, đặt PIN mới**) | Admin | Có chữ ký của Backend (nhà phát hành) |

Ví dụ APDU kiểm tra PIN `1234`:

```
Gửi:   80 20 00 00 04 31 32 33 34 00     (CLA INS P1 P2 Lc "1234" Le)
Nhận:  90 00   PIN đúng
       63 C4   sai, còn 4 lần
       69 83   PIN đã bị khóa
```

### 3.1. Tạo PIN

- Admin vào *Quản trị thẻ*, cắm thẻ trắng, chọn hành khách, nhập **"Mã PIN ban đầu"**, bấm *Phát hành và kích hoạt*.
- Desktop gửi PERSONALIZE kèm PIN. Thẻ: đặt PIN vào `OwnerPIN`, sinh `salt` 16 byte ngẫu nhiên, sinh khóa dữ liệu DEK ngẫu nhiên và bọc DEK bằng khóa sinh từ PIN (xem mục 4), sinh cặp khóa RSA.
- Hành khách nhận thẻ rồi đổi PIN riêng tại máy bán vé.

### 3.2. Kiểm tra PIN (VERIFY_PIN)

```mermaid
flowchart TD
    V[VERIFY_PIN] --> S{Trạng thái thẻ?}
    S -- LOCKED do PIN --> E1["6983: PIN đã bị khóa"]
    S -- LOCKED do Admin / REVOKED --> E2["6A92: thẻ bị khóa"]
    S -- PERSONALIZED / ACTIVE --> T{Còn lượt thử?}
    T -- 0 --> E1
    T -- còn --> K{"OwnerPIN.check() đúng?"}
    K -- "sai, còn x lượt" --> E3["63Cx: sai, còn x lần"]
    K -- "sai lần thứ 5" --> L["state = LOCKED<br/>lockReason = PIN"] --> E1
    K -- đúng --> D["Bộ đếm về 5<br/>Mở khóa dữ liệu DEK cho phiên"]
```

- PIN sai độ dài (ngắn hơn 4, dài hơn 8) bị thẻ từ chối ngay (`63Cx`), không mở phiên. Trên giao diện, Desktop chặn trước bằng kiểm tra "4-8 chữ số" nên lệnh sai độ dài không tới được thẻ.
- Nhập đúng thì bộ đếm trở lại 5/5.
- **Phiên PIN** chỉ kéo dài tới khi rút thẻ hoặc chọn lại applet: `select()`/`deselect()` gọi `clearSession()` xóa cờ đã xác thực và khóa AES trong RAM. Nhập sai một lần cũng kết thúc phiên đang mở.
- Các lệnh nhạy cảm (đọc/sửa hồ sơ, đọc/ghi ảnh, nạp tiền, mua vé tháng, đổi PIN) đều gọi `requirePin()`; chưa nhập PIN thì thẻ trả `6982`.
- **Quẹt lên/xuống xe (TAP_IN/TAP_OUT) không gọi `requirePin()`**, nên vẫn chạy khi chưa nhập PIN, kể cả khi đã sai 4 lần.

### 3.3. Đổi PIN (CHANGE_PIN)

Trên giao diện: *Máy bán vé → Đổi mã PIN*: nhập PIN hiện tại → PIN mới (4–8 chữ số) → nhập lại PIN mới. Desktop kiểm tra hai lần nhập giống nhau, rồi gửi VERIFY_PIN (PIN cũ) và CHANGE_PIN (PIN mới).

Trên thẻ, trong **một giao dịch nguyên tử** (`JCSystem.beginTransaction()` … `commitTransaction()`):
1. Cập nhật `OwnerPIN` bằng PIN mới.
2. Sinh `salt` mới.
3. Bọc lại **cùng DEK cũ** bằng khóa sinh từ PIN mới.

Vì DEK không đổi nên hồ sơ, ảnh đã mã hóa vẫn đọc được bằng PIN mới mà không phải mã hóa lại. Mất điện giữa chừng thì thẻ quay về PIN cũ, không bao giờ ở trạng thái nửa vời.

### 3.4. Giới hạn 5 lần sai và mở khóa

1. Mỗi lần sai, giao diện báo **"Sai mã PIN, còn x lần thử"**, thanh trên cùng hiện **"PIN còn x/5 lần"**.
2. Lần sai thứ 5: thẻ ghi `state = LOCKED`, `lockReason = PIN`, `stateBeforeLock = trạng thái cũ` (trong một giao dịch nguyên tử) và trả `6983`. Giao diện báo **"Mã PIN đã bị khóa (sai quá 5 lần)"**; Desktop báo ngay trạng thái lên Backend.
3. Thẻ LOCKED bị từ chối mọi thao tác: nạp tiền, mua vé, **cả quẹt xe**.
4. Mở khóa: Admin cắm thẻ, bấm **"Đặt lại PIN, ghi lại hồ sơ"**. Desktop xin Backend ký lệnh UNBLOCK_PIN trên thử thách ngẫu nhiên của thẻ. Thẻ kiểm tra chữ ký rồi đặt PIN mới, salt mới, **DEK mới**, và trở về đúng trạng thái trước khi khóa.
5. Vì không có PIN cũ thì không mở được DEK cũ, hồ sơ và ảnh cũ trên chip bị xóa; Desktop ghi lại từ dữ liệu hành khách ở Backend.

Khóa do PIN và khóa do Admin là hai lý do khác nhau (`lockReason`): Admin "mở khóa" thông thường (SET_STATUS) **không** gỡ được khóa PIN; gỡ khóa PIN cũng không gỡ khóa của Admin.

### Demo (khoảng 2 phút)

1. Đăng nhập `kiosk`, cắm thẻ đã phát hành. Góc phải hiện "PIN còn 5/5 lần".
2. *Hồ sơ hành khách → Nhập PIN để xem hồ sơ*, nhập sai: báo "Sai mã PIN, còn 4 lần thử", góc phải thành 4/5.
3. Nhập đúng: hồ sơ hiện ra, bộ đếm về 5/5.
4. *Đổi mã PIN*: đổi sang PIN mới, rút thẻ, cắm lại, mở hồ sơ bằng PIN mới thành công (hồ sơ vẫn còn).
5. Nhập sai 5 lần: trạng thái thẻ ở góc phải chuyển sang bị khóa; sang *Máy quẹt trên xe* quẹt thử, bị từ chối.
6. Đăng nhập `admin`, *Quản trị thẻ → Đặt lại PIN, ghi lại hồ sơ*: thẻ hoạt động lại.
7. Tab *Hàng đợi và APDU*: thấy lệnh `80 20 ...` (PIN được che) và các phản hồi `63C4`, `6983`.

### Test tự động

- [PinAndProfileTest.java](../card-applet/src/test/java/com/buscard/applet/PinAndProfileTest.java): sai lần 5 thì khóa, lần 4 thì chưa; đúng sau 4 lần sai trả lại đủ 5 lượt; số lần sai và khóa PIN **vẫn giữ sau khi khởi động lại trình mô phỏng**; PIN là tiền tố/mở rộng của PIN đúng bị coi là sai; đổi PIN giữ dữ liệu; quẹt xe vẫn chạy khi đã sai 4 lần.
- [ApduContractTest.java](../card-applet/src/test/java/com/buscard/applet/ApduContractTest.java): lệnh nhạy cảm cần PIN, quẹt không cần; Admin mở khóa không gỡ được khóa PIN.

```bash
mvn -o -q -pl card-applet test -Dtest='PinAndProfileTest,ApduContractTest'
```

Kết quả chạy ngày 04/12/2026: `PinAndProfileTest` 78 test, `ApduContractTest` 164 test, đều đạt.

### Câu hỏi có thể gặp

- **PIN lưu ở đâu, có lưu ở Backend không?** Chỉ trên chip, trong `OwnerPIN`. Backend và Desktop không lưu PIN. Không có lệnh APDU nào trả PIN ra.
- **Sao dùng `OwnerPIN` mà không tự viết so sánh mảng?** `OwnerPIN` là lớp chuẩn của Java Card: bộ đếm lần thử nằm trong bộ nhớ bền và được giảm **trước** khi so sánh, nên rút thẻ giữa chừng để "thử lại miễn phí" không được. Trên thẻ thật nó còn chống đo thời gian so sánh.
- **Sao khóa cả thẻ chứ không chỉ khóa PIN?** Để trạng thái hiện rõ cho máy quẹt và Backend (báo mất, đánh cắp thường đi kèm đoán PIN), và để mở khóa bắt buộc qua Admin có chữ ký nhà phát hành.
- **Sao mở khóa PIN lại xóa hồ sơ?** Hồ sơ mã hóa bằng DEK, DEK bọc bằng khóa sinh từ PIN cũ. Không có PIN cũ thì chính thẻ cũng không giải mã được. Đây là hệ quả đúng của "mã hóa bằng khóa tạo từ PIN"; dữ liệu gốc vẫn có ở Backend để ghi lại.
- **Tại sao quẹt xe không cần PIN mà vẫn an toàn?** Máy quẹt xác thực thẻ bằng chữ ký RSA (INTERNAL_AUTH), lệnh trừ tiền chỉ trừ theo giá vé của tuyến, và mỗi giao dịch đều được thẻ ký để Backend đối soát.

---

## 4. Lưu thông tin lên thẻ

### Trả lời ngắn

Thẻ lưu **mã thẻ, họ tên, ngày sinh, số điện thoại, đối tượng ưu tiên và ảnh** của hành khách. Hồ sơ và ảnh được **mã hóa AES-128-CBC** ngay trên chip bằng khóa dữ liệu DEK; DEK được bọc bằng khóa **KEK = SHA-256(PIN ‖ salt)**, nên không có PIN thì không đọc được.

### Dữ liệu trên thẻ

| Nhóm | Dữ liệu | Dạng lưu |
|---|---|---|
| Định danh (công khai) | Mã thẻ (16 byte), hạn thẻ, đối tượng ưu tiên | Rõ, đọc bằng GET_INFO (máy quẹt cần để tính giá) |
| Ví, vé tháng, chuyến hiện tại | Số dư, bộ đếm giao dịch, loại vé, tuyến, hạn vé, trạm lên, giờ lên | Rõ, chỉ đổi qua lệnh có kiểm tra |
| **Hồ sơ cá nhân** | Họ tên, ngày sinh, SĐT, đối tượng | **Mã hóa AES**, tối đa 192 byte |
| **Ảnh** | Ảnh chân dung JPEG | **Mã hóa AES**, tối đa 8.288 byte (Desktop tự nén ≤ 8 KB) |
| Bảo mật | PIN (`OwnerPIN`), salt 16 byte, DEK đã bọc 16 byte, cặp khóa RSA-1024 | Khóa riêng RSA không bao giờ rời thẻ |

Toàn bộ bộ nhớ được cấp phát một lần trong constructor của applet (lúc `install`), đúng quy tắc Java Card classic. Chi tiết: [LUONG-APPLET.md mục 1](LUONG-APPLET.md#1-dữ-liệu-trên-thẻ).

### Định dạng hồ sơ: TLV

Mã nguồn: [PassengerProfile.java](../common/src/main/java/com/buscard/common/PassengerProfile.java).

| Tag | Nội dung | Mã hóa ký tự |
|---|---|---|
| `01` | Họ tên | UTF-8 (có dấu tiếng Việt) |
| `02` | Ngày sinh | 4 byte YYYY MM DD |
| `03` | Số điện thoại | ASCII |
| `04` | Đối tượng (0 thường, 1 HSSV, 2 cao tuổi, 3 khuyết tật) | 1 byte |

Mỗi trường là `tag(1) len(1) value`. Thẻ coi hồ sơ là một khối byte, không cần hiểu nội dung; thêm trường mới sau này không phải sửa applet.

### Cơ chế mã hóa

```mermaid
flowchart LR
    P[PIN] --> H["SHA-256(PIN ‖ salt)<br/>lấy 16 byte đầu"]
    S[salt 16 byte] --> H
    H --> KEK[KEK]
    KEK -- "AES giải bọc" --> DEK["DEK<br/>(ngẫu nhiên, sinh lúc phát hành)"]
    W["wrappedDek<br/>(lưu EEPROM)"] --> DEK
    DEK -- "AES-128-CBC" --> PR["Hồ sơ, ảnh<br/>(lưu EEPROM dạng mã hóa)"]
```

- **Ghi hồ sơ (UPDATE_PROFILE, `31`)**: cần PIN. Thẻ sinh IV ngẫu nhiên, mã hóa AES-128-CBC bằng DEK, ghi IV + bản mã + độ dài **trong một giao dịch nguyên tử**.
- **Đọc hồ sơ (READ_PROFILE, `30`)**: cần PIN. Thẻ giải mã, trả bản rõ, xóa bản rõ khỏi vùng đệm.
- **Ảnh (WRITE_PHOTO `33` / READ_PHOTO `32`)**: ảnh lớn hơn một APDU nên chia khối 224 byte, ghi tuần tự; mỗi khối có IV riêng suy ra từ IV ảnh và số thứ tự khối.
- DEK và KEK chỉ nằm trong RAM của thẻ (`TYPE_AES_TRANSIENT_DESELECT`), bị xóa khi rút thẻ.

Mã nguồn: [ProfileCommands.java](../card-applet/src/main/java/com/buscard/applet/ProfileCommands.java), [PinCommands.java](../card-applet/src/main/java/com/buscard/applet/PinCommands.java).

### Luồng lưu thông tin khi phát hành

1. Admin đăng ký hành khách ở *Hành khách và thẻ* (họ tên, ngày sinh, SĐT, đối tượng, ảnh); dữ liệu lưu ở Backend.
2. *Quản trị thẻ → Phát hành và kích hoạt*: PERSONALIZE (ghi mã thẻ, hạn, đối tượng, PIN; thẻ tự sinh RSA) → đăng ký khóa công khai lên Backend → ACTIVATE.
3. Desktop gửi VERIFY_PIN, rồi UPDATE_PROFILE và WRITE_PHOTO từng khối: hồ sơ được mã hóa và ghi lên chip.

Sau đó hành khách xem/sửa ở *Máy bán vé → Hồ sơ hành khách → Nhập PIN để xem hồ sơ*, sửa và lưu: ghi lên chip và cập nhật Backend.

### Demo

1. *Máy bán vé*, cắm thẻ: hình thẻ ghi "HỒ SƠ ĐANG MÃ HÓA AES", chưa thấy họ tên.
2. *Hồ sơ hành khách*: hồ sơ trống cho tới khi bấm *Nhập PIN để xem hồ sơ* và nhập đúng PIN; khi đó hiện họ tên, ngày sinh, SĐT, ảnh.
3. Sửa số điện thoại, đổi ảnh, lưu; rút thẻ, cắm lại, nhập PIN: dữ liệu mới vẫn còn (lưu bền trên chip).
4. Tab *Hàng đợi và APDU*: thấy lệnh `80 31 ...` / `80 33 ...` được gửi tới thẻ.

### Test tự động

- [PinAndProfileTest.java](../card-applet/src/test/java/com/buscard/applet/PinAndProfileTest.java), [BusCardAppletTest.java](../card-applet/src/test/java/com/buscard/applet/BusCardAppletTest.java): hồ sơ cần PIN và đọc lại đúng; đổi PIN vẫn đọc được hồ sơ.
- [CodecTest.java](../common/src/test/java/com/buscard/common/CodecTest.java), [ParsingTest.java](../common/src/test/java/com/buscard/common/ParsingTest.java): đóng/mở gói TLV hồ sơ (họ tên có dấu, hồ sơ đúng 192 byte).

### Câu hỏi có thể gặp

- **Sao không dùng thẳng khóa sinh từ PIN để mã hóa hồ sơ, mà phải qua DEK?** Nếu mã hóa thẳng bằng khóa từ PIN thì mỗi lần đổi PIN phải giải mã rồi mã hóa lại toàn bộ hồ sơ và ảnh (hơn 8 KB), chậm và dễ hỏng nếu rút thẻ giữa chừng. Bọc DEK thì đổi PIN chỉ cần bọc lại 16 byte.
- **Salt để làm gì?** Để hai thẻ có cùng PIN vẫn có KEK khác nhau, và không thể dùng bảng tính sẵn SHA-256 của các PIN. Mỗi lần đổi PIN, salt cũng đổi.
- **PIN chỉ 4–8 chữ số thì KEK có dễ đoán không?** Có, nếu kẻ tấn công đọc được EEPROM. Trên thẻ thật EEPROM không đọc trực tiếp được, và đường duy nhất là VERIFY_PIN, bị giới hạn 5 lần. KEK chỉ được tính **sau khi** `OwnerPIN` xác nhận PIN đúng. Hạn chế đã biết: JCardSim lưu ảnh thẻ ra đĩa không mã hóa (ghi trong [LUONG-APPLET.md mục 14](LUONG-APPLET.md#14-giới-hạn-đã-biết)).
- **Sao đối tượng ưu tiên vừa nằm rõ vừa nằm trong hồ sơ mã hóa?** Máy quẹt cần biết đối tượng để giảm giá mà không hỏi PIN, nên có bản rõ (chỉ đổi được bằng lệnh UPDATE_PARAMS có chữ ký nhà phát hành). Bản trong hồ sơ thuộc thông tin cá nhân của hành khách.
- **Sao không lưu lịch sử chuyến đi trên thẻ?** Bộ nhớ thẻ nhỏ; đề yêu cầu thẻ chỉ lưu thông tin cốt lõi. Thẻ giữ bản ghi giao dịch cuối có chữ ký, lịch sử đầy đủ ở Backend.
- **Rút thẻ khi đang ghi thì sao?** Hồ sơ ghi trong một giao dịch nguyên tử nên giữ bản cũ. Ảnh ghi nhiều khối: nếu dở dang thì `BusCardClient.readPhoto()` trả `null` (không hiện ảnh hỏng); Admin ghi lại bằng *Ghi lại hồ sơ từ Backend*.

---

## 5. Giải thích code: applet và APDU

Phần này chuẩn bị cho câu hỏi kiểu "em giải thích đoạn code này", "lệnh APDU này gồm những gì", "rút thẻ giữa chừng thì sao". Bảng đầy đủ mọi lệnh, sơ đồ luồng: [LUONG-APPLET.md](LUONG-APPLET.md).

### 5.1. APDU là gì

APDU (Application Protocol Data Unit, chuẩn ISO 7816-4) là gói tin trao đổi giữa máy đọc và thẻ. Máy đọc luôn hỏi, thẻ luôn trả lời.

**Lệnh (Command APDU):**

| Trường | Kích thước | Ý nghĩa | Trong dự án |
|---|---|---|---|
| CLA | 1 byte | Lớp lệnh | `80` (lệnh riêng của ứng dụng); riêng SELECT dùng `00` theo chuẩn |
| INS | 1 byte | Mã lệnh | `20` VERIFY_PIN, `41` TAP_IN... |
| P1, P2 | 1 + 1 byte | Tham số | INTERNAL_AUTH: P1 = `00`/`01`; ảnh: P1P2 = số thứ tự khối |
| Lc | 1 byte | Độ dài dữ liệu gửi | Tối đa 255 (APDU ngắn) |
| Data | Lc byte | Dữ liệu | PIN, số tiền, payload + chữ ký... |
| Le | 1 byte | Độ dài mong nhận | Luôn `00` (= nhận tối đa 256 byte) |

**Phản hồi (Response APDU):** `Data` (có thể rỗng) + `SW1 SW2` (status word). `90 00` là thành công; các mã khác là lỗi, ví dụ `63 C4` sai PIN còn 4 lần, `6A 90` không đủ số dư. Bảng đầy đủ: [LUONG-APPLET.md mục 13](LUONG-APPLET.md#13-status-word).

**Chọn applet (SELECT):** trước mọi lệnh, máy đọc gửi

```
00 A4 04 00 09 F0 42 55 53 43 41 52 44 01 00
            Lc └── AID = F0 + "BUSCARD" + 01 ─┘ Le
```

Thẻ có thể chứa nhiều applet; AID là "địa chỉ" để chọn đúng applet của mình. Sau SELECT, mọi APDU được chuyển vào `BusCardApplet.process()`.

### 5.2. Các nhóm lệnh

| Nhóm | INS | Cần gì |
|---|---|---|
| Công khai | `10` GET_INFO, `11` GET_PUBLIC_KEY, `12` INTERNAL_AUTH, `13` GET_CHALLENGE | Không cần PIN |
| PIN | `20` VERIFY, `21` CHANGE, `22` UNBLOCK | CHANGE cần PIN; UNBLOCK cần chữ ký nhà phát hành |
| Hồ sơ | `30`/`31` đọc/ghi hồ sơ, `32`/`33` đọc/ghi ảnh | PIN |
| Ví | `40` TOP_UP, `43` BUY_PASS, `44` GET_LAST_TX | Nạp, mua: PIN + chữ ký nhà phát hành |
| Chuyến đi | `41` TAP_IN, `42` TAP_OUT | Không cần PIN, chỉ cần thẻ ACTIVE |
| Vòng đời | `50` SET_STATUS, `51` UPDATE_PARAMS, `60` PERSONALIZE, `61` ACTIVATE | Chữ ký nhà phát hành (trừ PERSONALIZE chỉ chạy trên thẻ trắng) |

Quy ước đặt mã: hàng chục của INS cho biết nhóm (`1x` công khai, `2x` PIN, `3x` hồ sơ, `4x` tiền, `5x`/`6x` quản trị).

### 5.3. Ví dụ đọc một APDU từng byte: quẹt lên xe

Thẻ `BC5748301` lên tuyến 01 (đồng giá) tại trạm 3, lúc 07:30 ngày 04/12/2026, giả sử giá vé 7.000 đ, không bị phạt:

```
80 41 00 00 13                     CLA=80 INS=41 (TAP_IN) P1 P2  Lc=0x13=19 byte
00 01                              route   = 1
00 03                              station = 3
07 EA 0C 04 07 1E                  dateTime = 2026 (0x07EA), tháng 12, ngày 4, 07 giờ 30 (0x1E) phút
00 00 1B 58                        fare    = 7000 (0x1B58)
00 00 00 00                        penalty = 0
00                                 mode    = 0 (ROUTE_FLAT, đồng giá)
00                                 Le
```

Thẻ trả 40 byte bản ghi + 128 byte chữ ký + `90 00`. Nếu số dư trước là 189.000 đ và bộ đếm đang là 5:

```
42 43 35 37 34 38 33 30 31 00 00 00 00 00 00 00   cardId "BC5748301" đệm 0 đến 16 byte
00 00 00 06                                        counter = 6 (tăng 1)
02                                                 type = TAP_IN
00 00 1B 58                                        amount = 7000
00 02 C6 F0                                        balanceAfter = 182000
00 01  00 03                                       route, station
07 EA 0C 04 07 1E                                  dateTime
00                                                 flags (01 = dùng vé tháng, 02 = có phạt)
<128 byte chữ ký RSA-SHA256 của thẻ trên 40 byte trên>
90 00
```

Dữ liệu 168 byte vừa một APDU ngắn (≤ 256): đây là lý do chọn RSA-1024 (chữ ký 128 byte).

Mọi số trong APDU là **big-endian không dấu**; ngày là `YYYY(2) MM(1) DD(1)` nên so sánh 4 byte theo thứ tự cũng là so sánh ngày.

### 5.4. Đường đi của một thao tác: từ nút bấm tới chip

Ví dụ bấm *Đổi mã PIN* ở máy bán vé:

```mermaid
sequenceDiagram
    participant UI as KioskPanel (Swing)
    participant S as KioskService
    participant CL as BusCardClient (common)
    participant T as ApduTransport
    participant A as BusCardApplet (JCardSim)
    UI->>S: changePin(client, oldPin, newPin)
    S->>S: Inputs.pin(newPin) kiểm tra 4-8 chữ số
    S->>CL: verifyPin(oldPin)
    CL->>T: CommandAPDU 80 20 00 00 Lc PIN 00
    T->>A: sim.transmitCommand(cmd)
    A->>A: process() → switch INS → PinCommands.verifyPin
    A-->>T: 90 00 (hoặc 63Cx / 6983)
    T-->>CL: ResponseAPDU
    Note over CL: SW ≠ 9000 → ném CardStatusException
    CL->>A: CHANGE_PIN 80 21 ...
    A-->>CL: 90 00
    CL-->>UI: xong → hộp thoại "Đã đổi mã PIN"
    Note over UI: lỗi → Errors.describe() → CardStatusException.userMessage()<br/>"Sai mã PIN, còn 4 lần thử"
```

| Lớp | Tệp | Việc |
|---|---|---|
| Giao diện | [KioskPanel.java](../desktop/src/main/java/com/buscard/desktop/ui/KioskPanel.java) | Hộp thoại nhập PIN, gọi service ở luồng nền |
| Nghiệp vụ | [KioskService.java](../desktop/src/main/java/com/buscard/desktop/service/KioskService.java) | Kiểm tra đầu vào, báo Backend khi thẻ bị khóa |
| Giao thức | [BusCardClient.java](../common/src/main/java/com/buscard/common/BusCardClient.java) | Mỗi phương thức = một APDU; đổi SW lỗi thành `CardStatusException` |
| Truyền | [ApduTransport.java](../common/src/main/java/com/buscard/common/ApduTransport.java) | Interface một hàm `transmit(CommandAPDU)` |
| Khe thẻ | [CardSlotManager.java](../desktop/src/main/java/com/buscard/desktop/card/CardSlotManager.java) | Tạo `CardSimulator`, cài applet, lưu ảnh thẻ ra đĩa sau mỗi lệnh ghi |
| Thẻ | [BusCardApplet.java](../card-applet/src/main/java/com/buscard/applet/BusCardApplet.java) | Nhận APDU, xử lý, trả SW |

Hằng số INS, SW phía host nằm ở [CardConstants.java](../common/src/main/java/com/buscard/common/CardConstants.java), phải khớp với [AppletConstants.java](../card-applet/src/main/java/com/buscard/applet/AppletConstants.java) của applet.

Vì Desktop chỉ phụ thuộc interface `ApduTransport`, thay JCardSim bằng đầu đọc thật chỉ cần một lambda khác: `CardSlotManager.insertPhysicalCard()` đã nối qua `javax.smartcardio` (PC/SC).

### 5.5. Cấu trúc applet

| Tệp | Vai trò |
|---|---|
| `BusCardApplet` | Lớp duy nhất kế thừa `javacard.framework.Applet`. Giữ **mọi trường dữ liệu**, constructor cấp phát bộ nhớ, `process()` phân phối lệnh, các hàm kiểm tra chung (`requireActive`, `requirePin`, `requireState`, `checkNotExpired`) |
| `AppletConstants` | Interface chứa hằng số (INS, SW, trạng thái, kích thước, vị trí trong bản ghi), giống cách `ISO7816` của Java Card |
| `IdentityCommands`, `IssuerAuth`, `LifecycleCommands`, `PinCommands`, `ProfileCommands`, `WalletCommands`, `TripCommands` | Mỗi lớp một nhóm lệnh, chỉ có hàm `static` nhận `(BusCardApplet a, APDU apdu)` |
| `Util32` | Cộng, trừ, so sánh số 32 bit trên mảng 4 byte |

**Sao tách lớp lệnh mà trường vẫn để hết trong `BusCardApplet`?** Để file ngắn, dễ đọc theo nhóm chức năng. Trường không chuyển sang lớp khác vì ảnh thẻ JCardSim đã lưu (`cards/`) ghi theo bố cục trường của `BusCardApplet`; đổi bố cục thì thẻ cũ không nạp được.

**Vòng đời applet do JCRE (môi trường chạy Java Card) gọi:**

| Hàm | Khi nào | Applet làm gì |
|---|---|---|
| `install()` | Cài applet lên thẻ, một lần | `new BusCardApplet().register()`; constructor cấp phát toàn bộ mảng, khóa, đối tượng mật mã |
| `select()` | Mỗi lần máy đọc SELECT AID | `clearSession()`: xóa phiên PIN, thử thách, khóa AES trong RAM |
| `process(APDU)` | Mỗi APDU | Kiểm tra CLA, `switch` theo INS |
| `deselect()` | Rút thẻ, chọn applet khác | `clearSession()` |

```java
public void process(APDU apdu) {
    if (selectingApplet()) {          // chính lệnh SELECT: không làm gì, trả 9000
        return;
    }
    byte[] buf = apdu.getBuffer();
    if (buf[ISO7816.OFFSET_CLA] != CLA) {
        ISOException.throwIt(ISO7816.SW_CLA_NOT_SUPPORTED);   // 6E00
    }
    switch (buf[ISO7816.OFFSET_INS]) {
        case INS_GET_INFO: IdentityCommands.getInfo(this, apdu); break;
        case INS_VERIFY_PIN: PinCommands.verifyPin(this, apdu); break;
        // ... 20 lệnh
        default: ISOException.throwIt(ISO7816.SW_INS_NOT_SUPPORTED);  // 6D00
    }
}
```

Trả lỗi bằng `ISOException.throwIt(sw)`: JCRE bắt ngoại lệ và gửi SW đó về máy đọc. Hàm chạy hết không ném gì thì JCRE tự trả `9000`.

### 5.6. Các quy tắc Java Card mà code phải theo

| Quy tắc | Lý do | Thể hiện trong code |
|---|---|---|
| Chỉ dùng `byte`, `short`, `boolean`; không `int`, `long`, `String`, `float` | Java Card classic không bắt buộc hỗ trợ `int` | Mọi phép tính ép kiểu `(short) (a + b)`; số tiền 32 bit lưu `byte[4]`, tính bằng `Util32` |
| Không cấp phát sau `install` | Không có bộ thu gom rác đáng tin; cấp phát lúc chạy có thể hết bộ nhớ giữa giao dịch | Mọi `new` nằm trong constructor; vùng đệm `scratch` 288 byte dùng chung, chia vị trí cố định `S_DIGEST`, `S_KEY`, `S_AMOUNT`, `S_DATA` |
| Phân biệt bộ nhớ bền (EEPROM) và tạm (RAM) | EEPROM ghi chậm, có hạn số lần ghi; RAM mất khi rút thẻ | Dữ liệu thẻ là mảng thường (EEPROM); `scratch`, `challenge`, `flags` tạo bằng `JCSystem.makeTransient...Array(CLEAR_ON_DESELECT)`; khóa AES dùng `TYPE_AES_TRANSIENT_DESELECT` |
| Ghi nhiều trường phải nguyên tử | Thẻ có thể bị rút (mất điện) bất kỳ lúc nào | `JCSystem.beginTransaction()` … `commitTransaction()` quanh mọi thay đổi số dư, trạng thái, PIN |
| `Util.arrayCopy` vs `Util.arrayCopyNonAtomic` | Bản `NonAtomic` nhanh hơn nhưng không tham gia giao dịch | `arrayCopy` khi ghi vào EEPROM trong giao dịch; `arrayCopyNonAtomic` khi chép vào vùng đệm APDU hoặc `scratch` (RAM) |
| Dùng chung bộ đệm APDU | Thẻ có rất ít RAM | Đọc lệnh: `apdu.getBuffer()` + `setIncomingAndReceive()`; ghi phản hồi đè lên chính bộ đệm đó rồi `setOutgoingAndSend(0, len)` |

### 5.7. Đi từng hàm quan trọng

#### `PinCommands.verifyPin`: giới hạn 5 lần sai

```java
if (a.pin.getTriesRemaining() == 0) {
    ISOException.throwIt(SW_PIN_BLOCKED);                       // 6983
}
if (len < PIN_MIN || len > PIN_MAX || !a.pin.check(buf, ISO7816.OFFSET_CDATA, (byte) len)) {
    byte left = a.pin.getTriesRemaining();                      // OwnerPIN đã tự trừ 1
    if (left == 0) {                                            // vừa sai lần thứ 5
        JCSystem.beginTransaction();
        a.stateBeforeLock = a.state;
        a.state = ST_LOCKED;
        a.lockReason = LOCK_PIN;
        JCSystem.commitTransaction();
        ISOException.throwIt(SW_PIN_BLOCKED);
    }
    ISOException.throwIt((short) (SW_PIN_TRIES_BASE | left));  // 0x63C0 | x = 63Cx
}
// PIN đúng: KEK = SHA-256(PIN || salt)[0..16], dùng KEK giải bọc DEK vào RAM
deriveKek(a, buf, ISO7816.OFFSET_CDATA, len);
a.aesEcb.init(a.kek, Cipher.MODE_DECRYPT);
a.aesEcb.doFinal(a.wrappedDek, (short) 0, (short) 16, a.scratch, S_KEY);
a.dek.setKey(a.scratch, S_KEY);
a.flags[1] = true;                                              // đánh dấu DEK đã mở
```

Ý cần nói: `OwnerPIN.check()` tự giảm bộ đếm **trước** khi so sánh và tự đặt lại về 5 khi đúng; ba trường trạng thái khóa được ghi trong một giao dịch.

#### `WalletCommands.topUp`: kiểm tra trước, ghi sau, ghi nguyên tử

```java
a.requireActive();                     // thẻ phải ACTIVE
a.requirePin();                        // đã nhập PIN trong phiên
// nhận payload amount(4) dateTime(6) + chữ ký 128 byte, kiểm tra chữ ký nhà phát hành
IssuerAuth.receiveIssuerCommand(a, apdu, INS_TOP_UP, topUpLen);
a.checkNotExpired(buf, dtOff);         // 6A91
if (Util32.isZero(buf, amountOff)) ISOException.throwIt(ISO7816.SW_WRONG_DATA);
// số dư mới tính vào RAM trước; tràn hoặc vượt 10.000.000 thì từ chối, thẻ chưa đổi gì
if (Util32.add(a.balance, (short) 0, buf, amountOff, scratch, S_AMOUNT2)
        || Util32.compare(scratch, S_AMOUNT2, a.maxBalance, (short) 0) > 0) {
    ISOException.throwIt(SW_BALANCE_LIMIT);                    // 6A95
}
JCSystem.beginTransaction();
Util.arrayCopy(scratch, S_AMOUNT2, a.balance, (short) 0, AMOUNT_LEN);   // ghi số dư
recordTx(a, TX_TOP_UP, ...);                                   // tăng txCounter, ghi lastRecord
JCSystem.commitTransaction();
sendLastRecord(a, apdu);               // ký bản ghi bằng khóa riêng thẻ, gửi về
```

Mẫu "kiểm tra mọi điều kiện → tính kết quả vào RAM → một giao dịch ghi EEPROM → ký và trả bản ghi" lặp lại ở BUY_PASS, TAP_IN, TAP_OUT. Rút thẻ trước `commitTransaction()` thì số dư, bộ đếm, bản ghi đều quay về như cũ.

#### `IssuerAuth`: lệnh cần Backend cho phép

```java
// GET_CHALLENGE: thẻ sinh 16 byte ngẫu nhiên, nhớ trong RAM, flags[0] = true
// Lệnh sau đó mang chữ ký Backend trên challenge || cardId || INS || payload
if (!a.flags[0]) ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED); // chưa xin thử thách
a.flags[0] = false;                                   // dùng một lần, kể cả khi chữ ký sai
v.init(a.issuerKey, Signature.MODE_VERIFY);           // khóa công khai issuer nạp lúc PERSONALIZE
v.update(a.challenge, ...); v.update(a.cardId, ...); v.update(ins);
boolean ok = v.verify(payload, chữ ký 128 byte cuối);
if (!ok) ISOException.throwIt(SW_ISSUER_AUTH_FAILED); // 6A96
```

Thử thách dùng một lần nên không phát lại được chữ ký cũ; chữ ký gắn `cardId` và `INS` nên không dùng cho thẻ khác hay lệnh khác.

#### `IdentityCommands.internalAuth`: chống thẻ giả

Máy quẹt gửi 8–32 byte ngẫu nhiên, thẻ ký `challenge ‖ cardId ‖ txCounter` bằng khóa riêng. Máy kiểm tra bằng khóa công khai **đã đăng ký ở Backend** lúc phát hành. Thẻ giả không có khóa riêng nên không ký được; thẻ sao chép có khóa nhưng `txCounter` cũ hơn Backend nên bị lộ.

#### `Util32.add`: cộng 32 bit chỉ bằng `short`

```java
short carry = 0;
for (short i = 3; i >= 0; i--) {                  // từ byte thấp (cuối) lên byte cao
    short s = (short) ((a[aOff + i] & 0xFF) + (b[bOff + i] & 0xFF) + carry);
    out[oOff + i] = (byte) s;
    carry = (short) ((s >> 8) & 0x01);
}
return carry != 0;                                // true = tràn
```

`& 0xFF` để coi byte là không dấu (byte Java có dấu, -128..127).

### 5.8. Test applet

Applet chạy trong JUnit qua JCardSim, gửi APDU thật như Desktop: [card-applet/src/test/java/com/buscard/applet/](../card-applet/src/test/java/com/buscard/applet/) (`CardFixture` dựng thẻ, `ApduContractTest` kiểm từng lệnh và SW, `PinAndProfileTest`, `WalletAndTripTest`, `SignatureAndKeyTest`...). Chạy: `mvn -o -q -pl card-applet test`.

### 5.9. Câu hỏi về code có thể gặp

**Về APDU**

- **Sao CLA là `80`?** `00` dành cho lệnh chuẩn ISO (như SELECT). Bit cao bật (`8x`) nghĩa là lệnh riêng của ứng dụng.
- **Dữ liệu lớn hơn 255 byte (ảnh 8 KB) gửi thế nào?** Chia khối 224 byte, P1P2 là số thứ tự khối, thẻ bắt ghi tuần tự. 224 là bội của 16 (khối AES) và vừa APDU ngắn.
- **Sao thẻ không tự lấy giờ?** Thẻ thông minh không có pin, không có đồng hồ. Máy đọc gửi `dateTime` trong lệnh; Backend kiểm tra thời gian khi đối soát (cờ `TIME_REGRESSION`).
- **Ai tính giá vé, thẻ hay máy?** Máy quẹt tính (theo tuyến, số trạm, đối tượng) và gửi `fare`; thẻ kiểm tra số dư và trừ. Máy gửi sai giá thì bản ghi có chữ ký thẻ ghi lại số tiền, tuyến, trạm; Backend tính lại và gắn cờ `FARE_MISMATCH`.
- **Làm sao biết thẻ trả lỗi gì?** `BusCardClient.exchange()` thấy SW khác `9000` thì ném `CardStatusException`; `userMessage()` đổi SW thành câu tiếng Việt hiện trên giao diện.

**Về applet**

- **Sao không dùng `int`?** Java Card classic không bắt buộc hỗ trợ `int`; applet chỉ dùng `byte`/`short` để chạy được trên mọi thẻ. Số tiền tới 10 triệu vượt `short` (tối đa 32.767) nên lưu `byte[4]` và tính bằng `Util32`.
- **Sao cấp phát hết trong constructor?** Quy tắc Java Card: bộ nhớ thẻ ít và không có thu gom rác đáng tin. Cấp phát một lần lúc cài thì lúc chạy không bao giờ hết bộ nhớ giữa chừng.
- **Rút thẻ giữa lúc trừ tiền thì sao?** Mọi trường liên quan được ghi giữa `beginTransaction()` và `commitTransaction()`; mất điện trước commit thì JCRE khôi phục giá trị cũ. Nếu thẻ đã commit mà máy chưa nhận phản hồi, lần sau máy đọc lại bằng GET_LAST_TX.
- **Sao kiểm tra hết điều kiện trước khi mở giao dịch?** Để lệnh bị từ chối không đổi gì trên thẻ, và giao dịch ngắn nhất có thể (bộ đệm giao dịch của thẻ có hạn).
- **PERSONALIZE không bọc giao dịch, rút thẻ giữa chừng thì sao?** `state = ST_PERSONALIZED` được ghi **cuối cùng**. Rút thẻ trước đó thì thẻ vẫn là INSTALLED và phát hành lại từ đầu được; Desktop còn lưu "phiếu phát hành dở" để tiếp tục.
- **Sao `select()` lại xóa phiên dù mảng đã là `CLEAR_ON_DESELECT`?** JCardSim lưu ảnh thẻ ra đĩa bằng Kryo và có thể khôi phục mảng tạm như mảng thường; xóa tường minh để chắc phiên PIN không sống sót qua lần rút thẻ.
- **Sao bọc DEK bằng AES-ECB mà hồ sơ dùng CBC?** DEK chỉ là đúng một khối 16 byte ngẫu nhiên, ECB cho một khối ngẫu nhiên là an toàn. Hồ sơ nhiều khối, có cấu trúc lặp, nên dùng CBC với IV ngẫu nhiên mới cho mỗi lần ghi.
- **Đệm bằng số 0 thì giải mã sao biết độ dài thật?** Thẻ lưu `profileLen`, `photoLen` riêng; ảnh còn có 2 byte độ dài ở đầu.
- **Sao `CHANGE_PIN` lại gọi `pin.check()` ở cuối?** `OwnerPIN.update()` xóa cờ đã xác thực; gọi `check()` với PIN mới để chủ thẻ vẫn trong phiên sau khi đổi.
- **Khóa riêng RSA có lấy ra được không?** Không có lệnh nào trả khóa riêng. `GET_PUBLIC_KEY` chỉ trả modulus và số mũ công khai.
- **Sao phải dùng bản jcardsim vá `3.0.5-vietbus`?** Bản gốc sinh cùng một cặp khóa RSA cho mọi thẻ, khiến "khóa riêng không rời thẻ" vô nghĩa. Nguyên nhân: jcardsim sinh khóa bằng `SecureRandomNullProvider` không có seed; bản vá cho nó dùng `java.security.SecureRandom` (`scripts/setup-jcardsim.sh`).
- **Chạy được trên thẻ thật không?** Mã chỉ dùng API Java Card 3.0.5 classic (biên dịch với `lib/api_classic.jar`). Để nạp lên thẻ thật cần thêm bước chuyển sang file CAP bằng công cụ converter của Oracle (dự án chưa làm) và nên đổi sang RSA-2048 hoặc ECDSA.

### 5.10. Hạn chế đã biết trong code

Nên chủ động nói nếu bị hỏi "còn điểm yếu gì":

- RSA-1024 chọn để chữ ký vừa APDU ngắn; thẻ thật nên dùng RSA-2048 với extended APDU hoặc ECDSA P-256.
- JCardSim lưu ảnh thẻ (cả khóa riêng, PIN) ra `cards/` **không mã hóa**; chép thư mục là "sao chép thẻ". Hệ thống vẫn phát hiện qua `txCounter`.
- **Đã sửa:** `WalletCommands.recordTx` từng xóa trường tuyến/trạm của bản ghi bằng `Util.arrayFillNonAtomic`, hàm không tham gia giao dịch. Mất điện đúng lúc nạp tiền/mua vé thì số dư, bộ đếm khôi phục đúng nhưng 4 byte tuyến/trạm của bản ghi cuối cũ có thể thành 0. Nay gán từng byte trong giao dịch. JCardSim không mô phỏng mất điện, nên [TransactionAtomicityTest.java](../card-applet/src/test/java/com/buscard/applet/TransactionAtomicityTest.java) đọc mã nguồn applet và báo lỗi nếu có lệnh `NonAtomic` ghi vào mảng lưu bền bên trong giao dịch (test này báo đỏ trên code cũ).
- Vé tháng chỉ so ngày hết hạn, không so ngày bắt đầu ([HANDOFF.md](HANDOFF.md), lỗi N7-1).
