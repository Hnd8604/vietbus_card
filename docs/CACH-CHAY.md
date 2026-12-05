# Cách chạy VietBus Card

Hệ thống gồm 3 phần chạy riêng: **thẻ** (applet `BusCardApplet` chạy trong JCardSim, được ứng dụng Desktop nạp sẵn), **Backend** (Spring Boot, cổng 8080) và **Desktop** (Swing: Quản trị, máy bán vé, máy quẹt trên xe).

```
 Desktop (Swing)  ──APDU──▶  Thẻ ảo JCardSim (BusCardApplet)
       │
       └──REST/JSON──▶  Backend (Spring Boot) ──JPA──▶ PostgreSQL (docker compose)
```

## 1. Yêu cầu

| Công cụ | Ghi chú |
|---|---|
| JDK 21 | `java -version` phải là 21 |
| Maven 3.9+ | `mvn -v` |
| Git | Trên Windows dùng Git Bash để chạy các script `.sh` |
| Python 3, `curl` | Chỉ cần cho `scripts/e2e.sh` |
| Docker | Bắt buộc: chạy PostgreSQL 16 (`docker-compose.yml`), trừ khi bạn tự có một PostgreSQL và đặt `BUSCARD_DB_URL` |
| Màn hình đồ họa | Cho ứng dụng Desktop |

## 2. Cài đặt một lần: jcardsim đã vá

```bash
scripts/setup-jcardsim.sh
```

Script tải mã nguồn jcardsim và Oracle Java Card SDK, chép `api_classic.jar` vào `lib/` (không đưa lên git), vá rồi cài `com.licel:jcardsim:3.0.5-vietbus` vào `~/.m2`. Cần mạng ở lần chạy này.

> **Bắt buộc dùng bản vá `3.0.5-vietbus`.** jcardsim gốc sinh khóa từ nguồn ngẫu nhiên không có seed, nên mọi thẻ mô phỏng có **cùng một cặp khóa RSA** và thẻ sao chép vẫn qua được xác thực. Bản vá dùng `SecureRandom`, mỗi thẻ một khóa riêng.

## 3. Build và kiểm thử

```bash
scripts/verify.sh                 # build sạch + toàn bộ test các module
scripts/verify.sh --final         # thêm E2E và kiểm tra docs/TASKS.md không còn việc mở
scripts/e2e.sh                    # E2E: Backend thật (database PostgreSQL tạm, cổng trống) + dịch vụ desktop + thẻ JCardSim
E2E_SKIP_BUILD=1 scripts/e2e.sh   # E2E dùng artifact đã build
```

Chạy test một module:

```bash
mvn -q install -DskipTests -pl common,card-applet -am   # khi vừa sửa common hoặc card-applet
mvn -o -q -pl backend test
mvn -o -q -pl desktop test
```

Bảng truy vết test theo 10 tính năng: [TEST_MATRIX.md](TEST_MATRIX.md).
Kịch bản kiểm thử thủ công qua giao diện (CSDL trống): [KICH-BAN-TEST.md](KICH-BAN-TEST.md). Kịch bản demo trên dữ liệu seed: [KICH-BAN-DEMO.md](KICH-BAN-DEMO.md).

## 4. Chạy hệ thống

### 4.1. Khởi động

Dữ liệu lưu trong PostgreSQL 16 chạy bằng docker compose (container `buscard-db`, volume `buscard-pgdata`, cổng 5432 chỉ trên `127.0.0.1`). Thư mục `./data/` (tính từ thư mục chạy) chỉ còn chứa `master.key` và log. Backend chạy cổng 8080, log ở `data/backend.log`.

```bash
export BUSCARD_MASTER_KEY="$(head -c 32 /dev/urandom | base64)"   # lưu giá trị này lại!
export BUSCARD_ADMIN_PASSWORD=...  BUSCARD_KIOSK_PASSWORD=...  BUSCARD_TERMINAL_PASSWORD=...
```

```bash
./run-all.sh                  # Windows: run-all.bat — build, bật PostgreSQL, Backend (cổng 8080) rồi mở Desktop
./run-all.sh --skip-build     # Windows: run-all.bat -SkipBuild — dùng jar đã build
./run-all.sh --keep-db        # Windows: -KeepDb — khi thoát vẫn để PostgreSQL chạy
./run-all.sh --stop           # Windows: -Stop — từ cửa sổ khác: tắt mọi Desktop, Backend VietBus và PostgreSQL
PORT=9090 ./run-all.sh        # Windows: set PORT=9090 rồi run-all.bat — đổi cổng Backend
```

