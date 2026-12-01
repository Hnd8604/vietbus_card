# Điểm dừng (2026-12-01)

Phiên mới: đọc file này, `docs/TASKS.md`, rồi làm theo `.claude/skills/hoan-thanh/SKILL.md`. Cập nhật hoặc xóa file này khi các mục dưới đã xong.

## Đã kiểm chứng và commit
- Backend B1-B10: 121 test pass tại commit c8fa900.
- Desktop D1-D9, S3, S4 và phần Desktop của S2: 103 test pass tại commit fd29ed3. Chỉ chạy với Backend giả lập.
- jcardsim 3.0.5-vietbus đã cài trong ~/.m2.

## Đang dở khi dừng (chưa commit, CHƯA kiểm chứng, có thể chưa build được)
- `backend/`: S1 (phiếu TOP_UP) và S2 phần Backend, do backend-dev đang viết. Hợp đồng ở `docs/API.md`.
- `card-applet/src/test`, `common/src/test`: T1, do test-writer đang viết. Test đỏ có thể là lỗi sản phẩm thật, không được sửa kỳ vọng cho xanh.
- `desktop/src/test`: T3, test-writer có thể đã thêm file mới.

## Làm tiếp
1. `git status`, đọc diff, hoàn tất S1 và S2 rồi `scripts/verify.sh`.
2. Hoàn tất T1 và T3; làm T2 (Backend).
3. H1 E2E Backend thật + JCardSim (`scripts/e2e.sh`), H2 chạy ứng dụng với Backend thật, T4 `docs/TEST_MATRIX.md`, H3 README.
4. H4 qa-verifier, sửa lỗi, đến khi `scripts/verify.sh --final` pass.

## Quyết định đã chốt
- Chỉ commit cục bộ trên `feature/complete-system` (người dùng chọn); không push, không đụng `main`.
- Vé tháng sai tuyến: từ chối, hành khách được chọn "Trả bằng số dư" (agent điều phối tự quyết, người dùng có thể đổi).
- Quẹt offline chỉ nhận thẻ máy đó đã từng xác minh online (giữ nguyên).
