# Applet thẻ (card-applet)

`BusCardApplet` là chương trình chạy **trên chip thẻ** (Java Card 3.0.5 classic, chạy thật hoặc mô phỏng bằng JCardSim). Thẻ giữ tiền và khóa bí mật, tự quyết định trừ tiền hay từ chối, và ký mọi giao dịch để Backend đối soát. Máy bán vé và máy quẹt chỉ gửi lệnh APDU, không sửa trực tiếp được dữ liệu trên thẻ. Bản mô tả đầy đủ từng lệnh nằm ở [LUONG-APPLET.md](LUONG-APPLET.md).

**Ràng buộc của Java Card classic.** Chỉ có kiểu `byte`/`short` (không có `int`, `long`, `String`). Số tiền 32 bit được lưu thành mảng 4 byte, và các phép cộng, trừ, so sánh được viết riêng trong [Util32.java](../card-applet/src/main/java/com/buscard/applet/Util32.java). Toàn bộ bộ nhớ được cấp phát một lần lúc cài đặt (constructor), không cấp phát thêm khi chạy.

## 1. Cấu trúc mã nguồn

[BusCardApplet.java](../card-applet/src/main/java/com/buscard/applet/BusCardApplet.java) giữ **toàn bộ dữ liệu thẻ** và hàm `process()` chuyển từng APDU (`CLA = 0x80`) sang lớp lệnh tương ứng. Các lớp lệnh không giữ trạng thái:

| Lớp | Lệnh (INS) |
|---|---|
| `IdentityCommands` | `GET_INFO` 10, `GET_PUBLIC_KEY` 11, `INTERNAL_AUTH` 12 |
| `IssuerAuth` | `GET_CHALLENGE` 13 và kiểm tra chữ ký bên phát hành |
| `PinCommands` | `VERIFY_PIN` 20, `CHANGE_PIN` 21, `UNBLOCK_PIN` 22 |
| `ProfileCommands` | `READ/UPDATE_PROFILE` 30/31, `READ/WRITE_PHOTO` 32/33 |
| `WalletCommands` | `TOP_UP` 40, `BUY_PASS` 43, `GET_LAST_TX` 44 |
| `TripCommands` | `TAP_IN` 41, `TAP_OUT` 42 |
| `LifecycleCommands` | `SET_STATUS` 50, `UPDATE_PARAMS` 51, `PERSONALIZE` 60, `ACTIVATE` 61 |

Hằng số (mã lệnh, mã lỗi, kích thước) nằm ở [AppletConstants.java](../card-applet/src/main/java/com/buscard/applet/AppletConstants.java) và phải khớp với `CardConstants` trong module `common`.

## 2. Dữ liệu lưu trên thẻ

Thẻ chỉ giữ **thông tin cốt lõi**, lịch sử chi tiết nằm ở Backend.

| Nhóm | Nội dung |
|---|---|
| Định danh | Mã thẻ (16 byte), hạn thẻ, đối tượng ưu tiên |
| Trạng thái | `state` (INSTALLED → PERSONALIZED → ACTIVE, LOCKED, REVOKED), lý do khóa (do PIN hay do Admin) |
| Ví | Số dư (4 byte, hạn mức 10.000.000 đ), bộ đếm giao dịch `txCounter` tăng dần |
| Vé tháng | Loại (không có, một tuyến, liên tuyến), tuyến, ngày hết hạn |
| Chuyến hiện tại | Cờ đang trên xe, tuyến, trạm lên, thời gian lên |
| Bản ghi cuối | Bản ghi giao dịch gần nhất (40 byte), để gửi lại khi mất kết nối |
| Bảo mật | `OwnerPIN` (5 lần thử), salt, DEK đã bọc, cặp khóa RSA-1024 của thẻ, khóa công khai của bên phát hành |
| Hồ sơ mã hóa | Hồ sơ hành khách (≤ 192 byte) và ảnh (≤ 8288 byte), mã hóa AES-128-CBC |

Dữ liệu phiên (chuỗi thử thách, DEK đã mở, vùng tính toán tạm) nằm trong **RAM** và bị xóa mỗi khi thẻ được chọn hoặc rút ra (`clearSession()`).

## 3. Vòng đời thẻ

1. **`PERSONALIZE`** (thẻ trắng, Admin phát hành): ghi mã thẻ, hạn thẻ, đối tượng, khóa công khai của bên phát hành và PIN ban đầu. **Thẻ tự sinh cặp khóa RSA** (`genKeyPair()`), khóa riêng không bao giờ rời thẻ. Thẻ trả khóa công khai để Backend lưu.
2. **`ACTIVATE`** (cần chữ ký bên phát hành): PERSONALIZED → ACTIVE. Chỉ thẻ ACTIVE mới nạp tiền và quẹt được.
3. **`SET_STATUS`** (cần chữ ký): khóa, mở khóa, thu hồi. Thẻ bị khóa vì sai PIN thì không mở được bằng lệnh này mà phải dùng `UNBLOCK_PIN`.
4. **`UPDATE_PARAMS`** (cần chữ ký): đổi đối tượng ưu tiên, gia hạn thẻ.

