# Danh sách việc

`[ ]` chưa xong, `[x]` xong và đã kiểm chứng. `scripts/verify.sh --final` chỉ pass khi không còn `[ ]`.

## Nền tảng
- [x] N1. jcardsim đã vá cài được bằng script; cả 4 module build; 22 test applet pass (gồm phát hiện thẻ sao chép)
- [x] N2. CLAUDE.md, agent, vòng lặp tự chạy

## Backend
- [x] B1. Đăng nhập + phân quyền ADMIN/KIOSK/TERMINAL cho mọi API; khóa issuer mã hóa khi lưu (F1, F8)
- [x] B2. Hành khách: đăng ký, tìm, sửa, ảnh; gắn thẻ với hành khách (F1, F3)
- [x] B3. Vòng đời thẻ: khóa, mở, báo mất, thu hồi, cấp lại kèm chuyển số dư; trạng thái hiệu lực gồm EXPIRED (F1)
- [x] B4. Danh sách đen: thêm, gỡ, tải về; `/sync` không ghi đè được trạng thái quản trị hay số dư (F1, F7)
- [x] B5. Đối soát: nhận giao dịch lệch thứ tự, gửi lại an toàn, phát hiện trùng bộ đếm khác nội dung, nhảy số, lệch số dư; gian lận thì tự vào danh sách đen (F8)
- [x] B6. Chuyến đi ghép từ giao dịch lên/xuống (F9)
- [x] B7. Thống kê lượt khách và doanh thu theo tuyến/ngày (F9)
- [x] B8. Nhật ký hệ thống cho mọi thao tác quản trị và sự kiện an ninh (F9)
- [x] B9. Quản lý tuyến, trạm, giá
- [x] B10. PostgreSQL (từ 2026-12-05 là CSDL duy nhất khi chạy; E2E chạy trên database PostgreSQL tạm)

## Desktop
- [x] D1. Tách nghiệp vụ khỏi Swing (service có test với JCardSim); đăng nhập theo vai trò
- [x] D2. Admin: đăng ký hành khách, phát hành, khóa, báo mất không cần thẻ, cấp lại chuyển số dư, thu hồi, danh sách đen
- [x] D3. Hồ sơ: ghi lại từ Backend sau khi reset PIN; ảnh không ghi nhầm sang thẻ khác
- [x] D4. Ví: xem lịch sử tại máy bán vé, cảnh báo số dư thấp ở cả máy bán vé và máy quẹt
- [x] D5. Máy quẹt: tiền phạt theo tuyến trước có giảm giá; quẹt xuống cũng xác thực RSA + danh sách đen; offline từ chối thẻ chưa biết; luôn hiện số dư
- [x] D6. Vé tháng: chỉ cộng dồn khi cùng loại và cùng tuyến; đổi loại thì tính từ hôm nay và có xác nhận
- [x] D7. Hàng đợi offline tự đồng bộ định kỳ, đúng thứ tự, không làm mất giao dịch
- [x] D8. Màn hình thống kê, chuyến đi, nhật ký, cảnh báo gian lận, quản lý tuyến giá
- [x] D9. Tách tab Admin khỏi Máy bán vé theo vai trò

## Sửa sau rà soát
- [x] S1. Backend: mọi TOP_UP phải khớp một phiếu đã ký chưa dùng; TRANSFER chỉ có hiệu lực một lần
- [x] S2. Backend + Desktop: gắn hành khách cho thẻ chưa có hành khách (`PUT /api/cards/{id}/passenger`)
- [x] S3. Máy quẹt: vé tháng còn hạn nhưng sai tuyến thì từ chối kèm thông báo; chỉ trừ ví khi hành khách chọn trả bằng số dư
- [x] S4. Desktop: 429 báo đúng là tài khoản tạm khóa

- [x] S5. Applet + common: sửa 12 lỗi T1 tìm ra (tràn số phí phạt, khóa PIN bị gỡ qua khóa/mở admin, UNBLOCK kích hoạt thẻ, phạt theo ngày quẹt mới, cờ vé tháng sai, ...); 23 test đỏ phải xanh
- [x] S6. Backend + Desktop: thích ứng thay đổi giao thức của S5 (GET_LAST_TX thẻ chưa có giao dịch, cờ PASS_USED chỉ cho lượt hiện tại)

- [x] S7. Desktop: sửa 10 lỗi T3 tìm ra (treo vì HTTP trả dở, máy quẹt nhận bản ghi không do thẻ đã đăng ký ký, thẻ sao chép/quay lui không bị chặn khi online, ảnh hỏng khi phát hành dở, ...); 17 test đỏ phải xanh; FakeBackend đúng hợp đồng

- [x] Q1. Applet + common: BUY_PASS do issuer ký; INTERNAL_AUTH P1=01 chứng minh đã nhập PIN (H4: H1, M2)
- [x] Q2. Backend: phiếu BUY_PASS, đối soát giá vé (FARE_MISMATCH, PASS_NOT_FOUND), phiên chủ thẻ cho KIOSK, đổi đối tượng lan sang thẻ, báo gian lận từ máy quẹt, bỏ AUTO_SERVER (H4: H1, H2, M1, M2, M3, L1)
- [x] Q3. Desktop: mua vé qua chữ ký issuer, phiên chủ thẻ ở máy bán vé, giá theo đối tượng Backend + ghi lại chip, báo gian lận khi phát hiện thẻ quay lui (H4)

