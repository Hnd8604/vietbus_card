# Kịch bản kiểm thử thủ công VietBus Card

Kịch bản chạy toàn bộ sản phẩm qua giao diện Desktop thật với Backend thật, đi qua đủ 10 chức năng trong `CLAUDE.md`. Mỗi ca kiểm thử ghi rõ thao tác và kết quả mong đợi; người test đánh dấu `[x]` khi đạt, ghi lỗi vào cột ghi chú khi không đạt.

Các ca **phải chạy theo thứ tự**: số dư mong đợi ở mỗi bước tính từ các bước trước. Nếu bỏ hoặc làm lại một bước tiền thì số dư và báo cáo ở sau sẽ lệch.

Test tự động (đã có, không thay thế được kịch bản này): `scripts/verify.sh --final`. Bảng truy vết: [TEST_MATRIX.md](TEST_MATRIX.md).

> **Kịch bản này cần CSDL trống, không chạy trên dữ liệu seed.** Sau `scripts/seed-demo.sh`, các khe Slot 1 và 2 đã được phát hành (TC-2.4 sẽ bị từ chối), PIN là `123456` và báo cáo đã có số liệu một tuần, nên số dư và báo cáo ở đây sẽ không khớp. Để demo trên dữ liệu seed, dùng [KICH-BAN-DEMO.md](KICH-BAN-DEMO.md).

---

## 0. Chuẩn bị

### 0.1. Môi trường sạch

Kịch bản cần CSDL và thẻ ảo trống để số liệu khớp. **Không xóa** dữ liệu cũ, chỉ đổi tên để giữ lại:

```bash
cd VietBusCard
scripts/db.sh reset           # sao lưu database ra backups/<thời điểm>/buscard.sql rồi làm trống
[ -d data ]  && mv data  "data.bak-$(date +%Y%m%d-%H%M)"
[ -d cards ] && mv cards "cards.bak-$(date +%Y%m%d-%H%M)"
mkdir -p cards/slot_4          # khe thứ tư, dùng cho thẻ cấp lại (TC-10.2)
```

Chuẩn bị thêm 2–3 ảnh chân dung bất kỳ (JPEG/PNG; ứng dụng tự nén xuống ≤ 8 KB).

### 0.2. Khởi động

Chạy Backend và Desktop ở **hai cửa sổ terminal riêng** (phần 9 cần tắt riêng Backend):

```bash
# Terminal 1 (Windows: run-all.bat -BackendOnly)
./run-all.sh --backend-only
# Chờ dòng "Backend sẵn sàng ở http://localhost:8080"

# Terminal 2 (Windows: run-all.bat -DesktopOnly)
./run-all.sh --desktop-only --skip-build
```

Tài khoản mặc định khi CSDL trống: `admin / admin123`, `kiosk / kiosk123`, `terminal / terminal123`. Kịch bản dùng `admin` (thấy mọi tab).

### 0.3. Dữ liệu dùng trong kịch bản

| Thẻ | Mã thẻ | Khe | Hành khách | Đối tượng | PIN ban đầu |
|---|---|---|---|---|---|
| A | `VB0001` | Thẻ ảo Slot 1 | Nguyễn Văn An, 1990-05-12, 0912345678 | Thường | `1234` |
| B | `VB0002` | Thẻ ảo Slot 2 | Trần Thị Bình, 2004-09-01, 0987654321 | HSSV (giảm 50 %) | `2468` |
| C | `VB0003` | Thẻ ảo Slot 3 | Lê Văn Cường, 1950-01-20, 0901112233 | Người cao tuổi (miễn phí) | `1357` |
| A' | `VB0011` | Thẻ ảo: slot_4 | (thẻ cấp lại cho A) | Thường | `9999` |

Tuyến có sẵn:

| Tuyến | Kiểu | Giá | Vé tháng | Trạm (thứ tự) |
|---|---|---|---|---|
| 01 | Đồng giá | 7.000 đ | 140.000 đ | Bến xe Gia Lâm, Cầu Chương Dương, Bờ Hồ, Ngã Tư Sở, Bến xe Yên Nghĩa |
| 32 | Đồng giá | 8.000 đ | 160.000 đ | Bến xe Giáp Bát, ĐH Bách Khoa, Ga Hà Nội, Cầu Giấy, ĐH Công nghiệp (Nhổn) |
| 86 | Theo chặng | 5.000 đ + 2.500 đ/trạm, tối đa 20.000 đ | 250.000 đ | Ga Hà Nội, Bờ Hồ, Long Biên, Âu Cơ, Cầu Nhật Tân, Nhà ga T1, Nhà ga T2 |

