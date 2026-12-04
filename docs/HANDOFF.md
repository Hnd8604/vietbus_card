# Điểm dừng (2026-12-03)

Phiên mới: đọc file này, `docs/TASKS.md`, rồi làm theo `.claude/skills/hoan-thanh/SKILL.md`.

## Trạng thái
- Mọi việc trong `docs/TASKS.md` đã xong và commit, gồm H4.
- Kiểm định độc lập chạy 7 vòng; vòng 7 (sau Q9, commit d7cc224) không còn lỗi cao/trung bình.
- `scripts/verify.sh --final`: PASS (1154 test, E2E 22/22, không còn việc mở).

## Lỗi thấp còn lại (chưa sửa)
- N7-1: applet `passValidOn` (`BusCardApplet.java`) chỉ so ngày hết hạn, không so ngày mua: chuyến lên trước khi mua vé được miễn phạt, hoặc quẹt xuống miễn phí rồi Backend gắn FRAUD. Sửa cần đổi applet (lưu ngày mua) + common + test T1.
- L1–L5 vòng 4, các mục "Giới hạn đã biết" trong `docs/API.md`.

## Quyết định đã chốt
- Commit trên `feature/complete-system`; được phép push lên `origin` và đưa vào `main` bằng merge fast-forward.
- Vé tháng sai tuyến: từ chối, hành khách được chọn "Trả bằng số dư".
- Quẹt offline chỉ nhận thẻ máy đó từng xác minh online; bản sao bị từ chối nếu máy đã thấy bộ đếm cao hơn.
- Mua vé tháng cần Backend online (chữ ký issuer).
- Đối soát theo lịch sử cấu hình tuyến (cửa sổ 30 ngày trước, 24 giờ sau) và theo "thời điểm đối soát" chống lùi giờ; lệch giờ ≤ 24 giờ chỉ gắn cờ.

## Chờ người dùng quyết
- Tắt `java.autobuild.enabled` của VS Code cho workspace (IDE ghi đè `target/classes`). `scripts/verify.sh` đã luôn build sạch; khi cài vào `~/.m2` phải xóa `target/classes` trước.
- Khoản nạp bị gắn `UNAUTHORIZED_TOP_UP` rồi được Admin gỡ cờ hiện vẫn được chuyển khi cấp lại thẻ.
- Có sửa N7-1 (lỗi thấp, đụng applet) hay chấp nhận là giới hạn.
