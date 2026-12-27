# MediaSlim (Android)

App nén ảnh & video cũ **tại chỗ** (không di chuyển, không đổi tên), giữ nguyên EXIF/ngày chụp & `lastModified`.

## Tính năng chính
- **Quét 1 lần & ghi nhớ**: lưu danh sách file đã nén hoặc đã tối ưu vào SQLite (`mediaslim_history.db`). Lần sau mở app quét sẽ bỏ qua ngay lập tức.
- **Video**: nén phần cứng **H.265 (HEVC)** về **1080p • 24fps** (tự giữ tỷ lệ dọc/ngang).
- **Ảnh (JPG/JPEG)**: nén chất lượng **82%**, copy nguyên bộ **EXIF** (ngày chụp, GPS, thông số máy ảnh, hướng xoay), tự bỏ qua ảnh động Motion Photo.
- **Ghi đè an toàn (atomic)**: chỉ ghi đè khi file nén hợp lệ và giảm ít nhất **15%** dung lượng, sau đó khôi phục `lastModified` gốc.

## Cách build APK bằng GitHub Actions (không cần PC)
1. Giải nén file này và đẩy toàn bộ lên một repo GitHub mới (nhánh `main`).
2. Vào tab **Actions** → chọn workflow **Build Debug APK** → bấm **Run workflow** (hoặc tự chạy khi push).
3. Tải artifact **`MediaSlim-debug-apk`** về giải nén và cài lên máy.
4. Mở app → cấp quyền **Quản lý tất cả tệp** → bấm **Quét kho ảnh/video**.
