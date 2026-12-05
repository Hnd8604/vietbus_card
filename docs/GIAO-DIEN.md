# Giao diện ứng dụng Desktop

Ứng dụng Desktop (module `desktop`, Swing + FlatLaf) mô phỏng ba loại thiết bị: **máy quản trị (Admin)**, **máy bán vé** và **máy quẹt trên xe**. Ứng dụng nói chuyện với thẻ (JCardSim hoặc đầu đọc PC/SC thật) bằng APDU và với Backend bằng REST. Giao diện chỉ hiển thị và nhận thao tác. Nghiệp vụ nằm trong các lớp `service/` (`KioskService`, `TerminalService`, `AdminService`…), không phụ thuộc Swing, nên test tự động được.

## 1. Bố cục chung

**Đăng nhập** ([LoginPanel.java](../desktop/src/main/java/com/buscard/desktop/ui/LoginPanel.java), ảnh `01-dang-nhap.png`). Màn hình này nhận địa chỉ máy chủ, tài khoản và mật khẩu. Vai trò của tài khoản (`ADMIN`, `KIOSK`, `TERMINAL`, `PASSENGER`) quyết định những tab được mở. Tài khoản đang dùng mật khẩu do Admin đặt phải đổi mật khẩu ngay sau khi đăng nhập (hủy thì quay về màn hình đăng nhập); nút *Đổi mật khẩu* ở thanh dưới dùng được mọi lúc ([PasswordFlow.java](../desktop/src/main/java/com/buscard/desktop/ui/PasswordFlow.java)). Nút *"Chạy máy quẹt ngoại tuyến"* cho phép quẹt thẻ khi không có mạng: giao dịch được xếp vào hàng đợi và gửi lên sau. Khi phiên hết hạn, form đăng nhập hiện chồng lên màn hình hiện tại và không làm mất giao dịch trong hàng đợi.

**Màn hình chính** ([MainPanel.java](../desktop/src/main/java/com/buscard/desktop/ui/MainPanel.java)) có ba vùng:

- **Trên cùng, thanh khe thẻ** ([CardSlotPanel.java](../desktop/src/main/java/com/buscard/desktop/ui/CardSlotPanel.java)). Ô *Khe cắm* chọn giữa thẻ ảo lưu file (`cards/slot_X`), thẻ ảo trong RAM và đầu đọc vật lý. Các nút *Cắm thẻ*, *Rút thẻ* và *Reset* (làm trắng thẻ ảo) đi kèm các nhãn trực tiếp: mã thẻ, trạng thái, số dư, vé tháng và *"PIN còn x/5 lần"*. "Cắm thẻ" tương đương với đưa thẻ lại gần đầu đọc.
- **Giữa, các tab dọc bên trái**, tùy vai trò (bảng ở mục 2).
- **Dưới cùng, thanh trạng thái**. Thanh này cho biết Backend đang kết nối hay mất kết nối, số giao dịch *chờ đồng bộ* và *bị từ chối*, và có các nút *Đồng bộ ngay*, *Đăng xuất*. Ứng dụng tự đồng bộ nền 20 giây một lần.

**Thẻ minh họa** ([SmartCardVisualPanel.java](../desktop/src/main/java/com/buscard/desktop/ui/SmartCardVisualPanel.java)) là hình chiếc thẻ tự vẽ, có mã thẻ, số dư, vé tháng và trạng thái (thẻ trắng, chưa cá nhân hóa, đang hoạt động…). Hình cập nhật ngay khi cắm/rút thẻ hoặc sau mỗi giao dịch.

## 2. Các tab theo vai trò

