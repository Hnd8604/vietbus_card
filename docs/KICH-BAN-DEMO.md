# Kịch bản demo VietBus Card trên dữ liệu seed

Kịch bản trình bày sản phẩm trên **dữ liệu demo** do `scripts/seed-demo.sh` tạo: 13 thẻ đã có một tuần đi lại. Kịch bản đi qua đủ 10 chức năng trong `CLAUDE.md` và mất khoảng 25 phút. Nếu thiếu thời gian, bỏ các phần có ghi *(tùy chọn)*.

Kịch bản này khác [KICH-BAN-TEST.md](KICH-BAN-TEST.md): kịch bản kia chạy trên CSDL **trống** và có số dư mong đợi cố định cho từng bước. Ở đây số dư ban đầu phụ thuộc giờ chạy seed (seed chỉ tạo các chuyến đã diễn ra trong ngày), nên kết quả mong đợi được ghi theo **số tiền tăng/giảm** so với số dư đang hiện trên màn hình.

---

## 0. Chuẩn bị (trước buổi demo)

### 0.1. Seed và tạo thêm hai khe thẻ

Đóng Desktop và tắt Backend nếu đang chạy, rồi:

```bash
cd VietBusCard
scripts/seed-demo.sh                  # dữ liệu cũ được chuyển sang backups/<thời điểm>/ (Windows: scripts\seed-demo.bat)
mkdir -p cards/slot_4                 # thẻ trắng, dùng để cấp lại thẻ ở phần 10
cp -r cards/demo-05 cards/ban_sao_05  # bản sao thẻ VB26000005, dùng ở phần 8
```

Seed thành công khi dòng cuối có `Đối soát: 0 bất thường`. Hai lệnh `mkdir` và `cp` phải chạy **trước khi mở Desktop**: Desktop chỉ đọc danh sách khe lúc khởi động.

### 0.2. Khởi động

Mở hai terminal riêng (phần 9 cần tắt riêng Backend):

```bash
# Terminal 1 (Windows: run-all.bat -BackendOnly)
./run-all.sh --backend-only
# Chờ dòng "Backend sẵn sàng ở http://localhost:8080"

# Terminal 2 (Windows: run-all.bat -DesktopOnly)
./run-all.sh --desktop-only --skip-build
```

Không cần trình diễn phần 9 thì chỉ cần `./run-all.sh` (Windows: `run-all.bat`).

Đăng nhập `admin / admin123`. Cắm/rút thẻ: ô **Khe cắm** ở đầu mỗi tab → chọn khe → **Cắm thẻ** / **Rút thẻ**. Mỗi lúc chỉ cắm một thẻ.

### 0.3. Dữ liệu seed

Mọi thẻ seed đều có **PIN `123456`**.

| Khe trên giao diện | Mã thẻ | Hành khách | Đối tượng | Tình trạng sau seed |
|---|---|---|---|---|
| Thẻ ảo Slot 1 | VB26000001 | Nguyễn Minh Anh | HSSV (giảm 50 %) | Hoạt động, số dư khoảng 60.000 đ |
| Thẻ ảo Slot 2 | VB26000002 | Trần Quốc Bảo | Thường | Vé tháng tuyến 32 còn hạn |
| Thẻ ảo Slot 3 | (thẻ trắng) | Lê Thu Hà (đã đăng ký, chưa có thẻ) | HSSV | Phát hành ở phần 2 |
| Thẻ ảo: demo-04 | VB26000004 | Phạm Văn Cường | Người cao tuổi (miễn phí) | Hoạt động |
| Thẻ ảo: demo-05 | VB26000005 | Hoàng Thị Dung | Thường | Hoạt động, có bản sao `ban_sao_05` |
| Thẻ ảo: demo-06 | VB26000006 | Vũ Đức Huy | HSSV | Hay đi tuyến 86 |
| Thẻ ảo: demo-07 | VB26000007 | Đặng Thị Lan | Thường | Vé tháng liên tuyến |
| Thẻ ảo: demo-08 | VB26000008 | Bùi Văn Khánh | Người khuyết tật (miễn phí) | Hoạt động |
| Thẻ ảo: demo-09 | VB26000009 | Ngô Thị Mai | Thường | Hoạt động |
| Thẻ ảo: demo-10 | VB26000010 | Đỗ Minh Quân | HSSV | Số dư thấp (dưới 8.000 đ) |
| Thẻ ảo: demo-11 | VB26000011 | Lý Văn Sơn | Thường | **Bị khóa** (Backend và chip) |
| Thẻ ảo: demo-12 | VB26000012 | Trịnh Thị Thảo | HSSV | **Báo mất** (chip chưa biết) |
| Thẻ ảo: demo-13 | VB26000013 | Mai Văn Tùng | Thường | **Danh sách đen** (nghi sao chép) |
| Thẻ ảo: demo-14 | VB26000014 | Phan Thị Yến | Người cao tuổi | **Hết hạn** từ hôm qua |

