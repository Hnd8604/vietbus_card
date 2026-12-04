# Các chức năng của VietBus Card

Tài liệu mô tả 10 chức năng theo đặc tả trong `CLAUDE.md`: mỗi chức năng làm gì, chạy ở đâu (thẻ, Desktop, Backend) và thao tác trên giao diện. Chi tiết lệnh APDU xem [LUONG-APPLET.md](LUONG-APPLET.md), hợp đồng REST xem [API.md](API.md).

## Tổng quan vai trò

| Vai trò | Màn hình trên Desktop |
|---|---|
| **ADMIN** | Quản trị thẻ, Hành khách và thẻ, Danh sách đen, Báo cáo, Chuyến đi, Nhật ký hệ thống, Cảnh báo gian lận, Tuyến và giá (và mọi màn hình khác) |
| **KIOSK** (máy bán vé) | Nạp tiền, mua/gia hạn vé tháng, đổi PIN, xem/sửa hồ sơ, lịch sử giao dịch và chuyến đi |
| **TERMINAL** (máy quẹt trên xe) | Quẹt lên/xuống, nút "Trả bằng số dư" khi vé tháng sai tuyến |
| Mọi vai trò | Hàng đợi và APDU |

---

## 1. Phát hành và quản lý thẻ (Admin)

**Mục đích:** đăng ký hành khách, phát hành, kích hoạt, khóa, cấp lại, thu hồi thẻ; quản lý trạng thái và danh sách đen.

| Thao tác | Nơi thực hiện | Ghi chú |
|---|---|---|
| Đăng ký hành khách | *Hành khách và thẻ* | Họ tên, ngày sinh, SĐT, đối tượng, ảnh (JPEG ≤ 8 KB) |
| Phát hành + kích hoạt | *Quản trị thẻ* (cắm thẻ trắng) | PERSONALIZE (thẻ tự sinh RSA) → đăng ký khóa công khai lên Backend → ACTIVATE (issuer ký) → ghi hồ sơ mã hóa |
| Tiếp tục phát hành dở | *Quản trị thẻ* | Rút thẻ giữa chừng: phiếu phát hành dở được lưu, bấm tiếp tục |
| Khóa / mở khóa | *Thẻ đã phát hành* | Có thể không cần cắm thẻ; chip được cập nhật ở lần tiếp xúc sau (SET_STATUS) |
| Báo mất / hủy báo mất | *Thẻ đã phát hành* | Báo mất tự thêm vào danh sách đen |
| Thu hồi | *Thẻ đã phát hành* | Không hoàn tác được; tự vào danh sách đen |
| Cấp lại | *Cấp lại...* | Thẻ cũ thành `REPLACED`, vào danh sách đen; số dư đã đối soát và vé tháng còn hạn chuyển sang thẻ mới bằng lệnh TOP_UP / BUY_PASS có mục đích `TRANSFER` |
| Gia hạn thẻ, đổi đối tượng | *Quản trị thẻ* | UPDATE_PARAMS do issuer ký |
| Danh sách đen | *Danh sách đen* | Nguồn: `MANUAL`, `LOST`, `REVOKED`, `REPLACED`, `FRAUD` |

**Trạng thái thẻ** hiển thị (Backend tính): `NOT_ACTIVATED`, `ACTIVE`, `EXPIRED`, `LOCKED`, `LOST`, `REVOKED`, `REPLACED`. Trạng thái trên chip: `INSTALLED → PERSONALIZED → ACTIVE ⇄ LOCKED → REVOKED`.

## 2. Xác thực thẻ bằng PIN

- PIN 4–8 chữ số, đặt khi phát hành. Đổi PIN ở *Máy bán vé → Đổi mã PIN* (cần PIN cũ).
- Sai **5 lần** ⇒ chip tự khóa (`LOCKED`, lý do PIN), Backend được báo ngay. Chỉ Admin mở được bằng *Đặt lại PIN, ghi lại hồ sơ* (lệnh UNBLOCK_PIN do issuer ký).
- PIN **chỉ** hỏi ở thao tác nhạy cảm: xem/sửa hồ sơ, nạp tiền, mua vé tháng, xem lịch sử. **Quẹt thẻ lên/xuống xe không hỏi PIN.**
- PIN được kiểm tra trên chip (`OwnerPIN`); phiên PIN kết thúc khi chọn lại applet, rút thẻ hoặc nhập sai.
- Phía Backend: máy bán vé chỉ đọc được dữ liệu cá nhân khi có **phiên chủ thẻ**, mở bằng chữ ký `INTERNAL_AUTH P1=01` của thẻ (chỉ ký được khi PIN đã nhập đúng).

