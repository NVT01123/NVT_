# Screen Relay

Ứng dụng dịch màn hình và tìm kiếm vùng khoanh cho Android 14 trở lên, ưu tiên vivo X300 Pro bản nội địa. App dùng MediaProjection và quyền hiển thị trên ứng dụng khác.

## Build và cài

Dùng JDK 17 trở lên, Android SDK Platform 35, Android SDK Build-Tools 36.0.0 và Google Maven để tải ML Kit. Gradle tìm SDK qua `sdk.dir` trong `local.properties` hoặc biến `ANDROID_HOME`. Nếu dùng đường dẫn SDK khác, chỉnh cấu hình Gradle và đường dẫn `adb` bên dưới.

```sh
./gradlew :app:assembleDebug &&
  "$HOME/Android/Sdk/platform-tools/adb" install -r app/build/outputs/apk/debug/app-debug.apk
```

Nếu OriginOS trả về `INSTALL_FAILED_ABORTED: User rejected permissions`, giữ điện thoại mở khóa, chạy lại lệnh cài và xác nhận hộp thoại cài đặt trên điện thoại nếu xuất hiện. Nếu vẫn lỗi, chép APK vào thư mục Tải xuống và mở bằng **Quản lý tệp** (`文件管理`):

```sh
"$HOME/Android/Sdk/platform-tools/adb" push app/build/outputs/apk/debug/app-debug.apk /sdcard/Download/ScreenRelay.apk
```

Nếu trình cài đặt yêu cầu, cho phép **Quản lý tệp** cài ứng dụng từ nguồn này (`安装未知应用`), rồi chọn cài đặt hoặc cập nhật.

## Kích hoạt và sử dụng

1. Mở **Screen Relay** và bật **Hiển thị trên ứng dụng khác** cho app. Quyền này cho phép vẽ thanh công cụ và bản dịch lên ứng dụng đang mở.
2. Trên vivo, tìm **快捷操作按键** trong Cài đặt, chọn nhấn giữ (**长按**) rồi chọn mở **Screen Relay** nếu OriginOS liệt kê app.
3. Khi đang trong ứng dụng cần đọc, nhấn giữ nút trái. Xác nhận **chia sẻ màn hình** trong hộp thoại Android khi mở phiên mới. Nếu có mục chọn phạm vi, chọn **Toàn bộ màn hình** để có thể dịch khi chuyển ứng dụng. Dùng tay nắm **⠿** để kéo thanh công cụ. Bấm nút tròn **×** để đóng thanh công cụ và tạm ngừng lấy ảnh. Nhấn giữ nút trái để mở lại trong cùng phiên. Dừng phiên từ chỉ báo chia sẻ của hệ thống. Sau khi Android kết thúc phiên, chẳng hạn khi khóa màn hình, lần mở tiếp theo cần xác nhận lại.
4. Chọn **Tiếng Việt** hoặc **English** và bấm **Bật dịch**. Các dòng được đối chiếu giữa hai bộ nhận dạng trước khi gộp thành đoạn. URL và email được giữ nguyên. App thu cỡ chữ hoặc dàn lại đoạn nhiều dòng để hiển thị toàn bộ bản dịch trong vùng chữ gốc. Màu nền lấy từ vùng ảnh xung quanh. Khi một vùng nhỏ thay đổi, app kiểm tra lại vùng đó và giữ bản dịch xung quanh. Khi thay đổi lan rộng, chẳng hạn cuộn trang, app cập nhật toàn bộ nội dung sau khi khung hình ổn định.
5. Khi dịch đang tắt, vẽ vòng khoanh trực tiếp trên màn hình đang hiển thị. Khi nhấc tay, Screen Relay lấy ảnh vùng đã chọn, gửi tới Google Lens và hiển thị trang kết quả. Cần kết nối được tới Google. Vuốt từ cạnh trái hoặc phải hay nhấn phím Quay lại để trở về trang trước. Tại trang kết quả gốc, Quay lại đóng bảng kết quả và cho phép khoanh tiếp.

OCR tiếng Trung và Latin đi kèm APK. ML Kit tải mô hình dịch theo cặp ngôn ngữ lần đầu, sau đó chạy dịch trên máy. Khung hình dùng để nhận dạng được xử lý trong bộ nhớ. Vùng ảnh khoanh để tìm kiếm được gửi tới Lens theo luồng tải ảnh của trình duyệt. Android bảo vệ những vùng màn hình có `FLAG_SECURE`.

Cần xác nhận trên máy thật rằng OriginOS liệt kê APK trong danh sách gán phím và cho lớp phủ giữ thao tác cuộn. Khi thử, hãy kiểm tra dừng chia sẻ, dịch và cuộn một trang có cả tiếng Trung lẫn ngôn ngữ đích, đổi ngôn ngữ, và khoanh vùng ảnh để mở kết quả Lens.
