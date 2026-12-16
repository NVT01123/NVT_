# Kế hoạch cải thiện dịch màn hình

Ba giai đoạn dưới đây là đề xuất cho các bản tiếp theo. Mốc so sánh là 0.31.0 trên vivo X300 Pro. Giữ nguyên thanh công cụ, thao tác khoanh vùng và cách cấp quyền hiện tại. Từng cải tiến có thể tắt độc lập khi kiểm thử.

## Chuẩn bị dữ liệu và đo bản hiện tại

- Dùng trang mẫu có văn bản đã biết và ảnh thử đã loại thông tin riêng tư. Bao gồm bài viết dài, danh sách sản phẩm, đoạn chat, nút ngắn, URL, giá tiền, nền sáng và tối, video cạnh văn bản, tiêu đề cố định.
- Lặp lại cùng chuỗi cuộn chậm, cuộn nhanh, đảo chiều và dừng. Tách lượt tải mô hình lần đầu khỏi lượt đã có mô hình.
- Ghi thời gian từ khi cuộn dừng đến khi bản dịch đúng vị trí xuất hiện, trung vị và phân vị 95, số lần OCR toàn màn hình, số dòng bị bỏ sót, lệch vị trí hoặc che nhau. Chỉ lưu số liệu trong bản thử nghiệm, không ghi ảnh hay chữ người dùng vào log.

## 1. Tái sử dụng bản dịch khi cuộn

Ưu tiên đầu tiên vì thay đổi này có thể kiểm chứng mà không đổi mô hình dịch.

- Trong ScreenChangeDetector, tìm độ dịch dọc giữa hai khung hình bằng cách so khớp nhiều dải ảnh. Loại thanh công cụ, vùng cố định và vùng động. Ảnh có lớp dịch chỉ dùng để phát hiện chuyển động. Xác nhận độ dịch trên ảnh sạch trước khi đặt lại nhãn.
- Trong ScreenService, dịch chuyển khung chữ theo độ lệch đã xác nhận. Kiểm tra lại nội dung từng vùng trước khi tái sử dụng. OCR phần mới xuất hiện và các dòng bị cắt ở mép, chừa khoảng chồng để ghép câu.
- Bỏ kết quả về muộn khi phiên, ngôn ngữ hoặc kích thước màn hình đã đổi. Quét toàn bộ nếu các dải không đồng thuận, trang đổi bố cục, có nhiều vùng cuộn độc lập hoặc người dùng nhảy xa.
- Mục tiêu thử nghiệm là giảm ít nhất 25% độ trễ trung vị sau cuộn ngắn, không tăng độ trễ phân vị 95 và không để nhãn của trang cũ trên trang mới.

## 2. Trình bày theo kiểu chữ gốc

- Bổ sung thông tin kiểu chữ vào khối OCR của ScreenText. Ước lượng vai trò tiêu đề, nội dung và nhãn nút theo chiều cao tương đối, khoảng trống, căn lề và độ dày nét. Khi thiếu bằng chứng, giữ kiểu hiện tại.
- Truyền thông tin kiểu chữ qua cả luồng toàn màn hình và cập nhật cục bộ. Chọn kiểu chữ trước khi đo trong CaptionText. Dùng ScreenCanvas để căn giữa nhãn nút khi xác định được tâm, giữ căn lề đoạn văn và kiểm tra nền trong CaptionBackground.
- Thử câu tiếng Việt có dấu, bản dịch dài gấp đôi, chữ trắng trên ảnh, danh sách hai cột và cỡ chữ hệ thống lớn. Kiểm tra bằng ảnh đối chiếu. Không cắt dấu, tràn khung, che nhãn cạnh bên hoặc làm chữ nhỏ hơn bản hiện tại chỉ để giữ kiểu đậm.

## 3. Tăng độ chính xác bằng ngữ cảnh

- Chuẩn bị ít nhất 100 câu có bản tham chiếu cho Trung → Việt, Anh → Việt và Trung → Anh. Tách lỗi OCR khỏi lỗi dịch bằng cách chạy cả văn bản chuẩn lẫn văn bản OCR. Chấm nghĩa, thuật ngữ, tên riêng, số liệu và độ tự nhiên.
- Thử ghép câu cùng đoạn, bảo toàn URL, email, mã sản phẩm và đơn vị. Tách bộ nhớ đệm theo mô hình, ngôn ngữ và ngữ cảnh để cùng một từ trên hai màn hình có thể nhận bản dịch khác nhau.
- Giữ ML Kit ngoại tuyến mặc định. Thử mô hình AI trên máy trước, đo RAM, độ trễ và nhiệt độ. Chỉ thử dịch trực tuyến khi người dùng chủ động chọn và biết phần văn bản nào sẽ được gửi. Không gửi ảnh màn hình cho dịch vụ dịch. Khi lỗi hoặc quá hạn, giữ kết quả cục bộ.
- So sánh ẩn tên mô hình. Chỉ đưa lựa chọn mới vào bản phát hành nếu giảm lỗi nghĩa trên tập thử và giữ nguyên toàn bộ chuỗi cần bảo vệ. Không chặn việc hiển thị bản dịch cục bộ khi chờ mô hình khác.

