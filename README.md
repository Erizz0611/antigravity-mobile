# Antigravity Mobile (Android APK)

Ứng dụng Android bọc trực tiếp `https://antigravity.google.com` bằng nhân trình duyệt **Mozilla GeckoView** (hỗ trợ đăng nhập Google/Passkey không bị lỗi `disallowed_useragent`, chạy toàn màn hình, giữ session, upload tệp/ảnh, xử lý popup OAuth, tải tệp xuống và tự kiểm tra cập nhật từ GitHub Releases).

## Cách tải và cài đặt trên điện thoại Android

1. Mở mục **Releases** ở cột bên phải repo (hoặc truy cập `https://github.com/Erizz0611/antigravity-mobile/releases/latest`).
2. Tải trực tiếp file **`Antigravity-Mobile-arm64.apk`**.
3. Mở file `.apk` trên điện thoại và cho phép **Cài đặt ứng dụng từ nguồn không xác định** rồi cài đặt như bình thường.

## Tính năng chính

- **Toàn màn hình & Dark mode (`#1F1F1F`)**: Khớp giao diện Antigravity, tự đẩy khung nhập chat lên trên bàn phím khi gõ.
- **Đăng nhập Google, Passkey & OAuth popup**: Giữ phiên đăng nhập lâu dài, mở cửa sổ xác thực Google/GitHub ngay trong app.
- **Upload tệp / ảnh & tải xuống**: Hỗ trợ đính kèm nhiều tệp/code/ảnh vào khung chat và lưu tệp tải xuống trực tiếp qua `MediaStore.Downloads`.
- **Nút nổi cạnh phải (kéo lên/xuống được)**: Bấm để tải lại trang, chuyển chế độ **Máy tính / Điện thoại**, về trang chủ, mở bằng trình duyệt ngoài hoặc **Kiểm tra cập nhật**.
- **Tự kiểm tra & cài bản cập nhật trong app**: Tự đối chiếu `version.json` từ GitHub Releases mới nhất, kiểm tra SHA-256 trước khi cài đặt.

## Ký APK bằng Keystore cố định (để cập nhật đè không mất đăng nhập)

Để mỗi bản APK build trên GitHub Actions dùng chung 1 chữ ký số (cài đè cập nhật trực tiếp không phải gỡ bản cũ):
1. Tạo 4 GitHub Actions Secrets trong `Settings -> Secrets and variables -> Actions`: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` (thông số đã lưu sẵn trong file nội bộ `.signing/GITHUB_SECRETS.txt`, không đẩy lên Git).
2. Chạy lại workflow `Build Android APK` là từ đó về sau mọi bản cập nhật đều ký cố định.