Đóng Desktop hoặc Ctrl+C thì Backend và PostgreSQL cũng tắt (dữ liệu vẫn giữ trong volume Docker). Nếu cổng đã có Backend chạy sẵn, script dùng luôn Backend đó và khi thoát không tắt nó cũng như PostgreSQL. Khi cần tắt riêng Backend trong lúc Desktop vẫn mở (phần 9 của kịch bản test/demo), chạy hai cửa sổ: `./run-all.sh --backend-only` (Ctrl+C để tắt) và `./run-all.sh --desktop-only` (Windows: `-BackendOnly`, `-DesktopOnly`).

`run-all` tự bật PostgreSQL bằng docker compose và chờ sẵn sàng; đã đặt `BUSCARD_DB_URL` thì không đụng đến Docker. Kiểm tra Backend: `curl http://localhost:8080/api/health` → `{"status":"UP"}`.

### 4.2. Xem và quản lý CSDL

```bash
scripts/db.sh psql                 # mở psql vào database buscard, dùng được cả khi Backend đang chạy
scripts/db.sh backup               # sao lưu ra backups/<thời điểm>/buscard.sql
scripts/db.sh reset                # sao lưu rồi làm trống database buscard (tắt Backend trước)
scripts/db.sh down                 # tắt PostgreSQL, dữ liệu vẫn giữ trong volume
```

Công cụ đồ họa (DBeaver, IntelliJ Database): host `localhost`, cổng `5432`, database `buscard`, user `buscard`, mật khẩu `buscard_dev` (hoặc giá trị `BUSCARD_DB_PASSWORD`).

### 4.3. Biến môi trường

| Biến | Ý nghĩa | Mặc định |
|---|---|---|
| `BUSCARD_MASTER_KEY` | Base64 của 32 byte; mã hóa AES-256-GCM khóa riêng nhà phát hành (issuer) trong CSDL | Tạo tệp `./data/master.key` |
| `BUSCARD_ADMIN_PASSWORD` | Mật khẩu tài khoản `admin` | `admin123` (có cảnh báo) |
| `BUSCARD_KIOSK_PASSWORD` | Mật khẩu tài khoản `kiosk` | `kiosk123` |
| `BUSCARD_TERMINAL_PASSWORD` | Mật khẩu tài khoản `terminal` | `terminal123` |
| `BUSCARD_DB_URL`, `BUSCARD_DB_USER`, `BUSCARD_DB_PASSWORD` | Kết nối PostgreSQL | `jdbc:postgresql://localhost:5432/buscard`, `buscard`, `buscard_dev` |

Lưu ý:
- **Mất khóa chủ thì mọi thẻ đã phát hành không nhận lệnh issuer nữa** (không nạp tiền, không khóa/mở được). Sao lưu khóa chủ tách khỏi CSDL.
- Ba tài khoản dev chỉ được tạo khi CSDL trống: đặt mật khẩu **trước** lần chạy đầu tiên.
- Đăng nhập sai 5 lần liên tiếp khóa tài khoản 5 phút. Phiên đăng nhập có hạn 12 giờ.

## 5. Desktop

`run-all` mở Desktop kèm các cờ `--add-opens` mà JCardSim cần trên Java 21. Chỉ mở Desktop tới một Backend khác: `BACKEND_URL=http://may-chu:8080 ./run-all.sh --desktop-only` (Windows: `set BACKEND_URL=...` rồi `run-all.bat -DesktopOnly`). Địa chỉ Backend cũng sửa được ở màn hình đăng nhập.

Đăng nhập bằng một trong ba tài khoản dev, hoặc tài khoản Admin tạo thêm ở tab **Tài khoản**; vai trò quyết định các tab hiện ra:

| Tài khoản | Vai trò | Màn hình |
|---|---|---|
| `admin` | ADMIN | Tất cả các tab, gồm **Tài khoản** |
| `kiosk` | KIOSK | Máy bán vé (có tab **Tài khoản hành khách**) |
| `terminal` | TERMINAL | Máy quẹt trên xe (chỉ tuyến được gán, nếu có) |
| do hành khách tự tạo tại máy bán vé | PASSENGER | **Thẻ của tôi**: số dư, vé tháng, lịch sử, báo mất |

