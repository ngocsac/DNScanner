<div align="center">
  <img src="app/src/main/res/drawable/dnscanner_logo.jpg" alt="Logo DNSCanner" width="108" />
  <h1>DNSCanner</h1>
  <p><strong>Quét và Đọc PDF</strong> — Gọn nhẹ, không quảng cáo, tối ưu cho dân văn phòng</p>
</div>

---

## Giới thiệu

**DNSCanner** là ứng dụng Android gọn nhẹ dành cho những người thường xuyên làm việc với hồ sơ, hợp đồng, chứng từ và tài liệu PDF mỗi ngày. Thay vì phải cài nhiều ứng dụng nặng máy và đầy quảng cáo, DNSCanner gói gọn trọn bộ công cụ **quét tài liệu**, **ghép CCCD chuẩn A4**, **đọc và chỉnh sửa PDF** trong một giao diện sạch sẽ, thao tác nhanh và bảo mật ngay trên thiết bị.

## Điểm nổi bật dành cho dân văn phòng

- **Không quảng cáo, không rườm rà**: Mở tài liệu tức thì, giao diện thoáng rõ để tập trung đọc và xử lý văn bản.
- **Mở trực tiếp PDF trên điện thoại**: Khi chạm mở hoặc chia sẻ bất kỳ tệp PDF nào từ Trình quản lý tệp, Email hay ứng dụng nhắn tin, bạn có thể chọn **Mở bằng DNSCanner** để đọc và chỉnh sửa ngay.
- **Gọn nhẹ & an toàn quyền riêng tư**: Chỉ sử dụng quyền Camera khi chụp quét, chọn ảnh và tệp PDF thông qua bộ chọn hệ thống của Android (không yêu cầu quyền truy cập toàn bộ bộ nhớ).
- **Bảo toàn dữ liệu tuyệt đối**: Ảnh gốc không bị xóa trong lúc xử lý hay xem lại; chỉ dọn tệp tạm sau khi tệp PDF cuối cùng đã được tạo, xác minh toàn vẹn và lưu vào thư viện. Các tệp PDF đã lưu không bao giờ bị tự động xóa.

## Tính năng chính

### 1. Quét tài liệu thông minh & Batch Studio
- **Chụp quét & nhập nhiều ảnh linh hoạt**: Tự động nhận diện 4 mép giấy theo thời gian thực qua CameraX và cho phép chọn cùng lúc nhiều ảnh từ thư viện.
- **Xử lý nền bền vững**: Ảnh được đưa vào hàng đợi xử lý nền ngay khi tiếp nhận, mỗi trang có trạng thái độc lập — một trang lỗi không làm dừng cả lô ảnh.
- **Cắt viền chính xác**: Kéo chỉnh 4 góc và 4 trung điểm cạnh kèm **lưới 3×3**, **kính lúp phóng đại 2.5×** và nút **Xem trước** trước khi áp dụng.
- **6 bộ lọc tài liệu chuyên dụng**: `Gốc`, `Tiêu chuẩn`, `Magic Color`, `Siêu nét`, `Thang xám` và `Đen trắng`.
- **Xuất PDF streaming an toàn**: Đóng gói JPEG trực tiếp vào PDF mà không nạp toàn bộ ảnh vào RAM, xác minh cấu trúc PDF (`header`, `xref`, `%%EOF` và số trang bằng `PdfRenderer`) trước khi lưu.