Vé tháng liên tuyến: 280.000 đ. Cảnh báo số dư thấp: dưới 20.000 đ.

**Cách cắm/rút thẻ:** ô *Khe cắm* ở đầu mỗi tab → chọn khe → **Cắm thẻ** / **Rút thẻ**. Mỗi lúc chỉ cắm một thẻ.

---

## 1. Đăng nhập và phân quyền

| ID | Thao tác | Kết quả mong đợi | Đạt | Ghi chú |
|---|---|---|---|---|
| TC-1.1 | Đăng nhập `admin` với mật khẩu sai | Báo sai thông tin đăng nhập, vẫn ở màn hình đăng nhập | [ ] | |
| TC-1.2 | Đăng nhập `kiosk / kiosk123` | Chỉ thấy tab **Máy bán vé** và **Hàng đợi và APDU** | [ ] | |
| TC-1.3 | Đăng xuất, đăng nhập `terminal / terminal123` | Chỉ thấy **Máy quẹt trên xe** và **Hàng đợi và APDU** | [ ] | |
| TC-1.4 | Đăng xuất, đăng nhập `admin / admin123` | Thấy mọi tab: Quản trị thẻ, Hành khách và thẻ, Máy bán vé, Máy quẹt trên xe, Danh sách đen, Báo cáo, Chuyến đi, Nhật ký hệ thống, Cảnh báo gian lận, Tuyến và giá, Hàng đợi và APDU. Thanh trạng thái báo đã kết nối | [ ] | |
| TC-1.5 | Tab **Tuyến và giá** | Có đúng 3 tuyến 01, 32, 86 với giá như bảng 0.3 | [ ] | |

## 2. Đăng ký hành khách và phát hành thẻ (chức năng 1, 3, 8)

| ID | Thao tác | Kết quả mong đợi | Đạt | Ghi chú |
|---|---|---|---|---|
| TC-2.1 | **Hành khách và thẻ** → *Đăng ký / sửa hành khách*: nhập Nguyễn Văn An (bảng 0.3), đối tượng Thường, **Chọn ảnh...** → **Thêm hành khách** | Báo "Đã lưu hành khách ...", hành khách hiện trong *Danh sách hành khách* | [ ] | |
| TC-2.2 | Thêm tương tự Trần Thị Bình (HSSV) và Lê Văn Cường (Người cao tuổi), mỗi người một ảnh | Cả 3 hành khách có trong danh sách, đúng đối tượng | [ ] | |
| TC-2.3 | Thêm hành khách bỏ trống họ tên hoặc số điện thoại sai định dạng | Báo lỗi bằng tiếng Việt, không lưu | [ ] | |
| TC-2.4 | **Quản trị thẻ** → cắm *Thẻ ảo Slot 1 (Thẻ trắng mới)* → *Phát hành thẻ mới*: tìm "An", chọn hành khách, Mã thẻ `VB0001`, Mã PIN ban đầu `1234`, thời hạn 5 năm → **Phát hành và kích hoạt** | Báo thẻ VB0001 đã sẵn sàng. Ô thẻ đang cắm: trạng thái Hoạt động, số dư 0 đ. Nhãn khe đổi thành `Thẻ ảo Slot 1 [VB0001 | 0 đ | ...]` | [ ] | |
| TC-2.5 | Rút thẻ. Phát hành B (`VB0002`, Slot 2, PIN `2468`) và C (`VB0003`, Slot 3, PIN `1357`) | Cả hai phát hành thành công | [ ] | |
| TC-2.6 | Cắm Slot 1 (thẻ A đã phát hành) → thử phát hành lại với mã `VB0099` | Nút **Phát hành và kích hoạt** bị mờ, không bấm được vì thẻ không phải thẻ trắng; mã thẻ trên chip giữ nguyên `VB0001` | [ ] | |
| TC-2.7 | Cắm *slot_4* (thẻ trắng) → phát hành với mã `VB0001` (trùng) | Bị từ chối vì mã thẻ đã tồn tại; **rút thẻ, kiểm tra slot_4 vẫn là thẻ trắng** (để dùng ở TC-10.2) | [ ] | |
| TC-2.8 | **Hành khách và thẻ** → *Thẻ đã phát hành* | Có VB0001, VB0002, VB0003, trạng thái Hoạt động, gắn đúng hành khách, số dư 0 đ | [ ] | |
| TC-2.9 | Tab **Hàng đợi và APDU** → *Nhật ký APDU* | Thấy các lệnh APDU của quá trình phát hành; **PIN, hồ sơ, ảnh được che** (không thấy `1234` hay họ tên dạng rõ) | [ ] | |