Tuyến và giá:

| Tuyến | Kiểu | Giá vé lượt | Vé tháng | Trạm (thứ tự) |
|---|---|---|---|---|
| 01 | Đồng giá | 7.000 đ | 140.000 đ | Bến xe Gia Lâm, Cầu Chương Dương, Bờ Hồ, Ngã Tư Sở, Bến xe Yên Nghĩa |
| 32 | Đồng giá | 8.000 đ | 160.000 đ | Bến xe Giáp Bát, ĐH Bách Khoa, Ga Hà Nội, Cầu Giấy, ĐH Công nghiệp (Nhổn) |
| 86 | Theo chặng | 5.000 đ + 2.500 đ/trạm, tối đa 20.000 đ | 250.000 đ | Ga Hà Nội, Bờ Hồ, Long Biên, Âu Cơ, Cầu Nhật Tân, Nhà ga T1, Nhà ga T2 |

Vé tháng liên tuyến 280.000 đ. HSSV giảm 50 % cả vé lượt và vé tháng; người cao tuổi, người khuyết tật miễn phí. Cảnh báo số dư thấp khi dưới 20.000 đ.

> Ký hiệu **S** trong bảng dưới là số dư đang hiện trên màn hình ngay trước bước đó. Nhãn khe cũng hiện số dư, ví dụ `Thẻ ảo Slot 1 [VB26000001 | 62.000 đ | Hoạt động]`.

---

## 1. Tổng quan dữ liệu một tuần (chức năng 9) · 3 phút

| ID | Thao tác | Kết quả mong đợi | Đạt |
|---|---|---|---|
| D-1.1 | Đăng nhập `admin / admin123` | Thấy mọi tab; thanh trạng thái báo đã kết nối Backend | [ ] |
| D-1.2 | **Báo cáo** → khoảng ngày 7 ngày gần nhất → **Xem báo cáo** | Biểu đồ *Lượt khách theo ngày* và *Doanh thu theo ngày* có số liệu cả 7 ngày; bảng theo tuyến 01, 32, 86; tổng hợp có Vé lượt, Vé tháng, Tiền nạp vào ví, Thẻ hoạt động, Thẻ trong DS đen = 2, **Giao dịch bất thường = 0** | [ ] |
| D-1.3 | **Chuyến đi** → mã thẻ `VB26000006` | Lịch sử chuyến tuyến 86 có trạm lên, trạm xuống, số trạm và tiền vé theo chặng (đã giảm 50 %) | [ ] |
| D-1.4 | **Hành khách và thẻ** → *Thẻ đã phát hành* | 13 thẻ với các trạng thái Hoạt động, Bị khóa (VB26000011), Báo mất (VB26000012), Hết hạn (VB26000014) | [ ] |

*Ý cần nói:* toàn bộ dữ liệu này được tạo bằng đúng luồng thật (Admin phát hành, máy bán vé nạp tiền, máy quẹt ghi chuyến), mỗi giao dịch đều do thẻ ký số và Backend đã đối soát hết.

## 2. Phát hành thẻ mới (chức năng 1, 3, 8) · 3 phút

