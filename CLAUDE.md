# VietBus Card: xây dựng thẻ xe buýt sử dụng smart card

## Đặc tả (nguồn chuẩn, không tự ý thu hẹp)

1. **Phát hành & quản lý thẻ (Admin):** Đăng ký hành khách, phát hành, kích hoạt, khóa, cấp lại và thu hồi thẻ. Quản lý trạng thái thẻ (hoạt động, hết hạn, bị khóa, báo mất) và danh sách đen thẻ gian lận. Admin quản lý tài khoản nhân viên (tạo, sửa vai trò, khóa, đặt lại mật khẩu); tài khoản máy quẹt gắn với tuyến; mọi tài khoản tự đổi được mật khẩu.
2. **Xác thực thẻ bằng PIN:** Cho phép đổi PIN, giới hạn 5 lần nhập sai thì khóa thẻ. PIN chỉ yêu cầu khi thao tác nhạy cảm (xem/sửa thông tin, mua vé tháng, nạp tiền), còn quẹt thẻ lên xe không cần PIN để đảm bảo tốc độ.
3. **Quản lý thông tin hành khách:** Lưu mã thẻ, họ tên, ngày sinh, số điện thoại, ảnh và đối tượng ưu tiên (HSSV, người cao tuổi, người khuyết tật), được mã hóa AES với khóa tạo từ PIN. Cho phép xem và cập nhật sau khi xác thực PIN.
4. **Ví điện tử trả trước:** Nạp tiền tại quầy hoặc máy bán vé, kiểm tra số dư và lịch sử giao dịch. Mọi giao dịch nạp/trừ tiền thực hiện nguyên tử trên chip, cảnh báo khi số dư thấp.
5. **Quẹt thẻ lên/xuống xe:** Khi lên xe, thẻ ghi nhận mã tuyến, trạm lên và thời gian. Tuyến tính theo lượt trừ tiền ngay, tuyến tính theo chặng trừ tiền khi quẹt xuống dựa trên số trạm đã đi. Tự động giảm giá theo đối tượng ưu tiên.
6. **Vé tháng:** Dùng số dư để mua hoặc gia hạn vé tháng theo một tuyến hoặc liên tuyến, tự động trừ tiền và cộng thời hạn. Khi vé còn hạn, quẹt thẻ chỉ ghi lượt đi, không trừ tiền.
7. **Kiểm tra hợp lệ khi quẹt:** Từ chối thẻ hết hạn, bị khóa, nằm trong danh sách đen, không đủ số dư hoặc vé tháng không đúng tuyến. Hiển thị thông báo và số dư còn lại cho hành khách.
8. **Bảo mật chống gian lận:** Thẻ tự sinh cặp khóa RSA, khóa riêng lưu trong Applet và không rời thẻ. Mỗi lần quẹt, máy đọc gửi chuỗi thử thách để thẻ ký, chống thẻ giả mạo/sao chép. Các giao dịch được ký số để Backend đối soát.
9. **Thống kê & báo cáo:** Lưu lịch sử chuyến đi, thống kê lượt khách và doanh thu theo tuyến, theo ngày. Admin xem nhật ký hoạt động hệ thống.
10. **Giao tiếp ứng dụng:** Ứng dụng Desktop mô phỏng máy bán vé và máy quẹt trên xe, giao tiếp với thẻ (JCardSim) qua APDU. Thẻ chỉ lưu thông tin cốt lõi, lịch sử chi tiết lưu ở Backend.
11. **Tài khoản hành khách:** Hành khách đăng ký tài khoản và liên kết với thẻ tại quầy bằng PIN (thẻ ký xác nhận). Sau khi đăng nhập, hành khách xem được số dư theo lần đồng bộ gần nhất, lịch sử chuyến đi và giao dịch, hạn vé tháng, và tự báo mất để khóa thẻ ngay. Tài khoản không được thay đổi số dư hay mua vé; các thao tác đó vẫn phải có thẻ và PIN.

## Cấu trúc
- `card-applet`: `BusCardApplet`, Java Card 3.0.5 classic (chỉ byte/short, không cấp phát sau install).
- `common`: giao thức phía host (APDU, bản ghi giao dịch, RSA). Hằng số phải khớp với applet.
- `backend`: Spring Boot 3 / Java 21 / JPA. CSDL PostgreSQL (`scripts/db.sh up` bật bằng docker compose); H2 trong RAM chỉ dùng cho test tự động.
- `desktop`: Swing + FlatLaf + jcardsim. Nghiệp vụ nằm trong lớp service không phụ thuộc Swing để test được.

## Lệnh
- Cài jcardsim (một lần mỗi máy): `scripts/setup-jcardsim.sh`. **Bắt buộc bản vá `3.0.5-vietbus`**: bản gốc sinh cùng một khóa RSA cho mọi thẻ.
- Kiểm tra đầy đủ: `scripts/verify.sh`; kèm điều kiện hoàn thành: `scripts/verify.sh --final`.
- Một module: `mvn -o -q -pl backend test` (chạy `mvn -q install -DskipTests -pl common,card-applet -am` nếu vừa sửa hai module đó).

## Quy tắc
- Việc cần làm ở `docs/TASKS.md`, hợp đồng REST ở `docs/API.md`. Đổi API thì sửa `docs/API.md` cùng lúc.
- Chỉ đánh `[x]` khi có test tự động hoặc bằng chứng chạy thật. Không xóa, nới lỏng hay bỏ qua test để cho pass.
- Giao diện, thông báo, comment và Javadoc tiếng Việt; tên định danh trong mã nguồn tiếng Anh.
- Số dư và txCounter ở Backend chỉ đổi theo bản ghi có chữ ký thẻ, không theo số liệu client tự khai.
- Repo chỉ có nhánh `main`: commit thẳng lên `main` và được phép push lên `origin`.
- Không commit bí mật, `lib/api_classic.jar`, `cards/`, `data/`.
