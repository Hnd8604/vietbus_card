# Danh sách việc

`[ ]` chưa xong, `[x]` xong và đã kiểm chứng. `scripts/verify.sh --final` chỉ pass khi không còn `[ ]`.

## Nền tảng
- [x] N1. jcardsim đã vá cài được bằng script; cả 4 module build; 22 test applet pass (gồm phát hiện thẻ sao chép)
- [x] N2. CLAUDE.md, agent, vòng lặp tự chạy

## Backend
- [ ] B1. Đăng nhập + phân quyền ADMIN/KIOSK/TERMINAL cho mọi API; khóa issuer mã hóa khi lưu (F1, F8)
- [ ] B2. Hành khách: đăng ký, tìm, sửa, ảnh; gắn thẻ với hành khách (F1, F3)
- [ ] B3. Vòng đời thẻ: khóa, mở, báo mất, thu hồi, cấp lại kèm chuyển số dư; trạng thái hiệu lực gồm EXPIRED (F1)
- [ ] B4. Danh sách đen: thêm, gỡ, tải về; `/sync` không ghi đè được trạng thái quản trị hay số dư (F1, F7)
- [ ] B5. Đối soát: nhận giao dịch lệch thứ tự, gửi lại an toàn, phát hiện trùng bộ đếm khác nội dung, nhảy số, lệch số dư; gian lận thì tự vào danh sách đen (F8)
- [ ] B6. Chuyến đi ghép từ giao dịch lên/xuống (F9)
- [ ] B7. Thống kê lượt khách và doanh thu theo tuyến/ngày (F9)
- [ ] B8. Nhật ký hệ thống cho mọi thao tác quản trị và sự kiện an ninh (F9)
- [ ] B9. Quản lý tuyến, trạm, giá
- [ ] B10. Profile PostgreSQL

## Desktop
- [ ] D1. Tách nghiệp vụ khỏi Swing (service có test với JCardSim); đăng nhập theo vai trò
- [ ] D2. Admin: đăng ký hành khách, phát hành, khóa, báo mất không cần thẻ, cấp lại chuyển số dư, thu hồi, danh sách đen
- [ ] D3. Hồ sơ: ghi lại từ Backend sau khi reset PIN; ảnh không ghi nhầm sang thẻ khác
- [ ] D4. Ví: xem lịch sử tại máy bán vé, cảnh báo số dư thấp ở cả máy bán vé và máy quẹt
- [ ] D5. Máy quẹt: tiền phạt theo tuyến trước có giảm giá; quẹt xuống cũng xác thực RSA + danh sách đen; offline từ chối thẻ chưa biết; luôn hiện số dư
- [ ] D6. Vé tháng: chỉ cộng dồn khi cùng loại và cùng tuyến; đổi loại thì tính từ hôm nay và có xác nhận
- [ ] D7. Hàng đợi offline tự đồng bộ định kỳ, đúng thứ tự, không làm mất giao dịch
- [ ] D8. Màn hình thống kê, chuyến đi, nhật ký, cảnh báo gian lận, quản lý tuyến giá
- [ ] D9. Tách tab Admin khỏi Máy bán vé theo vai trò

## Kiểm thử (agent test-writer, viết theo đặc tả)
- [ ] T1. Applet + common: biên, đường từ chối, tính nguyên tử, an toàn giao thức
- [ ] T2. Backend: ma trận phân quyền, đối soát, vòng đời thẻ, báo cáo
- [ ] T3. Desktop: service với JCardSim, mất mạng, gián đoạn giữa chừng
- [ ] T4. Mọi tính năng 1-10 có test; bảng truy vết ở `docs/TEST_MATRIX.md`

## Hoàn thiện
- [ ] H1. Test E2E: Backend thật + JCardSim chạy kịch bản đầy đủ (`scripts/e2e.sh`)
- [ ] H2. Ứng dụng desktop khởi động được, có ảnh chụp từng màn hình
- [ ] H3. Script chạy Linux (`run-backend.sh`, `run-desktop.sh`) và Windows; README đúng thực tế
- [ ] H4. Agent kiểm định độc lập rà lại 10 tính năng, không còn lỗi mức cao
