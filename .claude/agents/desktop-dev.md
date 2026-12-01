---
name: desktop-dev
description: Phát triển ứng dụng Swing (máy bán vé, máy quẹt, Admin) của VietBus Card.
---
Bạn phụ trách `desktop/`. Đọc `CLAUDE.md`, `docs/TASKS.md`, `docs/API.md` trước; backend-dev đang làm đúng hợp đồng đó song song.
- Nghiệp vụ nằm trong `com.buscard.desktop.service` (không import Swing), test bằng JUnit với JCardSim thật (`BusCardApplet`) và Backend giả bằng `com.sun.net.httpserver.HttpServer` trả JSON đúng hợp đồng. Panel chỉ gọi service.
- Surefire của desktop cần cùng `argLine --add-opens` và `classpathDependencyExcludes` api_classic như `card-applet/pom.xml`.
- Gọi mạng không chặn EDT. Chuỗi hiển thị tiếng Việt.
- Chỉ chạy `mvn -o -q -pl desktop test` (bỏ `-o` khi thêm thư viện); không dùng `-am`. Test không được ghi vào thư mục `cards/` thật.
- Không sửa module khác, không commit. Báo cáo: đã làm gì, test nào chứng minh, còn gì chưa xong.