## 3. Quản lý thông tin hành khách

- Trên chip lưu: mã thẻ, họ tên, ngày sinh, SĐT, ảnh, đối tượng ưu tiên (HSSV, người cao tuổi, người khuyết tật).
- Hồ sơ (≤ 192 byte) và ảnh (≤ 8.288 byte) được **mã hóa AES-128-CBC** bằng khóa dữ liệu DEK ngẫu nhiên; DEK được bọc bằng `KEK = SHA-256(PIN ‖ salt)[0..16]`. Không có PIN thì không đọc được.
- Đổi PIN chỉ bọc lại DEK, hồ sơ giữ nguyên. Admin đặt lại PIN ⇒ DEK mới, hồ sơ cũ bị xóa và được ghi lại từ dữ liệu hành khách ở Backend.
- Thao tác: *Máy bán vé → Hồ sơ hành khách → Nhập PIN để xem hồ sơ*, sửa, chọn ảnh, lưu (ghi lên chip và Backend).

## 4. Ví điện tử trả trước

- **Nạp tiền** tại máy bán vé: cần PIN + chữ ký issuer (Backend ký trên thử thách của thẻ). Mỗi lần nạp 1.000–5.000.000 đ; số dư tối đa 10.000.000 đ (thẻ từ chối `6A95` khi vượt).
- **Kiểm tra số dư** (đọc công khai bằng GET_INFO) và **lịch sử giao dịch** (sau khi nhập PIN, lấy từ Backend).
- Mọi thao tác cộng/trừ tiền thực hiện **nguyên tử** trong `JCSystem.beginTransaction()/commitTransaction()` trên chip: số dư, bộ đếm và bản ghi giao dịch cùng đổi hoặc cùng không đổi.
- **Cảnh báo số dư thấp** (dưới 20.000 đ) ở máy bán vé và máy quẹt.
- Nạp bị gián đoạn (không rõ thẻ đã ghi chưa): máy kiểm tra bộ đếm của thẻ trước khi cho nạp lại.

## 5. Quẹt thẻ lên/xuống xe

- Khi lên xe, thẻ ghi **mã tuyến, trạm lên, thời gian** vào bản ghi chuyến hiện tại.
- **Tuyến đồng giá** (01, 32): trừ tiền ngay khi lên; không cần quẹt xuống.
- **Tuyến theo chặng** (86): khi lên chỉ kiểm tra số dư tối thiểu (giá mở cửa); khi xuống trừ `giá mở cửa + số trạm × giá mỗi trạm`, tối đa bằng giá trần của tuyến.
- **Giảm giá theo đối tượng:** HSSV giảm 50 %; người cao tuổi và người khuyết tật miễn phí. Đối tượng lấy theo Backend (Admin có thể vừa đổi) rồi đến chip.
- **Quên quẹt xuống** chuyến theo chặng: lần quẹt lên sau bị thu thêm giá tối đa của tuyến cũ (cờ `PENALTY`).
- Thẻ hết hạn vẫn được quẹt xuống để đóng chuyến đang đi, nhưng không được lên chuyến mới.

## 6. Vé tháng

- Mua tại máy bán vé bằng số dư: **một tuyến** hoặc **liên tuyến**. Cần Backend online (Backend tính giá theo đối tượng của thẻ và ký lệnh BUY_PASS).
- Cùng loại, cùng tuyến với vé đang còn hạn ⇒ **cộng dồn 30 ngày**. Đổi loại/tuyến ⇒ tính 30 ngày từ hôm nay, mất phần còn lại, phải xác nhận.
- Khi vé còn hạn và phủ tuyến: quẹt chỉ ghi lượt đi (cờ `PASS_USED`), **không trừ tiền**.
- Chuyến theo chặng xét vé theo **ngày lên xe**: lên trong ngày cuối của vé, xuống sau nửa đêm vẫn miễn phí.

## 7. Kiểm tra hợp lệ khi quẹt

Máy quẹt và thẻ cùng kiểm tra; bị từ chối khi:

| Lý do | Ai phát hiện | Thông báo / mã |
|---|---|---|
| Thẻ hết hạn | Thẻ (`6A91`) + máy | "Thẻ đã hết hạn từ ..." |
| Thẻ bị khóa / thu hồi | Thẻ (`6A92`) + Backend | "Thẻ không hoạt động..." |
| Trong danh sách đen | Máy (Backend hoặc bản đệm) | "Thẻ nằm trong danh sách đen"; máy online khóa luôn chip |
| Không đủ số dư | Thẻ (`6A90`) | Kèm số tiền cần tối thiểu |
| Vé tháng sai tuyến | Máy + thẻ (`6A94`) | Hành khách chọn **"Trả bằng số dư"** nếu muốn |
| Thẻ giả / sao chép | Máy (chữ ký RSA, bộ đếm) | "Phát hiện thẻ giả mạo hoặc sao chép" |

Màn hình luôn hiển thị **số dư còn lại** của thẻ, kể cả khi từ chối.

## 8. Bảo mật chống gian lận

- **RSA sinh trên thẻ** (1024 bit, lúc PERSONALIZE). Không có lệnh nào xuất khóa riêng.
- **Thử thách – ký** mỗi lần quẹt: máy gửi chuỗi ngẫu nhiên, thẻ ký `challenge ‖ cardId ‖ txCounter` (INTERNAL_AUTH). Máy chỉ tin khóa công khai đã đăng ký ở Backend, không tin khóa thẻ tự khai.
- **Chống sao chép/quay lui:** bộ đếm giao dịch `txCounter` chỉ tăng; thẻ có bộ đếm nhỏ hơn bộ đếm Backend (hoặc máy đã thấy) bị chặn.
- **Lệnh issuer:** nạp tiền, mua vé, khóa/mở, đổi tham số, mở PIN đều phải có chữ ký của Backend trên thử thách dùng một lần của thẻ.
- **Giao dịch ký số:** mọi lệnh đổi số dư trả bản ghi 40 byte + chữ ký thẻ. Backend đối soát: chữ ký, bộ đếm liền kề, số dư liền kề, giá vé, phiếu nạp/mua vé, thời gian. Bất thường được gắn cờ (`BALANCE_MISMATCH`, `UNAUTHORIZED_TOP_UP`, `FARE_MISMATCH`, `PASS_NOT_FOUND`...), trường hợp nặng tự đưa thẻ vào danh sách đen `FRAUD`. Xem ở tab *Cảnh báo gian lận*.
- Số dư và bộ đếm ở Backend **chỉ** đổi theo bản ghi có chữ ký thẻ.

## 9. Thống kê và báo cáo

- **Chuyến đi:** lịch sử từng chuyến (trạm lên/xuống, số trạm, giá, phạt, dùng vé tháng, trạng thái `COMPLETED|OPEN|UNCLOSED`).
- **Báo cáo:** lượt khách và doanh thu theo tuyến, theo ngày (biểu đồ cột chồng); tổng hợp: lượt đi, doanh thu vé lượt / phạt / vé tháng, tổng nạp, số thẻ hoạt động, số thẻ trong danh sách đen, số bất thường.
- **Nhật ký hệ thống:** đăng nhập, phát hành, ký lệnh issuer, khóa/mở thẻ... lọc theo thời gian, hành động.

## 10. Giao tiếp ứng dụng (APDU)

- Ứng dụng Desktop mô phỏng **máy bán vé** và **máy quẹt trên xe**, giao tiếp với thẻ JCardSim qua APDU (`CLA = 0x80`, AID `F04255534341524401`).
- Có nhiều khe thẻ ảo (Slot 1–3...), trạng thái thẻ được lưu giữa các lần chạy.
- Tab *Hàng đợi và APDU* hiện từng lệnh APDU (đã che PIN, hồ sơ, ảnh), giao dịch chờ đồng bộ và giao dịch bị từ chối.
- **Ngoại tuyến:** máy quẹt vẫn chạy khi mất Backend, chỉ nhận thẻ máy đó đã từng xác minh online; giao dịch xếp hàng đợi và gửi khi có mạng.
- Thẻ chỉ lưu thông tin cốt lõi (trạng thái, số dư, vé tháng, chuyến hiện tại, bản ghi cuối, hồ sơ mã hóa); lịch sử chi tiết lưu ở Backend.