| ID | Thao tác | Kết quả mong đợi | Đạt |
|---|---|---|---|
| D-2.1 | **Quản trị thẻ** → cắm *Thẻ ảo Slot 3 (Thẻ trắng mới)* → *Phát hành thẻ mới*: tìm "Hà", chọn **Lê Thu Hà**, Mã thẻ `VB26000003`, Mã PIN ban đầu `111111`, thời hạn 5 năm → **Phát hành và kích hoạt** | Báo thẻ VB26000003 đã sẵn sàng; trạng thái Hoạt động, số dư 0 đ, đối tượng HSSV | [ ] |
| D-2.2 | **Hàng đợi và APDU** → *Nhật ký APDU* | Thấy chuỗi lệnh phát hành: thẻ tự sinh cặp khóa RSA, gửi khóa công khai cho Backend; **PIN, hồ sơ, ảnh bị che**, không đọc được dạng rõ | [ ] |
| D-2.3 | Quay lại **Quản trị thẻ**, cắm *Slot 1* (thẻ đã phát hành) → thử phát hành lại với mã `VB99` | Nút **Phát hành và kích hoạt** (và nút cấp lại) bị mờ, không bấm được vì thẻ không phải thẻ trắng; khung *Thẻ đang cắm* vẫn hiện mã VB26000001 | [ ] |

*Ý cần nói:* khóa riêng RSA sinh ngay trên chip và không bao giờ rời thẻ. Backend chỉ giữ khóa công khai để kiểm chữ ký.

## 3. Máy bán vé: số dư, nạp tiền, lịch sử (chức năng 2, 4) · 3 phút

Tab **Máy bán vé**, cắm *Slot 1* (VB26000001, HSSV).

| ID | Thao tác | Kết quả mong đợi | Đạt |
|---|---|---|---|
| D-3.1 | Xem thông tin thẻ | Hiện số dư S, trạng thái, đối tượng HSSV. **Không hỏi PIN** để xem số dư | [ ] |
| D-3.2 | Nạp `50000`, PIN `000000` (sai) | "Sai mã PIN, còn 4 lần thử"; số dư vẫn S | [ ] |
| D-3.3 | Nạp `50000`, PIN `123456` | Nạp thành công, **số dư = S + 50.000 đ**. PIN đúng đặt lại số lần thử về 5 | [ ] |
| D-3.4 | **Nhập PIN để xem lịch sử** (`123456`) | Giao dịch mới nhất: Nạp tiền +50.000 đ; bên dưới là các lượt nạp/quẹt của cả tuần seed | [ ] |

*Ý cần nói:* mỗi lần nạp thì Backend ký lệnh nạp, chip cộng tiền và ghi bản ghi trong cùng một giao tác nguyên tử. Nếu rút thẻ giữa chừng thì không có trạng thái nửa vời.

## 4. Quẹt thẻ lên/xuống xe, giảm giá theo đối tượng (chức năng 5, 7) · 4 phút

Tab **Máy quẹt trên xe**: chọn *Tuyến xe buýt* và *Trạm hiện tại*, cắm thẻ, bấm **QUẸT LÊN XE** / **QUẸT XUỐNG XE**. **Không bước nào hỏi PIN.**

| ID | Thao tác | Kết quả mong đợi | Đạt |
|---|---|---|---|
| D-4.1 | Tuyến 01, trạm Bờ Hồ. Cắm *Slot 1* (HSSV) → **QUẸT LÊN XE** | "LÊN XE THÀNH CÔNG", trừ **3.500 đ** (7.000 × 50 %), số dư S − 3.500 | [ ] |
| D-4.2 | Tuyến 86, trạm Ga Hà Nội → **QUẸT LÊN XE** | Lên xe, **chưa trừ tiền** (tuyến theo chặng trừ khi xuống), nhắc "Nhớ quẹt thẻ khi xuống xe" | [ ] |
| D-4.3 | Đổi trạm sang Âu Cơ → **QUẸT XUỐNG XE** | Trừ (5.000 + 3 × 2.500) × 50 % = **6.250 đ** | [ ] |
| D-4.4 | Bấm **QUẸT XUỐNG XE** lần nữa | Từ chối: thẻ chưa quẹt lên xe; không trừ tiền | [ ] |
| D-4.5 | Tuyến 32. Cắm *demo-04* (người cao tuổi) → **QUẸT LÊN XE** | Lên xe, trừ **0 đ** | [ ] |