## 3. Nạp tiền, số dư, lịch sử (chức năng 2, 4)

Thao tác ở tab **Máy bán vé**.

| ID | Thao tác | Kết quả mong đợi | Đạt | Ghi chú |
|---|---|---|---|---|
| TC-3.1 | Cắm thẻ A. Xem số dư (không nhập PIN) | Hiện số dư 0 đ, trạng thái Hoạt động, cảnh báo số dư thấp. Không hỏi PIN để xem số dư | [ ] | |
| TC-3.2 | *Nạp tiền ví điện tử*: số tiền `500` → **Nạp tiền** | Báo lỗi số tiền tối thiểu 1.000 đ, chưa hỏi PIN, số dư không đổi | [ ] | |
| TC-3.3 | Nạp `200000`, khi hỏi PIN nhập `0000` (sai) | Báo "Sai mã PIN, còn 4 lần thử"; số dư vẫn 0 đ | [ ] | |
| TC-3.4 | Nạp `200000`, nhập PIN `1234` | Báo nạp thành công. **Số dư A = 200.000 đ**. Không còn cảnh báo số dư thấp. PIN đúng đặt lại số lần thử về 5 | [ ] | |
| TC-3.5 | Cắm A → **Nhập PIN để xem lịch sử** với PIN `1234` | Có đúng 1 giao dịch Nạp tiền +200.000 đ, số dư sau 200.000 đ | [ ] | |
| TC-3.6 | Cắm B → nạp `50000` (PIN `2468`) | **Số dư B = 50.000 đ** | [ ] | |
| TC-3.7 | **Rút thẻ B**, rồi ở terminal (Desktop vẫn mở): `cp -r cards/slot_2 cards/ban_sao_B` | Có bản sao thẻ B lúc số dư 50.000 đ, dùng ở TC-9.4 và phần 11. Nếu khe *ban_sao_B* chưa hiện trong ô *Khe cắm*, khởi động lại Desktop. **Không cắm bản sao trước phần 9** | [ ] | |
| TC-3.8 | Cắm B → nạp `6000000` | Bị từ chối: mỗi lần nạp tối đa 5.000.000 đ; số dư vẫn 50.000 đ | [ ] | |

## 4. Quẹt thẻ lên/xuống xe (chức năng 5, 7, 8)

Thao tác ở tab **Máy quẹt trên xe**: chọn *Tuyến xe buýt* và *Trạm hiện tại* ở *Cấu hình máy quẹt*, cắm thẻ, bấm **QUẸT LÊN XE** / **QUẸT XUỐNG XE**. Không bước nào hỏi PIN.

