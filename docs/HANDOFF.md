# Điểm dừng (2026-12-02)

Phiên mới: đọc file này, `docs/TASKS.md`, rồi làm theo `.claude/skills/hoan-thanh/SKILL.md`.

## Đã kiểm chứng và commit
- Backend B1-B10: 121 test pass tại commit c8fa900.
- Desktop D1-D9, S3, S4 và phần Desktop của S2: 103 test pass tại commit fd29ed3. Chỉ chạy với Backend giả lập.
- jcardsim 3.0.5-vietbus đã cài trong ~/.m2.

## Đang dở khi dừng (chưa commit)
- Desktop: bộ test T3 đã xong (các file `Spec*.java` và `support/{FlakyProxy,CardFaults,SpecSupport}.java`). 233 test, **17 đỏ là lỗi thật** (xem S7 trong TASKS.md). Không sửa kỳ vọng. desktop-dev vừa bắt đầu S7 thì bị dừng.
- Backend: bộ test T2 (`backend/src/test/.../spec/`) gần xong, chưa có báo cáo. Xem test đỏ bằng `mvn -o -q -Dmaven.test.failure.ignore=true -pl backend test`.
- `~/.m2` đã có jar common/card-applet mới (S5, S6 cần thích ứng).

## Làm tiếp
1. S7 + S6 phần Desktop: 17 test đỏ thành xanh.
2. T2 xong, sửa lỗi Backend nó tìm ra + S6 phần Backend (bỏ heuristic `TripService.boardedWithPass`; cờ PASS_USED giờ chỉ cho lượt hiện tại).
3. H1 E2E, H2 chạy với Backend thật, T4 `docs/TEST_MATRIX.md`, H3 README.
4. H4 qa-verifier, đến khi `scripts/verify.sh --final` pass.

## Quyết định đã chốt
- Chỉ commit cục bộ trên `feature/complete-system` (người dùng chọn); không push, không đụng `main`.
- Vé tháng sai tuyến: từ chối, hành khách được chọn "Trả bằng số dư" (agent điều phối tự quyết, người dùng có thể đổi).
- Quẹt offline chỉ nhận thẻ máy đó đã từng xác minh online (giữ nguyên).