## Kiểm tra trước mỗi bản phát hành

Chạy lại tests/TranslationChecks.java và bổ sung ca hồi quy cho từng giai đoạn. Trên máy thật, thử bật/tắt liên tục, đổi ngôn ngữ lúc đang dịch, kéo thanh công cụ, xoay màn hình, ngắt mạng và chuyển sang Circle to Search. Kiểm tra cả vuốt hai cạnh và phím Back theo chuỗi trang con thứ hai → trang con thứ nhất → kết quả gốc → khoanh tiếp.

## Trạng thái bản thử 0.32.0

- Đã tích hợp so khớp cuộn dọc trên ảnh sạch, kiểm tra từng khung chữ, ghép hai dải cần đọc vào một ảnh OCR và quay về quét toàn bộ nếu thiếu dữ liệu. Chỉ tái dùng khoảng khớp liên tục dài nhất. Trang nhiều vùng chuyển động có thể vẫn quét lại.
- Đã tích hợp ước lượng độ đậm và căn giữa nhãn ngắn. Đây là suy đoán từ ảnh, chưa nhận biết được mọi phông chữ hay đường biên nút.
- Đã tích hợp từ điển theo ngữ cảnh lân cận cho pin, thanh toán, máy ảnh và bộ nhớ. Giữ câu quanh số liệu khi dịch được nguyên vẹn. Khi phát hiện giá trị đổi, tách chuỗi cần giữ trước khi dịch lại. Chưa có mô hình AI bổ sung được phê duyệt qua đánh giá. Không bật gửi chữ ra mạng.
- Kiểm tra máy phát triển bằng `sh tests/check.sh`. Dùng ba hằng số trong `TranslationOptions.java` để thử riêng từng thay đổi khi build. Bản có cả ba hằng số tắt chỉ dùng để so sánh từng tính năng, không tương đương hoàn toàn với APK 0.31.0.

### Đánh giá trên máy thật

Cài bản debug và dừng phiên chia sẻ trước khi chạy `sh tests/benchmark.sh`. Android khởi động lại tiến trình đích khi chạy instrumentation. APK kiểm thử được tạo bằng `./gradlew :app:assembleDebugAndroidTest`. Bộ thử chỉ vẽ chữ từ tệp `reference.tsv`, không yêu cầu quyền chụp màn hình. Lần đầu có thể cần mạng để tải mô hình ML Kit. Tệp kết quả nằm tại `app/build/review/translation.tsv`. Có 36 bộ câu, tạo 108 phép dịch. Mỗi phép thử dịch trực tiếp rồi nhận dạng và dịch ảnh. Vì phép dịch sau có thể dùng cache, không dùng thời gian này để kết luận tốc độ cuộn.

Để đo cuộn, chạy riêng từng lượt với cùng nội dung, cùng cỡ chữ và các mô hình đã tải. Lưu log bằng `"$HOME/Android/Sdk/platform-tools/adb" logcat -T 1 -s ScreenRelay:D > app/build/scroll.log`. Dừng ghi khi xong rồi chạy `python3 tests/compare.py --metrics app/build/scroll.log`. Chỉ so sánh các lượt cuộn không có thay đổi lớn khác. Thời gian tính từ lúc xác nhận thay đổi diện rộng đến lúc giao nhãn cho lớp hiển thị, chưa tính thời gian chờ ổn định và vẽ. Cần đối chiếu video trên máy để đo độ trễ người dùng nhìn thấy và đếm nhãn sai vị trí.

### Đối chiếu mô hình ngoại tuyến

Dùng `python3 tests/compare.py --run app/build/review/translation.tsv --runner /đường/dẫn/bộ-dịch-cục-bộ` với chương trình ngoại tuyến nhận ba đối số gồm mã nguồn, mã đích và câu thử, trả về một bản dịch qua stdout. Cũng có thể dùng `--candidate tên-tệp` gồm 108 dòng theo thứ tự của tệp kết quả. Không dùng dữ liệu màn hình người dùng. So sánh cột A và B trong `blind.tsv` theo nghĩa, thuật ngữ, tên/số và mức tự nhiên. Mỗi cột chấm A, B hoặc hòa. Chỉ mở `key.tsv` sau khi chấm, chữ cái trong khóa là vị trí ML Kit. Kiểm tra riêng lỗi OCR bằng cột `ocr` và bản dịch sau OCR bằng cột `pipeline`. Chưa đo RAM, nhiệt độ, tốc độ hoặc chất lượng trên vivo.