| ID | Thao tác | Kết quả mong đợi | Đạt | Ghi chú |
|---|---|---|---|---|
| TC-4.1 | Tuyến 01, trạm Bến xe Gia Lâm. Cắm A → **QUẸT LÊN XE** | "LÊN XE THÀNH CÔNG", trừ 7.000 đ. **Số dư A = 193.000 đ**. Không hỏi PIN. Nút QUẸT XUỐNG XE bị vô hiệu ở tuyến đồng giá | [ ] | |
| TC-4.2 | Tuyến 86, trạm Ga Hà Nội. A → **QUẸT LÊN XE** | Lên xe thành công, **không trừ tiền** (theo chặng trừ khi xuống). Số dư A vẫn 193.000 đ, màn hình báo đang đi tuyến 86 | [ ] | |
| TC-4.3 | Đổi trạm sang Âu Cơ → **QUẸT XUỐNG XE** | "XUỐNG XE THÀNH CÔNG", trừ 5.000 + 3 × 2.500 = **12.500 đ**. **Số dư A = 180.500 đ** | [ ] | |
| TC-4.4 | Bấm **QUẸT XUỐNG XE** lần nữa | Bị từ chối (không có chuyến đang đi), không trừ tiền | [ ] | |
| TC-4.5 | Tuyến 86, trạm Ga Hà Nội. A → **QUẸT LÊN XE**, **không quẹt xuống** | Lên xe thành công, số dư vẫn 180.500 đ | [ ] | |
| TC-4.6 | Đổi sang tuyến 01, trạm Bờ Hồ. A → **QUẸT LÊN XE** | Lên xe thành công, trừ 7.000 đ + **phạt quên quẹt xuống 20.000 đ** (giá tối đa tuyến 86) = 27.000 đ. **Số dư A = 153.500 đ** | [ ] | |
| TC-4.7 | Tuyến 01. Cắm B (HSSV) → **QUẸT LÊN XE** | Trừ **3.500 đ** (giảm 50 %). **Số dư B = 46.500 đ** | [ ] | |
| TC-4.8 | Tuyến 86: B lên ở Ga Hà Nội, xuống ở Long Biên (2 trạm) | Trừ (5.000 + 2 × 2.500) × 50 % = **5.000 đ**. **Số dư B = 41.500 đ** | [ ] | |
| TC-4.9 | Tuyến 32. Cắm C (người cao tuổi, số dư 0 đ) → **QUẸT LÊN XE** | Lên xe thành công, trừ **0 đ**, số dư 0 đ (miễn phí, không bị từ chối vì thiếu tiền) | [ ] | |
| TC-4.10 | Tuyến 86: C lên ở Ga Hà Nội, xuống ở Nhà ga T2 Nội Bài | Xuống xe thành công, trừ 0 đ | [ ] | |

## 5. Vé tháng (chức năng 6, 7)

| ID | Thao tác | Kết quả mong đợi | Đạt | Ghi chú |
|---|---|---|---|---|
| TC-5.1 | **Máy bán vé**, cắm A → *Mua / gia hạn vé tháng*: loại một tuyến, tuyến 01 | *Giá (Backend báo)*: 140.000 đ | [ ] | |
| TC-5.2 | **Mua vé tháng**, PIN `0000` (sai) | Báo sai PIN, còn 4 lần thử; không mua được, số dư vẫn 153.500 đ | [ ] | |
| TC-5.3 | **Mua vé tháng**, PIN `1234` | Mua thành công. **Số dư A = 13.500 đ**. Vé tháng: tuyến 01, từ hôm nay đến hôm nay + 30 ngày. **Cảnh báo số dư thấp** (dưới 20.000 đ) | [ ] | |
| TC-5.4 | **Máy quẹt**, tuyến 01, cắm A → **QUẸT LÊN XE** | Lên xe thành công, "Đã dùng vé tháng, không trừ tiền". Số dư vẫn 13.500 đ | [ ] | |
| TC-5.5 | Tuyến 32, cắm A → **QUẸT LÊN XE** | **TỪ CHỐI**: vé tháng không đúng tuyến; hiện số dư 13.500 đ và nút **Trả bằng số dư** | [ ] | |
| TC-5.6 | Bấm **Trả bằng số dư** | Lên xe thành công, trừ 8.000 đ. **Số dư A = 5.500 đ**, cảnh báo số dư thấp trên máy quẹt | [ ] | |
| TC-5.7 | Tuyến 32, A → **QUẸT LÊN XE** → **Trả bằng số dư** | **TỪ CHỐI**: không đủ số dư (cần 8.000 đ). Màn hình vẫn hiện **số dư còn lại 5.500 đ**; chip không đổi | [ ] | |
| TC-5.8 | **Máy bán vé**, cắm B → chọn vé liên tuyến | Giá Backend báo: 140.000 đ (280.000 × 50 % cho HSSV). Không đủ số dư 41.500 đ: bấm mua thì bị từ chối, số dư không đổi | [ ] | |
| TC-5.9 | Cắm A → nạp `100000` (PIN `1234`) | **Số dư A = 105.500 đ** | [ ] | |

## 6. Điểm kiểm tra: chuyến đi và báo cáo (chức năng 9)

Làm ngay sau phần 5, trước khi quẹt thêm. Mọi số liệu dưới đây là của **ngày hôm nay**.