## 5. Vé tháng (chức năng 6, 7) · 4 phút

| ID | Thao tác | Kết quả mong đợi | Đạt |
|---|---|---|---|
| D-5.1 | **Máy quẹt**, tuyến 32. Cắm *Slot 2* (VB26000002, vé tháng tuyến 32) → **QUẸT LÊN XE** | Lên xe, "Đã dùng vé tháng, không trừ tiền"; số dư không đổi | [ ] |
| D-5.2 | Đổi sang tuyến 01 → **QUẸT LÊN XE** | **TỪ CHỐI**: "Vé tháng không áp dụng cho tuyến này"; hiện vé tháng của thẻ, giá lượt 7.000 đ, số dư S và nút **Trả bằng số dư** | [ ] |
| D-5.3 | Bấm **Trả bằng số dư** | Lên xe, trừ **7.000 đ** | [ ] |
| D-5.4 | **Máy bán vé**, cắm *Slot 2* → *Mua / gia hạn vé tháng*: một tuyến, tuyến 32 | Giá Backend báo **160.000 đ**; là gia hạn nên hạn mới = hạn hiện tại + 30 ngày | [ ] |
| D-5.5 | Nếu số dư dưới 160.000 đ: **Mua vé tháng** | Từ chối "Số dư không đủ, vé tháng giá 160.000 đ"; số dư không đổi. Nạp `100000` (PIN `123456`) | [ ] |
| D-5.6 | **Mua vé tháng**, PIN `123456` | Mua thành công, **số dư giảm 160.000 đ**, hạn vé tháng cộng thêm 30 ngày | [ ] |
| D-5.7 | *(tùy chọn)* **Máy quẹt**, tuyến 86, cắm *demo-07* (vé liên tuyến): lên Ga Hà Nội, xuống Nhà ga T2 | Cả hai lần quẹt đều 0 đ, đi bằng vé tháng | [ ] |

## 6. Từ chối thẻ không hợp lệ (chức năng 7) · 3 phút

**Máy quẹt**, tuyến 32, trạm bất kỳ. Lần lượt cắm từng thẻ → **QUẸT LÊN XE**. Mọi lần từ chối đều hiện **số dư còn lại** của thẻ.

| ID | Thẻ | Kết quả mong đợi | Đạt |
|---|---|---|---|
| D-6.1 | *demo-10* (HSSV, số dư thấp) | Lần đầu thường vẫn lên xe được (4.000 đ), kèm **cảnh báo số dư thấp**. Quẹt lại tới khi số dư dưới 4.000 đ: **TỪ CHỐI** vì không đủ số dư, chip không đổi | [ ] |
| D-6.2 | *demo-11* (bị khóa) | **TỪ CHỐI**: thẻ không hoạt động, Bị khóa | [ ] |
| D-6.3 | *demo-12* (báo mất) | **TỪ CHỐI**: "Thẻ nằm trong danh sách đen", kèm "Đã khóa chip của thẻ theo lệnh nhà phát hành" (máy online khóa luôn chip) | [ ] |
| D-6.4 | *demo-13* (danh sách đen) | **TỪ CHỐI**: thẻ nằm trong danh sách đen; chip bị khóa | [ ] |
| D-6.5 | *demo-14* (hết hạn hôm qua) | **TỪ CHỐI**: thẻ đã hết hạn | [ ] |

## 7. PIN và hồ sơ mã hóa (chức năng 2, 3) · 4 phút

Tab **Máy bán vé**.