### 2. Ghép 2 mặt CCCD chuẩn giấy A4
- Tự động nhận diện thẻ, cắt sát mép, làm thẳng và khử bóng nhưng vẫn giữ màu sắc tự nhiên.
- Nút **Xoay** và **Cắt** bố trí trực quan ngay dưới mỗi khung ảnh mặt trước / mặt sau.
- Xuất đúng kích thước vật lý thẻ CCCD **ISO 85.6 × 54.0 mm (100%)** trên trang A4 (`210 × 297 mm`).
- **7 bộ lọc cho thẻ**: mặc định `Màu thẻ` (giữ tông da và nền bảo an tự nhiên) cùng 6 bộ lọc tài liệu.
- Thanh trượt tùy chỉnh linh hoạt kèm khung xem trước A4 trực tiếp:
  - **Kích thước thẻ**: `70% – 140%` (mặc định `100%`).
  - **Khoảng cách 2 mặt**: `0 – 40 mm` (mặc định `10 mm`).
  - **Lề trên**: `5 – 80 mm` (mặc định `22 mm`).

### 3. Trình đọc & chỉnh sửa PDF không quảng cáo
- **Đọc mượt, phóng to dễ dàng**: Hỗ trợ chạm đúp hoặc chụm 2 ngón phóng to (`1× – 3.5×`), cuộn trang nhẹ nhàng và hiển thị vị trí trang hiện tại.
- **Tô sáng (Highlight)**: Kéo tay trực tiếp lên văn bản với 4 màu (`Vàng`, `Xanh lá`, `Xanh dương`, `Hồng`), 3 độ dày nét, nút hoàn tác, tự động lưu nét vẽ và tùy chọn **Lưu vào PDF** để ghi vĩnh viễn.
- **Quản lý trang PDF toàn diện**:
  - **Di chuyển vị trí trang** lên/xuống để sắp xếp lại thứ tự.
  - **Xoay trang** 90° từng trang hoặc trực tiếp trong lúc đọc.
  - **Cắt viền trang PDF** bằng cùng bộ công cụ lưới 3×3 và kính lúp 2.5×.
  - **Xóa trang** không cần thiết (luôn giữ lại tối thiểu 1 trang).
- **Tách & Ghép PDF**:
  - **Tách PDF**: tách các trang đang chọn, tách theo khoảng trang (ví dụ `1-3, 5`), hoặc tách mỗi trang thành 1 tệp PDF riêng biệt.
  - **Ghép PDF**: nối thêm tệp PDF có sẵn trong thư viện hoặc chọn trực tiếp từ bộ nhớ điện thoại.
- **Lưu an toàn**: Cho phép lưu thành **bản mới** (giữ nguyên tệp gốc) hoặc **ghi đè** tệp hiện tại sau khi đã xác minh PDF hợp lệ.

## Hướng dẫn sử dụng nhanh

1. **Quét văn bản mới**: Tại màn hình chính chọn **Quét ngay** hoặc **Nhập ảnh**, kiểm tra/chỉnh sửa trong **Batch Studio** rồi xuất PDF.
2. **Ghép CCCD đi in**: Chọn **Ghép CCCD A4**, tải lên mặt trước và mặt sau, tinh chỉnh tỉ lệ/khoảng cách nếu cần rồi nhấn xuất PDF.
3. **Đọc & sửa PDF có sẵn**: Nhấn **Mở đọc PDF** trên màn hình chính (hoặc mở tệp PDF từ điện thoại và chọn **DNSCanner**). Dùng biểu tượng bút để **tô sáng** hoặc biểu tượng lưới để **sắp xếp, xoay, cắt, tách, ghép** trang.

## Thông tin kỹ thuật

- **Ngôn ngữ & UI**: Kotlin, Jetpack Compose, Material Design 3
- **Thành phần chính**: CameraX, Android `PdfRenderer`, `FileProvider`, SAF (`OpenDocument` / `OpenMultipleDocuments`), streaming PDF 1.4 writer (`FastPdfWriter`)
- **Nền tảng**: Android `minSdk 24` — `targetSdk 37`
- **Kiểm tra & build**:
  ```bash
  ./gradlew :app:assembleDebug
  ./gradlew :app:testDebugUnitTest
  ```
- **Lưu trữ cục bộ**: Toàn bộ phiên quét, thư viện PDF và nét tô sáng được lưu bền vững trong bộ nhớ nội bộ của ứng dụng (`filesDir`).