| Tab | Vai trò | Chức năng chính | Ảnh minh họa |
|---|---|---|---|
| Quản trị thẻ | Admin | Phát hành và kích hoạt thẻ trắng (chọn hành khách, mã thẻ, thời hạn, PIN ban đầu); cấp lại thẻ mất/hỏng kèm chuyển số dư và vé tháng; gia hạn, đổi đối tượng, đặt lại PIN, ghi lại hồ sơ, thu hồi | `02-quan-tri-the.png` |
| Hành khách và thẻ | Admin | Đăng ký/sửa hành khách (có ảnh); danh sách thẻ đã phát hành với các nút Khóa, Mở khóa, Báo mất, Thu hồi, Cấp lại… (không cần cắm thẻ) | `03-hanh-khach.png`, `03b-the-da-phat-hanh.png` |
| Danh sách đen | Admin | Thêm/gỡ thẻ gian lận | `04-danh-sach-den.png` |
| Báo cáo | Admin | Lượt khách và doanh thu theo tuyến, theo ngày (bảng và biểu đồ cột chồng) | `05-bao-cao.png` |
| Chuyến đi | Admin | Lịch sử chuyến đi toàn hệ thống | `06-chuyen-di.png` |
| Nhật ký hệ thống | Admin | Nhật ký hoạt động (ai làm gì, lúc nào) | `07-nhat-ky.png` |
| Cảnh báo gian lận | Admin | Giao dịch bị gắn cờ khi đối soát chữ ký; đưa thẻ vào danh sách đen ngay tại đây | `08-canh-bao-gian-lan.png` |
| Tuyến và giá | Admin | Thêm/sửa tuyến, trạm, kiểu giá (đồng giá hoặc theo chặng) | `09-tuyen-va-gia.png` |
| Tài khoản | Admin | Thêm nhân viên, sửa họ tên/vai trò/tuyến của máy quẹt, khóa/mở, đặt lại mật khẩu; tài khoản hành khách chỉ khóa/mở ([AccountPanel.java](../desktop/src/main/java/com/buscard/desktop/ui/AccountPanel.java)) | chưa có |
| Máy bán vé | Admin, Kiosk | Nạp tiền, mua vé tháng, đổi PIN, hồ sơ, lịch sử (mục 3) | `10`–`12` |
| Máy quẹt trên xe | Admin, Terminal | Quẹt lên/xuống xe (mục 4) | `13`–`19` |
| Thẻ của tôi | Hành khách | Thẻ của mình: trạng thái, số dư đã đối soát kèm thời điểm, cảnh báo số dư thấp, vé tháng; lịch sử giao dịch và chuyến đi; *Báo mất thẻ này* (xác nhận bằng mật khẩu). Không có thanh khe thẻ ([PortalPanel.java](../desktop/src/main/java/com/buscard/desktop/ui/PortalPanel.java)) | chưa có |
| Hàng đợi và APDU | Mọi vai trò nhân viên | Hàng đợi giao dịch ngoại tuyến, giao dịch bị từ chối (gửi lại), nhật ký APDU đã che PIN và hồ sơ | `17-hang-doi-va-apdu.png` |

## 3. Máy bán vé

[KioskPanel.java](../desktop/src/main/java/com/buscard/desktop/ui/KioskPanel.java): bên trái là thẻ minh họa, bên phải là bốn tab con.

- **Nạp tiền và vé tháng.** Người dùng nhập số tiền hoặc bấm các nút chọn nhanh, rồi bấm *Nạp tiền vào thẻ*. Thẻ hỏi PIN, sau đó trừ/cộng tiền nguyên tử trên chip. Nhãn đỏ *"Số dư thấp"* hiện khi số dư dưới ngưỡng. Phần vé tháng chọn loại (một tuyến hoặc liên tuyến) và tuyến, hiện giá do Backend báo cùng ngày hết hạn mới (cộng dồn nếu vé còn hạn). Nút *Đổi mã PIN* hỏi PIN cũ, PIN mới rồi nhập lại PIN mới để xác nhận.
- **Hồ sơ hành khách.** Ban đầu chỉ có nút *Nhập PIN để xem hồ sơ*. PIN đúng thì hiện họ tên, ngày sinh, điện thoại, đối tượng và ảnh, giải mã AES ngay trên thẻ. Nút *Lưu hồ sơ (mã hóa AES trên thẻ)* ghi lên chip và Backend.
- **Lịch sử giao dịch.** Sau khi nhập PIN, tab hiện hai bảng *Giao dịch* và *Chuyến đi*. Cột trạng thái cho biết *Đã đối soát*, *Chờ đồng bộ* hay *Chữ ký sai*.
- **Tài khoản hành khách.** Nút *Nhập PIN để mở* cho biết hành khách đã có tài khoản chưa. Chưa có: hành khách tự nhập tên đăng nhập và mật khẩu rồi bấm *Tạo tài khoản*. Đã có (quên mật khẩu): nhập mật khẩu mới rồi bấm *Đặt lại mật khẩu*; các phiên đăng nhập cũ bị đăng xuất.

