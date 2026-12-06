# Antigravity Mobile (Android APK)

Ứng dụng Android bọc trực tiếp `https://antigravity.google.com` bằng nhân trình duyệt **Mozilla GeckoView** (hỗ trợ đăng nhập Google không bị lỗi `disallowed_useragent`, chạy toàn màn hình, giữ session, upload tệp/ảnh, xử lý popup OAuth, tải tệp xuống và chuyển đổi giao diện Điện thoại / Máy tính).

## Cách tải và cài đặt trên điện thoại Android

1. Mở mục **Releases** ở cột bên phải repo (hoặc truy cập `https://github.com/Erizz0611/antigravity-mobile/releases/latest`).
2. Tải trực tiếp file **`Antigravity-Mobile-arm64.apk`**.
3. Mở file `.apk` trên điện thoại và cho phép **Cài đặt ứng dụng từ nguồn không xác định** (nếu máy hỏi) rồi cài đặt như bình thường.

## Tính năng chính

- **Toàn màn hình & Dark mode (`#1F1F1F`)**: Khớp giao diện Antigravity, tự đẩy khung nhập chat lên trên bàn phím khi gõ.
- **Đăng nhập Google & OAuth popup**: Giữ phiên đăng nhập lâu dài, mở cửa sổ xác thực Google/GitHub ngay trong app.
- **Upload tệp / ảnh & tải xuống**: Hỗ trợ đính kèm nhiều tệp/ảnh vào khung chat và tải file qua `DownloadManager`.
- **Nút nổi cạnh phải (kéo lên/xuống được)**: Bấm để tải lại trang, chuyển chế độ **Máy tính / Điện thoại**, về trang chủ hoặc mở bằng trình duyệt ngoài.
- **Tự động build APK bằng GitHub Actions**: Mỗi lần push lên nhánh `main`, workflow `.github/workflows/build-apk.yml` tự động build và cập nhật bản phát hành mới nhất.
