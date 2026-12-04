# Hướng dẫn vận hành hằng ngày (Hành khách, Người bán vé, Admin)

Tài liệu mô tả quy trình sử dụng thẻ xe buýt **VietBus Card** trong thực tế hằng ngày cho từng nhóm người dùng, giúp hình dung cách hệ thống vận hành từ lúc cấp thẻ, nạp tiền, đi xe đến đối soát cuối ngày.

---

## Tổng quan mô hình hoạt động

Hệ thống hoạt động giống sự kết hợp giữa **thẻ chip trả trước** và **vé xe buýt điện tử**, gồm 3 điểm chạm chính trên giao diện Desktop:

| Vai trò | Màn hình sử dụng | Công việc chính |
|---|---|---|
| **Hành khách** | *(Tương tác qua quầy & máy quẹt)* | Cầm thẻ chip để nạp tiền, mua vé tháng và quẹt lên/xuống xe |
| **Người bán vé (`KIOSK`)** | **Máy bán vé** | Kiểm tra số dư, nạp tiền, bán/gia hạn vé tháng, hỗ trợ hồ sơ & PIN |
| **Admin (`ADMIN`)** | **Quản trị thẻ**, **Báo cáo**, **Tuyến và giá**, ... | Phát hành/khóa/cấp lại thẻ, cấu hình tuyến giá, đối soát & xử lý gian lận |

---

## 1. Hành khách (Người đi xe buýt)

### Trước khi đi xe (làm tại quầy / Máy bán vé)
- **Nhận thẻ lần đầu:** Đăng ký thông tin cá nhân và đối tượng ưu tiên (Thường, Học sinh/Sinh viên giảm 50%, Người cao tuổi / Người khuyết tật miễn phí) với Admin để được cấp thẻ chip và mã PIN ban đầu.
- **Chuẩn bị tiền hoặc vé tháng:**
  - Nếu đi ít: nạp tiền vào ví trên thẻ để trả theo từng lượt.
  - Nếu đi thường xuyên: mua **vé tháng 1 tuyến** (chỉ đi miễn phí trên tuyến đó) hoặc **vé tháng liên tuyến** (đi mọi tuyến).
  - Các thao tác **nạp tiền, mua vé tháng, xem lịch sử, xem/sửa hồ sơ** đều cần nhập **mã PIN** (riêng **xem số dư** thì không cần).

### Khi đi xe buýt hằng ngày (quẹt tại Máy quẹt trên xe — không hỏi PIN)
- **Tuyến đồng giá** (ví dụ tuyến 01, 32 — đi mấy trạm cũng một giá):
  1. Lên xe → chạm thẻ vào máy (**QUẸT LÊN XE**).
  2. Máy trừ tiền vé lượt ngay (hoặc trừ `0 đ` nếu có vé tháng hợp lệ / thuộc diện miễn phí).
  3. Đến trạm cần xuống thì xuống xe luôn, không cần quẹt lại.
- **Tuyến tính tiền theo chặng** (ví dụ tuyến 86 — đi xa trả nhiều, đi gần trả ít):
  1. Lúc lên xe → chạm thẻ (**QUẸT LÊN XE**) → máy ghi nhận trạm lên, **chưa trừ tiền**.
  2. Lúc xuống xe → chạm thẻ lần nữa (**QUẸT XUỐNG XE**) → máy tính số trạm đã đi và trừ tiền đúng chặng.
- **Các tình huống thường gặp:**
  - Thẻ có vé tháng tuyến 32 nhưng lên tuyến 01: máy báo vé tháng không áp dụng và cho chọn **Trả bằng số dư** trong ví.
  - Thẻ không đủ tiền, hết hạn, bị khóa hoặc nằm trong danh sách đen: máy từ chối cho lên xe.

---

## 2. Người bán vé / Nhân viên quầy (`KIOSK`)

Làm việc tại bến xe hoặc điểm bán vé trên màn hình **Máy bán vé**:
- **Kiểm tra thẻ:** Đưa thẻ vào đầu đọc để xem số dư, trạng thái thẻ và hạn vé tháng còn lại.
- **Nạp tiền vào thẻ:** Nhập số tiền khách đưa, nhờ khách nhập mã PIN để xác nhận cộng tiền vào chip và đồng bộ lên Backend.
- **Bán / gia hạn vé tháng:** Chọn vé 1 tuyến hoặc liên tuyến, kiểm tra giá và trừ từ số dư trên thẻ (gia hạn sẽ cộng thêm 30 ngày vào hạn hiện tại).
- **Hỗ trợ tài khoản thẻ:** Giúp khách xem lịch sử giao dịch, đổi mã PIN hoặc cập nhật hồ sơ cá nhân được mã hóa trên chip.

*(Trên xe buýt thực tế, tài xế hoặc phụ xe chỉ cần chọn đúng **Tuyến** và **Trạm hiện tại** trên **Máy quẹt trên xe**; hành khách tự quẹt thẻ khi lên/xuống.)*

---

## 3. Admin (Quản trị viên hệ thống)

Quản lý toàn bộ vòng đời thẻ, cấu hình tuyến và đối soát dữ liệu:
- **Phát hành & xử lý sự cố thẻ (`Quản trị thẻ`, `Hành khách và thẻ`):**
  - Tạo hồ sơ hành khách và phát hành thẻ mới từ thẻ trắng.
  - **Đặt lại PIN:** Khi khách nhập sai PIN quá 5 lần khiến thẻ bị khóa, Admin mở khóa, đặt PIN mới và ghi lại hồ sơ lên thẻ.
  - **Khóa thẻ / Cấp lại thẻ:** Khi khách báo mất hoặc nghi lộ/sao chép thẻ, Admin khóa thẻ cũ (đưa vào **Danh sách đen**) và cấp lại thẻ mới (chuyển số dư và vé tháng còn hạn sang thẻ mới).
- **Cấu hình tuyến & giá vé (`Tuyến và giá`):** Thêm/sửa tuyến xe, thứ tự trạm, giá vé lượt (đồng giá hoặc theo chặng) và giá vé tháng.
- **Giám sát, báo cáo & đồng bộ (`Báo cáo`, `Chuyến đi`, `Cảnh báo gian lận`, `Hàng đợi và APDU`):**
  - Xem báo cáo lượt khách và doanh thu theo ngày/tuyến.
  - Theo dõi cảnh báo gian lận (phát hiện thẻ sao chép qua chữ ký số và bộ đếm giao dịch).
  - Theo dõi đồng bộ ngoại tuyến: khi máy quẹt mất mạng, giao dịch được lưu vào hàng đợi cục bộ; khi có mạng trở lại, hệ thống tự đồng bộ hoặc người dùng bấm nút **Đồng bộ ngay** ở thanh trạng thái để đẩy giao dịch lên Backend và làm mới dữ liệu.

