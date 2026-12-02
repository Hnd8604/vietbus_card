# Điểm dừng (2026-12-02, tối làm tiếp)

Phiên mới: đọc file này, `docs/TASKS.md`, rồi làm theo `.claude/skills/hoan-thanh/SKILL.md`.

## Trạng thái
- Mọi việc trong `docs/TASKS.md` đã xong và commit, trừ **H4** (kiểm định độc lập).
- `scripts/verify.sh`: 1027 test pass. `scripts/e2e.sh`: 22/22 với Backend thật.

## Đang dở khi dừng
- H4: qa-verifier vừa bắt đầu thì bị dừng, chưa có kết quả. Chạy lại `qa-verifier` từ đầu (nó không sửa code). Kiểm tra không còn tiến trình `backend-1.0.0-SNAPSHOT.jar` hay thư mục tạm nó để lại.

## Làm tiếp
1. Chạy `qa-verifier` cho H4.
2. Lỗi mức cao/trung bình nó tìm ra: thêm thành việc mới, giao agent phụ trách sửa kèm test, kiểm chứng, commit.
3. Dừng khi `scripts/verify.sh --final` pass.

## Quyết định đã chốt
- Chỉ commit cục bộ trên `feature/complete-system`; không push, không đụng `main`.
- Vé tháng sai tuyến: từ chối, hành khách được chọn "Trả bằng số dư".
- Quẹt offline chỉ nhận thẻ máy đó từng xác minh online; bản sao bị từ chối nếu máy đã thấy bộ đếm cao hơn (kể cả bản ghi còn trong hàng đợi).
- Khoản nạp bị gắn cờ `UNAUTHORIZED_TOP_UP` vẫn được chuyển khi cấp lại nếu Admin đã gỡ cờ (người dùng chưa quyết khác).