| ID | Thao tác | Kết quả mong đợi | Đạt | Ghi chú |
|---|---|---|---|---|
| TC-6.1 | **Chuyến đi**, mã thẻ `VB0001` | 6 chuyến: 01 (7.000), 86 Ga Hà Nội → Âu Cơ 3 trạm (12.500), 86 lên Ga Hà Nội **không quẹt xuống** (phạt 20.000, trạng thái chưa đóng), 01 (7.000), 01 (vé tháng, 0 đ), 32 (8.000) | [ ] | |
| TC-6.2 | **Chuyến đi**, `VB0002` và `VB0003` | B: 01 (3.500), 86 Ga Hà Nội → Long Biên 2 trạm (5.000). C: 32 (0 đ), 86 Ga Hà Nội → T2 (0 đ) | [ ] | |
| TC-6.3 | **Báo cáo** → khoảng ngày = hôm nay → **Xem báo cáo**: lượt khách theo tuyến | Tuyến 01: **4** lượt (trong đó 1 vé tháng); tuyến 32: **2**; tuyến 86: **4**. Tổng 10 lượt (lần quẹt bị từ chối ở TC-5.5/5.7 không tính) | [ ] | |
| TC-6.4 | Doanh thu theo tuyến | 01: 17.500 đ; 32: 8.000 đ; 86: vé lượt 17.500 đ + phạt 20.000 đ | [ ] | |
| TC-6.5 | Tổng hợp | Vé lượt 43.000 đ, phạt 20.000 đ, vé tháng 140.000 đ, tiền nạp vào ví 350.000 đ, thẻ hoạt động 3, thẻ trong DS đen 0, giao dịch bất thường 0 | [ ] | |
| TC-6.6 | **Cảnh báo gian lận** → tích *Chỉ giao dịch bất thường* | Danh sách trống. Bỏ tích: mọi giao dịch của A, B, C đều đã đối soát, bộ đếm liền nhau | [ ] | |
| TC-6.7 | **Hàng đợi và APDU** → *Hàng đợi giao dịch* | Chờ đồng bộ 0, bị từ chối 0 | [ ] | |

## 7. PIN và hồ sơ hành khách (chức năng 2, 3)

| ID | Thao tác | Kết quả mong đợi | Đạt | Ghi chú |
|---|---|---|---|---|
| TC-7.1 | **Máy bán vé**, cắm A → *Hồ sơ hành khách* | Chưa nhập PIN: không hiện họ tên, ngày sinh, SĐT, ảnh | [ ] | |
| TC-7.2 | **Nhập PIN để xem hồ sơ**, PIN `1234` | Hiện đúng hồ sơ và ảnh đã đăng ký ở TC-2.1 | [ ] | |
| TC-7.3 | Sửa SĐT thành `0911000111` → **Lưu hồ sơ (mã hóa AES trên thẻ)** | "Đã lưu hồ sơ lên thẻ và Backend" | [ ] | |
| TC-7.4 | Rút thẻ A, cắm lại, mở *Hồ sơ hành khách* | Hồ sơ lại bị ẩn, phải nhập PIN lần nữa; sau khi nhập thấy SĐT mới. **Hành khách và thẻ**: SĐT của Nguyễn Văn An cũng là `0911000111` | [ ] | |
| TC-7.5 | Cắm B → **Đổi mã PIN**: PIN hiện tại `2468`, PIN mới `1111`, nhập lại `1112` | "Hai lần nhập PIN mới không giống nhau", PIN không đổi | [ ] | |
| TC-7.6 | Đổi lại đúng: `2468` → `1111`, nhập lại `1111` | "Đã đổi mã PIN". Xem hồ sơ bằng `1111` được, hồ sơ vẫn còn nguyên (không mất dữ liệu khi đổi PIN) | [ ] | |
| TC-7.7 | Rút, cắm lại B. Xem hồ sơ bằng PIN cũ `2468` | "Sai mã PIN, còn 4 lần thử" | [ ] | |
| TC-7.8 | Nhập sai tiếp 3 lần (`0000`) | Lần lượt còn 3, 2, 1 lần. Thẻ **chưa** bị khóa | [ ] | |
| TC-7.9 | Nhập đúng `1111` | Xem được hồ sơ, số lần thử về lại 5 | [ ] | |
| TC-7.10 | Rút, cắm lại. Nhập sai **5 lần liên tiếp** | Lần 5: "Mã PIN đã bị khóa (sai quá 5 lần)". Thẻ chuyển sang Bị khóa. Nhập đúng `1111` cũng bị từ chối | [ ] | |
| TC-7.11 | **Hành khách và thẻ** → *Thẻ đã phát hành* | VB0002 trạng thái Bị khóa (Backend đã biết ngay, không cần đồng bộ thủ công) | [ ] | |
| TC-7.12 | **Máy quẹt**, tuyến 01, cắm B → **QUẸT LÊN XE** | **TỪ CHỐI**: thẻ không hoạt động; vẫn hiện số dư 41.500 đ | [ ] | |
| TC-7.13 | **Quản trị thẻ**, cắm B → **Đặt lại PIN, ghi lại hồ sơ**, PIN mới `2222` | "Đã đặt lại PIN và ghi lại hồ sơ". Thẻ về Hoạt động, số dư vẫn 41.500 đ | [ ] | |
| TC-7.14 | **Máy bán vé**, cắm B → xem hồ sơ với `2222` | Hồ sơ và ảnh của Trần Thị Bình được ghi lại đầy đủ từ Backend | [ ] | |