Tài khoản Admin vừa tạo hoặc vừa đặt lại mật khẩu phải đổi mật khẩu ngay sau khi đăng nhập. Nút **Đổi mật khẩu** ở thanh dưới dùng được với mọi tài khoản.

Nút **"Chạy máy quẹt ngoại tuyến"** ở màn hình đăng nhập mở máy quẹt không cần đăng nhập; giao dịch xếp hàng đợi đến khi đăng nhập lại.

### Dữ liệu cục bộ của Desktop (`cards/`)

| Tệp / thư mục | Nội dung |
|---|---|
| `cards/slot_1..3/` và các khe khác | Ảnh thẻ ảo JCardSim (trạng thái chip, gồm khóa riêng và PIN, **không mã hóa**) |
| `pending_tx_queue.json` | Giao dịch đã ký chưa gửi được lên Backend |
| `rejected_tx.json` | Giao dịch Backend từ chối (gửi lại được) |
| bộ đệm tuyến, thẻ, danh sách đen, phiếu phát hành dở | Cho chế độ ngoại tuyến |

Không xóa `pending_tx_queue.json` khi còn giao dịch chưa đồng bộ. Thẻ ảo lưu bởi phiên bản applet cũ có thể không đọc được: ứng dụng đề nghị làm trắng khe (Reset).

## 6. Kịch bản demo nhanh

1. Chạy Backend, rồi Desktop, đăng nhập `admin`.
2. Tab **Hành khách và thẻ** → thêm hành khách (có ảnh, chọn đối tượng).
3. Cắm **Thẻ ảo Slot 1** (thẻ trắng) → tab **Quản trị thẻ** → chọn hành khách, nhập mã thẻ, PIN → **Phát hành và kích hoạt**.
4. Tab **Máy bán vé** → nạp 100.000 đ (nhập PIN).
5. Tab **Máy quẹt trên xe** → chọn tuyến 01 (đồng giá, 7.000 đ) → quẹt lên: số dư giảm ngay.
6. Chọn tuyến 86 (theo chặng) → quẹt lên tại Ga Hà Nội → đổi trạm sang Âu Cơ → quẹt xuống: trừ 5.000 + 3 × 2.500 = 12.500 đ.
7. **Máy bán vé** → mua vé tháng tuyến 01 → quay lại máy quẹt tuyến 01: quẹt không trừ tiền.
8. Tab **Báo cáo**, **Chuyến đi**, **Nhật ký hệ thống**, **Cảnh báo gian lận**, **Hàng đợi và APDU** để xem kết quả.

Tuyến mặc định (tạo khi CSDL trống):

| Tuyến | Kiểu | Giá | Vé tháng |
|---|---|---|---|
| 01 Gia Lâm – Yên Nghĩa | Đồng giá | 7.000 đ | 140.000 đ |
| 32 Giáp Bát – Nhổn | Đồng giá | 8.000 đ | 160.000 đ |
| 86 Ga Hà Nội – Nội Bài | Theo chặng | 5.000 đ + 2.500 đ/trạm, tối đa 20.000 đ | 250.000 đ |

## 7. Sự cố thường gặp

| Hiện tượng | Cách xử lý |
|---|---|
| Maven không tìm thấy `com.licel:jcardsim:3.0.5-vietbus` | Chạy `scripts/setup-jcardsim.sh` |
| Desktop báo lỗi `InaccessibleObjectException` | Chạy bằng `run-all.sh` / `run-all.bat` (có cờ `--add-opens`), không chạy `java -jar` trực tiếp |
| Test hoặc build cho kết quả lạ sau khi sửa trong VS Code | IDE ghi đè `target/classes`; dùng `scripts/verify.sh` (luôn build sạch) hoặc tắt `java.autobuild.enabled` |
| Thẻ ảo không đọc được sau khi đổi applet | Làm trắng khe (Reset) rồi phát hành lại |
| Máy quẹt ngoại tuyến từ chối thẻ mới | Thẻ phải được quẹt online ở máy đó ít nhất một lần |
