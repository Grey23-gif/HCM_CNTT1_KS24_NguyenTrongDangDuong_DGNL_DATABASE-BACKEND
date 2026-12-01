# Bài làm CinemaBox – Database + Backend

Họ tên: Nguyễn Trọng Đăng Dương
Mã sinh viên: PTIT-HCM-081
Lớp: K24-CNTT1

## Pha 1 (không dùng AI)

Tự đánh dấu phần đã xong trước mốc 1 (chỉ để GV tham khảo, không thay cho kết quả chấm):

- [x] I1  - [x] I2  - [x] I3  - [x] Endpoint GET /api/rooms/{id}
- [x] F1  - [x] F2  - [x] F3  - [x] API khách hàng (tạo, xem, danh sách, validate, lỗi)

Ghi chú (nếu có):

## Pha 2 (được dùng AI)

### Cách bạn chống bán vượt số ghế khi nhiều người đặt cùng lúc

`BookingService` dùng giao dịch `@Transactional` và khóa ghi `PESSIMISTIC_WRITE` trên dòng suất chiếu trước khi đọc số ghế. Yêu cầu cho cùng suất chiếu chờ giao dịch đang giữ khóa kết thúc rồi mới kiểm tra lại số ghế, nên quyết định trả `409 NOT_ENOUGH_SEATS` dựa trên số ghế đã cập nhật. Khóa được giữ trong lúc gọi cổng thanh toán, vì vậy mỗi lần gọi khoảng 80 ms làm các yêu cầu cho cùng suất chiếu chờ thêm. Hủy vé khóa dòng vé trước, rồi dùng cùng khóa dòng suất chiếu để trả ghế đúng một lần. Các test đồng thời đối chiếu mã HTTP, số vé xác nhận, mã thanh toán và đẳng thức `ghế ban đầu = ghế còn lại + tổng quantity của vé CONFIRMED` trong H2.

### Cách bạn hoàn tác khi thanh toán lỗi

Ứng dụng giảm số ghế trên thực thể đang nằm trong giao dịch, rồi tính phí qua `PaymentGateway.charge` với số tiền đã tính theo hạng khách. Khi cổng thanh toán ném `PaymentFailedException`, ngoại lệ runtime đi ra khỏi service, Spring rollback giao dịch và nhả khóa. Bản ghi `CONFIRMED` chỉ được tạo sau khi cổng thanh toán trả mã giao dịch. Trình xử lý lỗi chuyển ngoại lệ thành `402 PAYMENT_FAILED`. Test kiểm tra trực tiếp số ghế và số vé sau khi bị từ chối, sau đó đặt lại thành công đúng số ghế vừa yêu cầu.

### Test bạn đã viết (tên lớp, tên test, mỗi test kiểm tra điều gì)

Lớp `BookingApiTest` gửi yêu cầu qua Spring MVC và kiểm tra dữ liệu đã commit bằng JDBC trên một cơ sở dữ liệu H2 riêng cho lớp test. Chạy `./gradlew.bat test` trên Windows cho kết quả 13/13 test đạt, gồm 11 test mới và 2 test có sẵn.

| Test | Kiểm tra |
|---|---|
| `goldDiscountRoundsFinalAmountDown` | Khách GOLD mua 2 vé giá 80.001 đồng, thanh toán 128.001 đồng. API trả 201 và dữ liệu lưu đúng. |
| `rejectsMissingOutOfRangeAndNonIntegerFields` | Thiếu trường, sai kiểu, số lượng ngoài khoảng và JSON lỗi đều trả `400 VALIDATION_FAILED`. |
| `returnsNotFoundForMissingCustomerOrShowtime` | Khách hoặc suất chiếu không tồn tại trả `404 NOT_FOUND`. Số ghế và số vé giữ nguyên. |
| `insufficientSeatsTakesPrecedenceOverPaymentAndLeavesDataUnchanged` | Yêu cầu thiếu ghế trả `409 NOT_ENOUGH_SEATS` ngay cả khi số tiền vượt hạn mức thanh toán. Dữ liệu giữ nguyên. |
| `paymentDeclineRollsBackSeatChangeAndLeavesNoBooking` | Lỗi `402 PAYMENT_FAILED` giữ đủ 4 ghế và không tạo vé. Khách GOLD sau đó đặt được cả 4 ghế. |
| `concurrentBookingsDoNotOversell` | 12 yêu cầu đồng thời mua 2 vé vào suất còn 9 ghế. Có 4 yêu cầu thành công, 8 yêu cầu trả 409 và còn đúng 1 ghế. |
| `concurrentPaymentDeclinesDoNotConsumeSeats` | 4 yêu cầu thành công xen với 4 yêu cầu bị từ chối thanh toán. Suất 15 ghế bán 8 vé đã xác nhận và còn 7 ghế. |
| `concurrentCancellationReturnsSeatsExactlyOnce` | Hai yêu cầu hủy cùng một vé trả một `200` và một `409 INVALID_STATE`. Nội dung phản hồi cập nhật trạng thái và ghế chỉ được trả một lần. |
| `cancellationReturnsNotFoundForMissingBooking` | Hủy vé không tồn tại trả `404 NOT_FOUND`. |
| `concurrentBookingAndCancellationKeepSeatCountConsistent` | 4 yêu cầu hủy và 2 yêu cầu đặt chạy đồng thời trên cùng suất. Tất cả thành công, cuối cùng còn 8 ghế và 2 vé đã xác nhận. |
| `databaseRejectsNegativeSeats` | Lệnh SQL đặt `available_seats = -1` bị ràng buộc `CHECK` từ chối. Số ghế giữ nguyên. |

### Nhật ký dùng AI

Các dòng bên dưới ghi lại các phần của yêu cầu gửi Codex trong lần làm này và quyết định triển khai tương ứng.

| # | Bạn hỏi AI điều gì | AI gợi ý gì | Bạn giữ / sửa / bỏ, vì sao |
|---|---|---|---|
| 1 | Lập kế hoạch rồi triển khai đặt vé an toàn khi nhiều yêu cầu vào cùng một suất. | Dùng khóa ghi mức dòng trong giao dịch, kiểm tra ghế sau khi lấy khóa. | Giữ vì cơ sở dữ liệu quản lý khóa và nhả khóa cùng giao dịch. Kiểm chứng bằng 12 yêu cầu cạnh tranh 9 ghế, so số phản hồi 201 và 409 với số ghế và vé lưu trong H2. |
| 2 | Hoàn tác khi cổng thanh toán từ chối và viết test tự động. | Để `PaymentFailedException` đi ra khỏi giao dịch, tạo vé sau khi có mã thanh toán, rồi ánh xạ lỗi tại lớp HTTP. | Giữ để Spring rollback trước khi trả 402. Dùng `FakePaymentGateway` có sẵn và cấu hình giá vé vượt hạn mức cho khách STANDARD để kiểm chứng lỗi, rồi đặt thành công lại trên cùng suất. |
| 3 | Làm phần nâng cao về hủy vé, ghế âm và xử lý đồng thời. | Khóa dòng vé và dòng suất chiếu khi hủy, thêm `CHECK` và kiểm tra bằng nhiều luồng. | Giữ khóa dòng vé để chỉ một yêu cầu hủy có thể trả ghế. Bổ sung test đặt xen hủy để hai luồng cập nhật cùng số ghế và test thực thi SQL trực tiếp để kiểm chứng ràng buộc. |