| ID | Thao tác | Kết quả mong đợi | Đạt |
|---|---|---|---|
| D-7.1 | Cắm *Slot 1* → *Hồ sơ hành khách* | Chưa nhập PIN thì không hiện họ tên, ngày sinh, SĐT, ảnh | [ ] |
| D-7.2 | **Nhập PIN để xem hồ sơ** (`123456`) | Hiện hồ sơ Nguyễn Minh Anh và ảnh | [ ] |
| D-7.3 | Sửa SĐT thành `0912999888` → **Lưu hồ sơ (mã hóa AES trên thẻ)** | "Đã lưu hồ sơ lên thẻ và Backend". Rút, cắm lại: hồ sơ lại bị ẩn, nhập PIN thấy SĐT mới | [ ] |
| D-7.4 | Cắm *Slot 3* (VB26000003 vừa phát hành) → **Đổi mã PIN**: `111111` → `222222`, nhập lại `222222` | "Đã đổi mã PIN"; xem hồ sơ bằng `222222` vẫn thấy đủ dữ liệu (đổi PIN không làm mất hồ sơ) | [ ] |
| D-7.5 | Rút, cắm lại *Slot 3*. Xem hồ sơ, nhập sai `000000` **5 lần liên tiếp** | Còn 4, 3, 2, 1 lần; lần thứ 5: "Mã PIN đã bị khóa (sai quá 5 lần)". Nhập đúng `222222` cũng bị từ chối | [ ] |
| D-7.6 | **Hành khách và thẻ** → *Thẻ đã phát hành* | VB26000003: Bị khóa (Backend biết ngay) | [ ] |
| D-7.7 | **Quản trị thẻ**, cắm *Slot 3* → **Đặt lại PIN, ghi lại hồ sơ**, PIN mới `333333` | Thẻ về Hoạt động; xem hồ sơ bằng `333333` ở **Máy bán vé** thấy hồ sơ Lê Thu Hà được ghi lại từ Backend | [ ] |

*Ý cần nói:* hồ sơ trên chip được mã hóa AES bằng khóa tạo từ PIN. Không có PIN thì không đọc được, kể cả khi sao chép bộ nhớ thẻ.

## 8. Chống thẻ sao chép (chức năng 8) · 2 phút

`ban_sao_05` là bản sao toàn bộ chip VB26000005 lấy ngay sau seed (cùng khóa RSA, cùng số dư).

| ID | Thao tác | Kết quả mong đợi | Đạt |
|---|---|---|---|
| D-8.1 | **Máy quẹt**, tuyến 01. Cắm *demo-05* (thẻ thật) → **QUẸT LÊN XE** | Lên xe, trừ 7.000 đ. Bộ đếm giao dịch của thẻ tăng | [ ] |
| D-8.2 | Rút, cắm *Thẻ ảo: ban_sao_05* → **QUẸT LÊN XE** | **TỪ CHỐI**: "Phát hiện thẻ sao chép hoặc bị quay lui dữ liệu: bộ đếm ...", kèm "Đã báo gian lận về Backend, thẻ vào danh sách đen". Không trừ tiền | [ ] |
| D-8.3 | **Danh sách đen** → **Làm mới** | Có VB26000005, nguồn FRAUD | [ ] |
| D-8.4 | **Hàng đợi và APDU** → *Nhật ký APDU* | Thấy lệnh thử thách: máy gửi chuỗi ngẫu nhiên, thẻ ký bằng khóa riêng ở mỗi lần quẹt | [ ] |

*Ý cần nói:* chữ ký thử thách chặn thẻ giả không có khóa riêng. Bộ đếm giao dịch đã ký chặn bản sao chép lại toàn bộ chip. Sau khi bắt được bản sao, cả thẻ thật cũng bị chặn, vì mã thẻ đã bị lộ và hành khách phải ra quầy cấp lại.

## 9. Máy quẹt ngoại tuyến và đồng bộ (chức năng 8, 10) · 3 phút *(tùy chọn)*