## 8. Quản trị trạng thái thẻ và danh sách đen (chức năng 1, 7)

| ID | Thao tác | Kết quả mong đợi | Đạt | Ghi chú |
|---|---|---|---|---|
| TC-8.1 | **Hành khách và thẻ** → *Thẻ đã phát hành*, chọn VB0001 (không cắm thẻ) → **Khóa**, lý do "Test khóa" | VB0001: Bị khóa | [ ] | |
| TC-8.2 | **Máy quẹt**, tuyến 01, cắm A → **QUẸT LÊN XE** | **TỪ CHỐI**: thẻ bị khóa; hiện số dư 105.500 đ | [ ] | |
| TC-8.3 | Chọn VB0001 → **Mở khóa**. Quẹt lại A ở tuyến 01 | Mở khóa thành công; lên xe được bằng vé tháng, 0 đ, số dư 105.500 đ | [ ] | |
| TC-8.4 | Chọn VB0003 → **Báo mất**, lý do "Mất ví" | VB0003: Báo mất. Tab **Danh sách đen**: có VB0003, nguồn LOST | [ ] | |
| TC-8.5 | **Máy quẹt**, cắm C → **QUẸT LÊN XE** | **TỪ CHỐI**: "Thẻ nằm trong danh sách đen"; máy online khóa luôn chip | [ ] | |
| TC-8.6 | Chọn VB0003 → **Hủy báo mất** | VB0003 rời danh sách đen. Nếu chip vẫn khóa (do TC-8.5): **Quản trị thẻ**, cắm C → **Áp trạng thái Backend lên chip**, rồi quẹt lại được | [ ] | |
| TC-8.7 | **Danh sách đen** → thêm `VB0002`, lý do "Test thủ công" → rồi **Gỡ thẻ đã chọn** | Dòng xuất hiện với nguồn MANUAL, sau đó biến mất | [ ] | |
| TC-8.8 | **Quản trị thẻ**, cắm C → *Thao tác trên thẻ*: **Gia hạn thẻ** 2 năm kể từ hôm nay; **Đổi đối tượng ưu tiên** sang Người khuyết tật | Hạn thẻ mới được hiển thị; đối tượng đổi trên cả chip và Backend; C vẫn đi miễn phí | [ ] | |

> Ca **thẻ hết hạn** không tạo được qua giao diện (thời hạn tối thiểu 1 năm). Ca này được phủ bằng test tự động: e2e `f7ExpiredCardIsRefusedButACardExpiringTodayStillRidesFreeForDisabled`.

## 9. Máy quẹt ngoại tuyến và đồng bộ (chức năng 8, 10)