## 4. Máy quẹt trên xe

[TerminalPanel.java](../desktop/src/main/java/com/buscard/desktop/ui/TerminalPanel.java):

- **Cấu hình máy quẹt.** Chọn tuyến và trạm hiện tại; dòng giá vé tự hiện *"Đồng giá X"* hoặc *"Theo chặng: X + Y/trạm"*. Tài khoản máy quẹt được Admin gán tuyến thì ô tuyến bị khóa ở tuyến đó.
- Hai nút lớn **QUẸT LÊN XE** (xanh lá) và **QUẸT XUỐNG XE** (xanh dương). Lệnh quẹt **không hỏi PIN** để nhanh, nhưng thẻ phải ký chuỗi thử thách RSA để chứng minh là thẻ thật.
- **Bảng kết quả lớn** đổi màu theo kết quả:
  - *Trắng, "MỜI QUẸT THẺ"*: đang chờ thẻ.
  - *Xanh, "LÊN/XUỐNG XE THÀNH CÔNG"*: kèm số tiền bị trừ (hoặc *"Đã dùng vé tháng, không trừ tiền"*), số dư còn lại và cảnh báo số dư thấp.
  - *Đỏ, "TỪ CHỐI" / "THẺ BỊ CHẶN"*: kèm lý do (hết hạn, bị khóa, danh sách đen, không đủ tiền, vé tháng sai tuyến) và số dư.
- Khi vé tháng sai tuyến, nút *Trả bằng số dư* cho phép hành khách trả lượt đó bằng ví (ảnh `18`, `19`).

## 5. Một số điểm kỹ thuật của giao diện

- **Không treo giao diện.** [Async.java](../desktop/src/main/java/com/buscard/desktop/ui/Async.java) đưa việc thẻ và mạng ra khỏi luồng giao diện (EDT). Mọi thao tác thẻ chạy trên **một luồng `card-io` duy nhất**, nên hai lệnh APDU không bao giờ chen nhau. Gọi mạng dùng một nhóm 4 luồng `net-io`.
- **Hỏi PIN qua hộp thoại** ([Dialogs.java](../desktop/src/main/java/com/buscard/desktop/ui/Dialogs.java)), PIN không hiện trên màn hình. Nhật ký APDU che phần dữ liệu của các lệnh chứa PIN hoặc hồ sơ (`VERIFY_PIN`, `CHANGE_PIN`, `UPDATE_PROFILE`…) và phản hồi đã giải mã của `READ_PROFILE`/`READ_PHOTO` ([ApduLogMasker](../desktop/src/main/java/com/buscard/desktop/service/ApduLogMasker.java)).
- **Phân quyền ngay trên giao diện.** Vai trò nào chỉ được dựng đúng các tab của vai trò đó. Khi đổi vai trò, thẻ được rút ra và bộ lắng nghe sự kiện thẻ được xóa, để màn hình cũ không còn phản ứng với thẻ.
- **Giao diện thống nhất.** [UiTheme.java](../desktop/src/main/java/com/buscard/desktop/ui/UiTheme.java) định nghĩa màu (thành công, cảnh báo, nguy hiểm), phông chữ, nút chính/phụ/nguy hiểm và khung "section card". Toàn bộ chữ trên giao diện là tiếng Việt.
- **Ảnh chụp màn hình** của từng màn hình nằm trong [docs/screenshots/](screenshots/).