- [x] Q4. Backend: sửa lỗi kiểm định lại (N1 lỗ hổng bộ đếm tắt kiểm tra giá; N2 nâng đối tượng làm thẻ trung thực vào FRAUD; N3 vé tháng ngày tương lai; L2; L3 phiên chủ thẻ gắn theo phiên đăng nhập; vé không phiếu không tính doanh thu)

- [x] Q5. Backend: P1 (bản ghi bị giấu xóa chuyến theo chặng đang mở mà không bị chặn: đối chiếu số dư qua khoảng trống); P2 (dung sai đồng hồ cho ngày bắt đầu vé tháng)

- [x] Q6. Backend: lỗi kiểm định vòng 4 (M1 bản ghi ở trạm/tuyến lạ thoát FRAUD: `UNKNOWN_STOP`; M2 tăng giá tuyến làm thẻ trung thực bị FRAUD: lịch sử cấu hình tuyến)
- [x] Q7. Backend: lỗi kiểm định vòng 5 (N1 lùi thời điểm bản ghi vượt cửa sổ đối soát; N2 trạm lên/xuống ở hai phiên bản khác nhau thoát FRAUD; N3 kiểu chuyến theo một phiên bản làm thẻ trung thực bị FRAUD; N5 mã tuyến đã xóa trong báo cáo)
- [x] Q8. Desktop: nhãn tiếng Việt cho mã bất thường `UNKNOWN_STOP`, `TIME_REGRESSION`, `COUNTER_GAP_STALE`; màn hình thống kê chịu được nhiều dòng cùng ngày/tuyến
- [x] Q9. Backend: lỗi kiểm định vòng 6 (R6-1 máy quẹt chạy nhanh giờ ngày cuối vé tháng làm thẻ trung thực bị FRAUD; R6-2 quẹt xuống qua nửa đêm tới trước lượt quẹt lên làm thẻ trung thực bị FRAUD vĩnh viễn)

## Tài khoản (đặc tả 1 mở rộng và 11, thêm 2026-12-05)
- [x] A1. Backend: Admin quản lý tài khoản nhân viên (`/api/users`), bắt đổi mật khẩu lần đầu, mọi tài khoản tự đổi mật khẩu, thu hồi phiên khi khóa/đổi vai trò/đổi tuyến, luôn còn một Admin, máy quẹt gắn tuyến (`UserManagementApiTest`)
- [x] A2. Backend: tài khoản hành khách mở/đặt lại mật khẩu tại quầy bằng phiên chủ thẻ; cổng hành khách chỉ đọc thẻ của mình và tự báo mất; vai trò PASSENGER không vào được API nhân viên (`PortalApiTest`)
- [x] A3. Desktop: tab Tài khoản (Admin), đổi mật khẩu và bắt buộc đổi sau đăng nhập, máy quẹt khóa tuyến được gán, tab Tài khoản hành khách ở máy bán vé, màn hình Thẻ của tôi (`AccountAndPortalServiceTest`, `SpecPanelsTest#accountScreensFollowTheRole`)
- [x] A4. E2E `f11StaffAndPassengerAccounts` chạy với Backend thật (2026-12-05: E2E 23/23 PASS)

## Kiểm thử (agent test-writer, viết theo đặc tả)
- [x] T1. Applet + common: biên, đường từ chối, tính nguyên tử, an toàn giao thức
- [x] T2. Backend: ma trận phân quyền, đối soát, vòng đời thẻ, báo cáo
- [x] T3. Desktop: service với JCardSim, mất mạng, gián đoạn giữa chừng
- [x] T4. Mọi tính năng 1-11 có test; bảng truy vết ở `docs/TEST_MATRIX.md`

## Hoàn thiện
- [x] H1. Test E2E: Backend thật + JCardSim chạy kịch bản đầy đủ (`scripts/e2e.sh`)
- [x] H2. Ứng dụng desktop khởi động được, có ảnh chụp từng màn hình
- [x] H3. Script chạy Linux một lệnh `run-all.sh` (cả `--backend-only`, `--desktop-only`, `--stop`); README đúng thực tế
- [ ] H5. Chạy thử thật trên Windows `run-all.bat` (cả `-BackendOnly`, `-DesktopOnly`, `-Stop`) và `scripts\seed-demo.bat` sau khi chuyển sang PostgreSQL (2026-12-05: chưa có máy Windows để chạy)
- [x] H4. Agent kiểm định độc lập rà lại 10 tính năng, không còn lỗi mức cao
  - Vòng 7 (sau d7cc224): không còn lỗi cao/trung bình; verify 1154 test, E2E 22/22. Lỗi thấp còn lại (chưa sửa, cần người quyết có làm không): N7-1 applet `passValidOn` không so ngày mua vé, nên chuyến lên trước khi mua vé được miễn phạt (a) hoặc quẹt xuống miễn phí rồi Backend FRAUD (b, cần hai lỗi thao tác liên tiếp); L1–L5 vòng 4; luật số dư qua khoảng trống không xét khi bản ghi sau khoảng trống là TAP_OUT; máy quẹt nhanh giờ quá 24 giờ vào ngày cuối vé vẫn làm thẻ trung thực bị FRAUD. Xem thêm "Giới hạn đã biết" trong `docs/API.md`.
