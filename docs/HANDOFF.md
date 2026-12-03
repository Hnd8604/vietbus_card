# Điểm dừng (2026-12-03)

Phiên mới: đọc file này, `docs/TASKS.md`, rồi làm theo `.claude/skills/hoan-thanh/SKILL.md`.

## Trạng thái
- Mọi việc đã xong và commit, trừ **Q5** và **H4**.
- Lần chạy gần nhất (commit 095494f): `scripts/verify.sh` 1105 test pass, `scripts/e2e.sh` 22/22.
- Kiểm định độc lập vòng 3: không còn lỗi cao; còn 2 lỗi trung bình P1, P2 (mô tả trong Q5 và cuối `docs/API.md`).

## Đang dở khi dừng
- Q5 (backend-dev): vừa bắt đầu thì dừng. Thay đổi chưa commit (nếu có) nằm trong `backend/`; xem `git diff`, làm tiếp, không xóa.

## Làm tiếp
1. Hoàn tất Q5: test tái hiện P1, P2 đỏ trước rồi sửa; `mvn -o -q -pl backend test` từ thư mục class sạch; cài backend rồi `E2E_SKIP_BUILD=1 scripts/e2e.sh`.
2. `scripts/verify.sh`, commit, rồi chạy `qa-verifier` vòng 4 (chạy lại tái hiện P1, P2 và thử lách).
3. Không còn lỗi cao/trung bình: đánh [x] H4, chạy `scripts/verify.sh --final`.

## Quyết định đã chốt
- Chỉ commit cục bộ trên `feature/complete-system`; không push, không đụng `main`.
- Vé tháng sai tuyến: từ chối, hành khách được chọn "Trả bằng số dư".
- Quẹt offline chỉ nhận thẻ máy đó từng xác minh online; bản sao bị từ chối nếu máy đã thấy bộ đếm cao hơn.
- Mua vé tháng cần Backend online (chữ ký issuer).

## Chờ người dùng quyết
- Tắt `java.autobuild.enabled` của VS Code cho workspace (IDE ghi đè `target/classes`). `scripts/verify.sh` đã luôn build sạch; khi cài vào `~/.m2` phải xóa `target/classes` trước.
- Khoản nạp bị gắn `UNAUTHORIZED_TOP_UP` rồi được Admin gỡ cờ hiện vẫn được chuyển khi cấp lại thẻ.
