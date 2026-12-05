# PIN và lưu thông tin hành khách trên thẻ

## 1. PIN: tạo, đổi, kiểm tra, giới hạn số lần sai

**Lưu trữ.** PIN nằm trong đối tượng `OwnerPIN` của Java Card ([BusCardApplet.java](../card-applet/src/main/java/com/buscard/applet/BusCardApplet.java)), khởi tạo với `PIN_TRY_LIMIT = 5` và độ dài tối đa 8. PIN phải dài 4–8 ký tự (`checkPinLength`). `OwnerPIN` giữ PIN trong bộ nhớ an toàn của thẻ và tự đếm số lần thử còn lại, nên không lệnh APDU nào đọc được PIN ra ngoài.

**Tạo PIN (lúc phát hành).** Admin gửi lệnh `PERSONALIZE` kèm mã thẻ, hạn thẻ, đối tượng, khóa công khai của bên phát hành và PIN ban đầu ([LifecycleCommands.java](../card-applet/src/main/java/com/buscard/applet/LifecycleCommands.java)). Thẻ gọi `resetPinAndDataKey`, hàm này làm ba việc:

- ghi PIN vào `OwnerPIN`;
- sinh `salt` ngẫu nhiên 16 byte và một khóa dữ liệu ngẫu nhiên **DEK** (AES-128);
- bọc DEK bằng **KEK = SHA-256(PIN ‖ salt)**, lấy 16 byte đầu, rồi lưu bản đã bọc `wrappedDek`. Trên thẻ không còn bản DEK gốc nào.

**Kiểm tra PIN (`VERIFY_PIN`, INS 0x20)** ([PinCommands.java](../card-applet/src/main/java/com/buscard/applet/PinCommands.java)):

1. Từ chối ngay nếu thẻ bị khóa hoặc thu hồi, hoặc số lần thử còn lại đã về 0 (`6983`).
2. Gọi `pin.check(...)`. Nếu sai, thẻ trả `63Cx`, trong đó x là số lần còn lại, để máy hiển thị "còn x lần".
3. Lần sai thứ 5: trong một giao dịch nguyên tử, thẻ chuyển sang `ST_LOCKED` với `lockReason = LOCK_PIN` và trả `6983`.
4. Nếu đúng, bộ đếm được reset về 5, thẻ suy ra KEK từ PIN, giải bọc DEK vào RAM (khóa loại `TRANSIENT_DESELECT`) rồi bật cờ phiên `flags[1]`.

**Phạm vi phiên.** Mọi lệnh nhạy cảm (đọc/sửa hồ sơ, ảnh, đổi PIN, mua vé tháng…) đều gọi `requirePin()`. Hàm này yêu cầu cả `pin.isValidated()` lẫn cờ DEK đã mở. Khi rút thẻ hoặc deselect, `clearSession()` xóa trạng thái PIN, DEK, KEK và vùng nhớ tạm. Lệnh quẹt lên/xuống xe (`TAP_IN`/`TAP_OUT`) **không** gọi `requirePin()` để quẹt được nhanh.

**Đổi PIN (`CHANGE_PIN`, 0x21).** Lệnh này cần PIN cũ đã xác thực trong phiên. Thẻ lấy DEK đang mở, rồi trong một giao dịch nguyên tử ghi PIN mới, sinh salt mới và bọc lại **cùng DEK đó** bằng KEK mới. Vì DEK giữ nguyên nên hồ sơ và ảnh không phải mã hóa lại và vẫn đọc được.

**Mở khóa PIN (`UNBLOCK_PIN`, 0x22).** Khi bị khóa do sai 5 lần, chỉ lệnh này gỡ được khóa, lệnh mở khóa thường thì không. Lệnh phải **có chữ ký RSA của bên phát hành** (Admin). Thẻ đặt PIN mới và sinh DEK mới. Không có PIN cũ thì không giải được dữ liệu cũ, nên hồ sơ và ảnh bị xóa và Admin ghi lại từ Backend. Sau đó thẻ quay về trạng thái trước khi bị khóa.

## 2. Lưu thông tin hành khách lên thẻ

**Định dạng.** Phía host, [PassengerProfile.java](../common/src/main/java/com/buscard/common/PassengerProfile.java) mã hóa hồ sơ thành chuỗi **TLV** (tag, độ dài, giá trị), tối đa 192 byte:

| Tag | Nội dung | Kiểu |
|---|---|---|
| 01 | Họ tên | UTF-8 |
| 02 | Ngày sinh | 4 byte |
| 03 | Số điện thoại | ASCII |
| 04 | Đối tượng ưu tiên (HSSV, cao tuổi, khuyết tật) | 1 byte |

Mã thẻ, hạn thẻ và đối tượng (dùng khi tính giá lúc quẹt) được lưu thêm dạng rõ ở các trường riêng khi personalize, vì lúc quẹt không có PIN để giải mã.

**Ghi hồ sơ (`UPDATE_PROFILE`, 0x31)** ([ProfileCommands.java](../card-applet/src/main/java/com/buscard/applet/ProfileCommands.java)): thẻ yêu cầu PIN, kiểm tra độ dài 1–192 byte và đệm dữ liệu cho đủ bội số 16. Sau đó thẻ sinh **IV ngẫu nhiên** mới và mã hóa **AES-128-CBC bằng DEK**. IV, bản mã và độ dài được ghi trong một `beginTransaction/commitTransaction`. Nếu mất điện giữa chừng, thẻ giữ nguyên hồ sơ cũ, không bao giờ còn hồ sơ ghi dở.

**Đọc hồ sơ (`READ_PROFILE`, 0x30):** thẻ yêu cầu PIN, giải mã bằng DEK vào vùng nhớ tạm, gửi đúng `profileLen` byte về máy rồi xóa vùng tạm.

**Ảnh (`WRITE_PHOTO`/`READ_PHOTO`, 0x33/0x32).** Ảnh tối đa 8288 byte, lớn hơn một APDU, nên được chia thành tối đa 37 khối 224 byte, gửi theo chỉ số khối ở P1P2. Khối 0 sinh `photoIv` mới. Các khối phải ghi tuần tự, và IV của mỗi khối là `photoIv` XOR với chỉ số khối, nên đọc riêng từng khối vẫn giải mã được.

**Vì sao "khóa tạo từ PIN" lại qua hai lớp (KEK bọc DEK)?** Dữ liệu được mã hóa bằng DEK ngẫu nhiên, còn PIN chỉ dùng để bọc DEK. Thiết kế này đáp ứng yêu cầu "AES với khóa tạo từ PIN" trong đặc tả và có ba lợi ích:

- Đổi PIN chỉ cần bọc lại 16 byte, không phải mã hóa lại hồ sơ và ảnh.
- Không biết PIN thì không giải được dữ liệu, kể cả khi đọc được bộ nhớ EEPROM.
- Salt ngẫu nhiên làm cho hai thẻ cùng PIN vẫn có KEK khác nhau.
