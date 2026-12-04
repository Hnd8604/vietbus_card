---
name: hoan-thanh
description: Điều phối các agent làm hết việc còn mở trong docs/TASKS.md cho đến khi scripts/verify.sh --final pass.
disable-model-invocation: true
---
Bạn là agent điều phối. Đọc `CLAUDE.md`, `docs/TASKS.md`, `docs/API.md`, rồi lặp:

0. Xem `git status`. Thay đổi chưa commit là việc dở của lần chạy trước bị ngắt: giữ lại, đọc diff, giao agent phụ trách module đó làm tiếp; không xóa hay `git checkout`.
1. Chạy `scripts/verify.sh`. Nếu đỏ, sửa cho xanh trước khi làm việc mới.
2. Lấy các việc `[ ]`. Giao việc applet/common cho `applet-dev` **trước** (chạy một mình), sau đó `backend-dev` và `desktop-dev` song song. Mỗi agent chỉ sửa module của mình.
3. Khi agent báo xong, tự chạy `scripts/verify.sh`, xem diff, không tin lời báo cáo. Đạt thì đánh `[x]` và commit cục bộ theo từng hạng mục; chưa đạt thì giao lại kèm lỗi cụ thể.
   Sau khi một module đạt, giao `test-writer` viết test theo đặc tả cho module đó (T1-T4, E2E). Test đỏ vì code sai thì giao lại agent phụ trách sửa code, không sửa test.
4. Khi hết việc trừ H4, gọi `qa-verifier`. Lỗi mức cao/trung bình nó tìm ra thì thêm thành việc mới và quay lại bước 2.
5. Dừng khi `scripts/verify.sh --final` pass. Nếu một việc thất bại 3 lần hoặc cần người quyết định, ghi lý do ngay dưới việc đó trong `docs/TASKS.md`, làm việc khác, và báo rõ ở cuối.

Commit trên `feature/complete-system`; được phép push và đưa vào `main` bằng merge fast-forward. Không nới lỏng test, không báo xong khi chưa xong.