| ID | Thao tác | Kết quả mong đợi | Đạt |
|---|---|---|---|
| D-9.1 | Terminal 1: **Ctrl+C** tắt Backend, chờ khoảng 20 giây | Thanh trạng thái Desktop chuyển sang Ngoại tuyến | [ ] |
| D-9.2 | **Máy quẹt**, tuyến 01, cắm *Slot 1* → **QUẸT LÊN XE** | "LÊN XE THÀNH CÔNG (NGOẠI TUYẾN)", trừ 3.500 đ; Chờ đồng bộ 1 | [ ] |
| D-9.3 | **Máy bán vé**, cắm *Slot 1* → nạp tiền | Báo cần kết nối Backend; không nạp được ngoại tuyến | [ ] |
| D-9.4 | Bật lại `./run-all.sh --backend-only --skip-build`, bấm **Đồng bộ ngay** | Chờ đồng bộ về 0, bị từ chối 0; **Chuyến đi** của VB26000001 có thêm chuyến ngoại tuyến | [ ] |

## 10. Quản trị trạng thái, cấp lại và thu hồi (chức năng 1) · 3 phút

Tab **Hành khách và thẻ** → *Thẻ đã phát hành*.

| ID | Thao tác | Kết quả mong đợi | Đạt |
|---|---|---|---|
| D-10.1 | Chọn VB26000009 → **Khóa**, lý do "Demo khóa". **Máy quẹt**: cắm *demo-09* → quẹt | Quẹt bị **TỪ CHỐI**: thẻ bị khóa | [ ] |
| D-10.2 | Chọn VB26000009 → **Mở khóa**; quẹt lại *demo-09* | Lên xe bình thường. Nếu chip đã bị khóa ở bước trước: **Quản trị thẻ**, cắm *demo-09* → **Áp trạng thái Backend lên chip** rồi quẹt lại | [ ] |
| D-10.3 | Chọn VB26000012 (thẻ báo mất của Trịnh Thị Thảo) → **Cấp lại...** | Chuyển sang **Quản trị thẻ**, phần *Cấp lại thẻ mất / hỏng* điền sẵn mã thẻ cũ | [ ] |
| D-10.4 | Cắm *Thẻ ảo: slot_4* (thẻ trắng), Mã thẻ mới `VB26000015`, PIN `444444` → **Cấp lại, chuyển số dư và vé tháng**, xác nhận | VB26000015 Hoạt động, **số dư bằng số dư của VB26000012** mà Backend đã ghi nhận; hồ sơ Trịnh Thị Thảo được ghi lại | [ ] |
| D-10.5 | **Danh sách đen** → **Làm mới** | VB26000012 nguồn REPLACED | [ ] |
| D-10.6 | *(tùy chọn)* Chọn VB26000013 → **Thu hồi**, lý do "Demo thu hồi", xác nhận | VB26000013: Đã thu hồi, nguồn REVOKED; không còn Mở khóa cho thẻ này | [ ] |

## 11. Báo cáo và nhật ký sau buổi demo (chức năng 9) · 2 phút

| ID | Thao tác | Kết quả mong đợi | Đạt |
|---|---|---|---|
| D-11.1 | **Báo cáo** → khoảng ngày = hôm nay → **Xem báo cáo** | Lượt khách và doanh thu hôm nay đã cộng thêm các lượt quẹt trong buổi demo; vé tháng có thêm 160.000 đ (D-5.6); Giao dịch bất thường vẫn 0 | [ ] |
| D-11.2 | **Nhật ký hệ thống**, từ khóa `VB26000005` | Có mục máy quẹt báo gian lận | [ ] |
| D-11.3 | **Nhật ký hệ thống**, hôm nay | Có phát hành VB26000003, đặt lại PIN, khóa/mở khóa VB26000009, cấp lại VB26000012 → VB26000015; mỗi mục ghi tài khoản thực hiện | [ ] |
| D-11.4 | Đăng xuất, đăng nhập `kiosk / kiosk123` | Chỉ thấy **Máy bán vé** và **Hàng đợi và APDU** (phân quyền theo vai trò) | [ ] |

## 12. Tài khoản nhân viên và tài khoản hành khách (chức năng 1, 11) · 4 phút *(làm cuối, vì thẻ VB26000008 bị báo mất)*