## 4. PIN và hồ sơ mã hóa

Tóm tắt (chi tiết ở [PIN-VA-LUU-THONG-TIN.md](PIN-VA-LUU-THONG-TIN.md)):
- PIN dài 4–8 ký tự. Sai 5 lần thì thẻ chuyển sang LOCKED, và chỉ `UNBLOCK_PIN` có chữ ký bên phát hành mới gỡ được.
- Hồ sơ và ảnh được mã hóa bằng khóa ngẫu nhiên **DEK**. DEK được bọc bằng **KEK = SHA-256(PIN ‖ salt)**, nên phải nhập đúng PIN thì mới mở được DEK để đọc/ghi hồ sơ.
- Lệnh nhạy cảm (đọc/sửa hồ sơ, nạp tiền, mua vé tháng, đổi PIN) yêu cầu PIN. **Quẹt lên/xuống xe không cần PIN.**

## 5. Ví, vé tháng và quẹt thẻ

**Nạp tiền `TOP_UP`** (cần PIN + chữ ký bên phát hành). Dữ liệu là số tiền và thời gian. Thẻ kiểm tra hạn thẻ và hạn mức, cộng số dư rồi ghi bản ghi giao dịch.

**Mua vé tháng `BUY_PASS`** (cần PIN + chữ ký). Dữ liệu gồm loại vé, tuyến, hạn mới và giá. Backend đã kiểm tra giá và hạn trước khi ký. Thẻ kiểm tra số dư đủ, trừ tiền và ghi vé tháng.

**Quẹt lên `TAP_IN`** (không cần PIN). Máy gửi tuyến, trạm, thời gian, giá vé, tiền phạt và kiểu tuyến. **Giá vé đã được máy tính sẵn theo đối tượng ưu tiên**, thẻ chỉ trừ đúng số tiền đó.
- Nếu chuyến theo chặng trước chưa quẹt xuống thì thẻ trừ **tiền phạt** (cờ `PENALTY`).
- Nếu vé tháng còn hạn và đúng tuyến (hoặc là vé liên tuyến) thì thẻ không trừ tiền vé (cờ `PASS_USED`).
- **Tuyến đồng giá** trừ tiền ngay. **Tuyến theo chặng** chưa trừ gì, chỉ kiểm tra đủ số dư tối thiểu, rồi ghi tuyến, trạm lên, thời gian và đánh dấu "đang trên xe".
- Thẻ từ chối khi hết hạn (`6A91`), bị khóa (`6A92`), không đủ tiền (`6A90`), hoặc có vé tháng còn hạn nhưng sai tuyến (`6A94`).

**Quẹt xuống `TAP_OUT`** (tuyến theo chặng). Thẻ phải đang trên xe và đúng tuyến, nếu không thì trả `6A93`. Thẻ trừ giá theo số trạm đã đi (máy tính sẵn), hoặc miễn phí nếu vé tháng phủ **ngày lên xe**.

## 6. Giao dịch nguyên tử và bản ghi có chữ ký

- Mọi thay đổi tiền đều nằm giữa `JCSystem.beginTransaction()` và `commitTransaction()`: số dư, vé tháng, chuyến hiện tại, bộ đếm và bản ghi được cập nhật **cùng lúc hoặc không gì cả**. Mất điện giữa chừng thì thẻ quay về trạng thái cũ.
- Sau mỗi giao dịch, thẻ trả **bản ghi 40 byte** gồm mã thẻ, `txCounter`, loại, số tiền, số dư sau, tuyến, trạm, thời gian và cờ, kèm **chữ ký RSA-SHA256 của thẻ** (128 byte). Máy gửi nguyên bản ghi lên Backend. Sửa một byte là chữ ký sai, và bộ đếm tăng dần giúp phát hiện bản ghi bị giấu hoặc thẻ bị sao chép.
- `GET_LAST_TX` cho phép lấy lại bản ghi cuối nếu máy chưa kịp nhận.

## 7. Hai cơ chế chữ ký chống gian lận

| Cơ chế | Hướng | Mục đích |
|---|---|---|
| **`INTERNAL_AUTH`** | Máy gửi chuỗi thử thách ngẫu nhiên, **thẻ ký** bằng khóa riêng trên `thử thách ‖ mã thẻ ‖ txCounter` | Chứng minh thẻ là thật (thẻ giả không có khóa riêng). `P1=01` chỉ ký khi PIN đã đúng, dùng để mở phiên chủ thẻ ở Backend |
| **Chữ ký bên phát hành** | Thẻ cấp `GET_CHALLENGE` (16 byte, dùng một lần), **Backend ký** `thử thách ‖ mã thẻ ‖ INS ‖ dữ liệu`, thẻ kiểm tra bằng khóa công khai của bên phát hành | Chỉ Backend mới cho phép nạp tiền, mua vé, đổi trạng thái, mở khóa PIN. Không phát lại được chữ ký cũ vì thử thách bị hủy sau mỗi lần dùng. Sai chữ ký trả `6A96` và thẻ không đổi |