| ID | Thao tác | Kết quả mong đợi | Đạt | Ghi chú |
|---|---|---|---|---|
| TC-9.1 | Ở Terminal 1, **Ctrl+C** tắt Backend. Chờ khoảng 20 giây | Thanh trạng thái Desktop đổi sang mất kết nối / Ngoại tuyến | [ ] | |
| TC-9.2 | **Máy quẹt**, tuyến 01, cắm B → **QUẸT LÊN XE** | "LÊN XE THÀNH CÔNG (NGOẠI TUYẾN)", trừ 3.500 đ. **Số dư B = 38.000 đ**. Thanh trạng thái: Chờ đồng bộ 1 | [ ] | |
| TC-9.3 | Tuyến 86: B lên ở Ga Hà Nội, xuống ở Bờ Hồ (1 trạm) | Trừ (5.000 + 2.500) × 50 % = 3.750 đ. **Số dư B = 34.250 đ**. Chờ đồng bộ 3 | [ ] | |
| TC-9.4 | Tuyến 01, cắm *Thẻ ảo: ban_sao_B* (nhãn hiện VB0002, 50.000 đ) → **QUẸT LÊN XE** | **TỪ CHỐI** cả khi ngoại tuyến: "Phát hiện thẻ sao chép hoặc bị quay lui dữ liệu: bộ đếm ..." (máy đã thấy bộ đếm mới hơn của VB0002). Không trừ tiền | [ ] | |
| TC-9.5 | **Máy bán vé**, cắm B → nạp tiền | Báo cần kết nối Backend, không nạp; số dư không đổi | [ ] | |
| TC-9.6 | **Hàng đợi và APDU** → *Hàng đợi giao dịch* | 3 giao dịch của VB0002 chờ đồng bộ, đúng thứ tự bộ đếm | [ ] | |
| TC-9.7 | Bật lại Backend (`./run-all.sh --backend-only --skip-build`), bấm **Đồng bộ ngay** | Chờ đồng bộ về 0, bị từ chối 0 | [ ] | |
| TC-9.8 | **Chuyến đi**, mã `VB0002` | Có thêm 2 chuyến ngoại tuyến (01: 3.500; 86 Ga Hà Nội → Bờ Hồ: 3.750). **Cảnh báo gian lận**: không có bất thường cho VB0002 | [ ] | |

## 10. Cấp lại và thu hồi (chức năng 1)

| ID | Thao tác | Kết quả mong đợi | Đạt | Ghi chú |
|---|---|---|---|---|
| TC-10.1 | **Hành khách và thẻ** → *Thẻ đã phát hành*, chọn VB0001 → **Cấp lại...** | Chuyển sang **Quản trị thẻ**, phần *Cấp lại thẻ mất / hỏng* điền sẵn mã thẻ cũ | [ ] | |
| TC-10.2 | Cắm *Thẻ ảo: slot_4* (thẻ trắng), Mã thẻ mới `VB0011`, PIN `9999` → **Cấp lại, chuyển số dư và vé tháng**, xác nhận | Thẻ VB0011 Hoạt động, **số dư 105.500 đ**, vé tháng tuyến 01 cùng hạn với thẻ cũ | [ ] | |
| TC-10.3 | **Máy bán vé**, cắm VB0011 → xem hồ sơ bằng `9999` | Hồ sơ Nguyễn Văn An (SĐT `0911000111`) và ảnh được ghi lại | [ ] | |
| TC-10.4 | *Thẻ đã phát hành* và **Danh sách đen** | VB0001: Đã thay thế, nằm trong danh sách đen nguồn REPLACED | [ ] | |
| TC-10.5 | **Máy quẹt**, tuyến 01: cắm thẻ cũ A (Slot 1) → quẹt; rồi cắm VB0011 → quẹt | Thẻ cũ: TỪ CHỐI (danh sách đen). VB0011: lên xe bằng vé tháng, 0 đ | [ ] | |
| TC-10.6 | Chọn VB0003 → **Thu hồi**, lý do "Test thu hồi", xác nhận | VB0003: Đã thu hồi, vào danh sách đen nguồn REVOKED; không còn thao tác Mở khóa / Hủy báo mất cho thẻ này | [ ] | |
| TC-10.7 | Cắm C → quẹt; **Quản trị thẻ**, cắm C → **Áp trạng thái Backend lên chip** | Quẹt bị từ chối; chip sang trạng thái Đã thu hồi, không lệnh nào đưa thẻ hoạt động lại | [ ] | |

## 11. Chống sao chép thẻ khi máy online (chức năng 8)

Làm **cuối cùng**: khi máy quẹt online bắt được bản sao, nó báo gian lận về Backend và mã thẻ VB0002 vào danh sách đen. Từ đó **cả thẻ B thật cũng bị chặn** (đúng thiết kế: mã thẻ đã bị lộ, hành khách phải đến quầy cấp lại).