| ID | Thao tác | Kết quả mong đợi | Đạt |
|---|---|---|---|
| D-12.1 | Đăng nhập `admin` → tab **Tài khoản** → **Thêm tài khoản**: `quay.02`, họ tên "Nhân viên quầy 2", vai trò Máy bán vé, mật khẩu `TamThoi#2026` (hai lần) | Dòng mới, trạng thái "Hoạt động, phải đổi mật khẩu"; nhật ký có `USER_CREATE` | [ ] |
| D-12.2 | Đăng xuất, đăng nhập `quay.02 / TamThoi#2026` | Hộp thoại bắt đổi mật khẩu hiện ngay; bấm Hủy thì quay về màn hình đăng nhập | [ ] |
| D-12.3 | Đăng nhập lại, đổi mật khẩu thành `QuayMoi#2026` | Vào được **Máy bán vé**; thanh dưới hiện "Máy bán vé (Nhân viên quầy 2)" | [ ] |
| D-12.4 | Cắm **demo-08** → tab con **Tài khoản hành khách** → **Nhập PIN để mở** (PIN `123456`) | "Hành khách chưa có tài khoản" | [ ] |
| D-12.5 | Nhập tên `bui.khanh`, mật khẩu `HanhKhach#1` (hai lần) → **Tạo tài khoản**; rút thẻ | Báo đã tạo tài khoản | [ ] |
| D-12.6 | Đăng xuất, đăng nhập `bui.khanh / HanhKhach#1` | Chỉ có tab **Thẻ của tôi**, không có khe thẻ; thấy VB26000008, số dư, thời điểm đồng bộ, lịch sử giao dịch và chuyến đi | [ ] |
| D-12.7 | **Báo mất thẻ này** → nhập lý do → nhập sai mật khẩu, rồi nhập đúng | Lần sai bị từ chối, thẻ không đổi; lần đúng: trạng thái "Báo mất", nút báo mất tắt | [ ] |
| D-12.8 | Đăng nhập `terminal`, cắm demo-08, quẹt lên xe | **THẺ BỊ CHẶN** (báo mất); Admin thấy `CARD_REPORT_LOST` do `bui.khanh` (PASSENGER) trong nhật ký | [ ] |

---

## Câu hỏi thường gặp khi bảo vệ

| Câu hỏi | Trả lời ngắn | Chỗ minh họa |
|---|---|---|
| Vì sao quẹt lên xe không cần PIN? | Để quẹt nhanh. PIN chỉ cần cho thao tác nhạy cảm: xem/sửa hồ sơ, nạp tiền, mua vé tháng | D-4, D-3.2 |
| Khóa riêng nằm ở đâu? | Sinh trên chip lúc phát hành, không có lệnh APDU nào đọc ra được | D-2.2 |
| Làm sao biết thẻ không bị sao chép? | Mỗi lần quẹt thẻ ký chuỗi thử thách ngẫu nhiên. Bộ đếm giao dịch đã ký chỉ tăng, bản sao cũ bị lộ ngay | D-8 |
| Hành khách có tài khoản thì có nạp tiền được không? | Không. Tài khoản chỉ xem và tự báo mất; nạp tiền, mua vé vẫn cần thẻ và PIN vì số dư nằm trên chip và chỉ đổi theo lệnh có chữ ký | D-12.6 |
| Backend tin số dư từ đâu? | Chỉ từ bản ghi giao dịch có chữ ký thẻ, đối soát theo bộ đếm liên tiếp. Không tin số liệu máy khách tự khai | D-1.2 (bất thường = 0) |
| Mất mạng thì sao? | Máy quẹt vẫn kiểm chữ ký và danh sách đen đã tải, xếp hàng giao dịch rồi đồng bộ sau. Nạp tiền, mua vé thì bắt buộc online | D-9 |

## Chạy lại từ đầu

Mỗi lần seed lại sẽ có dữ liệu sạch cho buổi demo kế tiếp (dữ liệu cũ vẫn được giữ trong `backups/`):

```bash
# Đóng Desktop, tắt Backend trước
scripts/seed-demo.sh && mkdir -p cards/slot_4 && cp -r cards/demo-05 cards/ban_sao_05
```