| ID | Thao tác | Kết quả mong đợi | Đạt | Ghi chú |
|---|---|---|---|---|
| TC-11.1 | Máy đang online. **Máy quẹt**, tuyến 32, cắm *ban_sao_B* → **QUẸT LÊN XE** | **TỪ CHỐI**: "Phát hiện thẻ sao chép hoặc bị quay lui dữ liệu: bộ đếm ...", kèm "Đã báo gian lận về Backend, thẻ vào danh sách đen" và "Đã khóa chip của thẻ ...". Không trừ tiền | [ ] | |
| TC-11.2 | **Danh sách đen** → **Làm mới** | Có VB0002, nguồn FRAUD | [ ] | |
| TC-11.3 | Rút bản sao, cắm thẻ B thật (Slot 2) → **QUẸT LÊN XE** | **TỪ CHỐI**: thẻ nằm trong danh sách đen; vẫn hiện số dư 34.250 đ | [ ] | |
| TC-11.4 | **Nhật ký hệ thống** → từ khóa `VB0002` | Có mục báo gian lận của máy quẹt | [ ] | |

> Trường hợp thẻ giả có **khóa RSA khác** khóa đã đăng ký (chữ ký không khớp) không tạo được qua giao diện vì Backend không cho đăng ký trùng mã thẻ. Được phủ bằng test tự động: e2e `f8RolledBackImageAndForeignKeyCloneAreRefusedForgedRecordRejectedReplayHarmless`.

## 12. Nhật ký hệ thống và kiểm tra cuối (chức năng 9)

| ID | Thao tác | Kết quả mong đợi | Đạt | Ghi chú |
|---|---|---|---|---|
| TC-12.1 | **Nhật ký hệ thống**, khoảng thời gian hôm nay | Có các mục: đăng nhập (cả lần sai ở TC-1.1), phát hành 4 thẻ, ký lệnh nạp tiền/mua vé, khóa/mở khóa VB0001, báo mất/hủy báo mất VB0003, đặt lại PIN VB0002, cấp lại VB0001 → VB0011, thu hồi VB0003, báo gian lận VB0002; mỗi thao tác quản trị ghi tài khoản `admin` | [ ] | |
| TC-12.2 | Lọc *Hành động* theo một loại (vd. khóa thẻ) | Chỉ còn các mục của loại đó | [ ] | |
| TC-12.3 | **Báo cáo** hôm nay → tổng hợp | Thẻ trong DS đen: 3 (VB0001 REPLACED, VB0002 FRAUD, VB0003 REVOKED) | [ ] | |
| TC-12.4 | Đăng xuất, đăng nhập `kiosk` | Không thấy Báo cáo, Nhật ký hệ thống, Quản trị thẻ | [ ] | |
| TC-12.5 | Ở Terminal 1 tắt Backend, đóng Desktop, mở lại cả hai, đăng nhập `admin` | Số dư các thẻ, chuyến đi, báo cáo, danh sách đen giữ nguyên như trước khi tắt (dữ liệu bền vững) | [ ] | |

---

## Tổng hợp số dư mong đợi

| Thời điểm | A (VB0001 → VB0011) | B (VB0002) | C (VB0003) |
|---|---|---|---|
| Sau phát hành | 0 | 0 | 0 |
| Sau phần 3 | 200.000 | 50.000 | 0 |
| Sau phần 4 | 153.500 | 41.500 | 0 |
| Sau phần 5 | 105.500 | 41.500 | 0 |
| Sau phần 9 | 105.500 | 34.250 | 0 |
| Sau phần 11 | 105.500 (trên VB0011) | 34.250 (bị chặn, FRAUD) | 0 (đã thu hồi) |

## Khôi phục dữ liệu cũ sau khi test

```bash
# Đóng Desktop và tắt Backend trước
scripts/db.sh reset && scripts/db.sh psql < backups/<thời điểm>/buscard.sql > /dev/null   # nạp lại bản sao lưu
mv data  data.test-$(date +%Y%m%d)  && mv data.bak-<thời điểm>  data
mv cards cards.test-$(date +%Y%m%d) && mv cards.bak-<thời điểm> cards
```

## Mẫu báo lỗi

| Mục | Nội dung |
|---|---|
| Ca kiểm thử | vd. TC-4.6 |
| Bước thực hiện | Thao tác cụ thể, thẻ nào, khe nào, tuyến/trạm nào |
| Kết quả mong đợi | Theo kịch bản |
| Kết quả thực tế | Thông báo trên màn hình, số dư hiển thị |
| Bằng chứng | Ảnh chụp màn hình; `data/backend.log` hoặc log Terminal 1; dòng liên quan ở *Nhật ký APDU* |
