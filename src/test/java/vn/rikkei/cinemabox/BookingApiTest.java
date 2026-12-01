package vn.rikkei.cinemabox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:cinemabox_booking_test;DB_CLOSE_DELAY=-1;MODE=MySQL;LOCK_TIMEOUT=10000")
@AutoConfigureMockMvc
class BookingApiTest {
    private static final long GOLD_CUSTOMER = 1;
    private static final long STANDARD_CUSTOMER = 2;

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;

    @Test
    void goldDiscountRoundsFinalAmountDown() throws Exception {
        long showtimeId = createShowtime(5, 80001);

        postBooking(GOLD_CUSTOMER, showtimeId, 2)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNumber())
                .andExpect(jsonPath("$.customerId").value(GOLD_CUSTOMER))
                .andExpect(jsonPath("$.showtimeId").value(showtimeId))
                .andExpect(jsonPath("$.quantity").value(2))
                .andExpect(jsonPath("$.totalAmount").value(128001))
                .andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.paymentRef").isNotEmpty())
                .andExpect(jsonPath("$.createdAt").isNotEmpty());

        assertShowtimeState(showtimeId, 5, 3, 1, 2);
        assertThat(jdbc.queryForObject("select total_amount from bookings where showtime_id = ?", Long.class,
                showtimeId)).isEqualTo(128001L);
    }

    @Test
    void rejectsMissingOutOfRangeAndNonIntegerFields() throws Exception {
        List<String> invalidBodies = List.of(
                "{}",
                "{\"customerId\":2,\"showtimeId\":1,\"quantity\":0}",
                "{\"customerId\":2,\"showtimeId\":1,\"quantity\":7}",
                "{\"customerId\":2,\"showtimeId\":1,\"quantity\":2.5}",
                "{\"customerId\":2,\"showtimeId\":\"1\",\"quantity\":2}",
                "{");
        for (String body : invalidBodies) {
            mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
        }
    }

    @Test
    void returnsNotFoundForMissingCustomerOrShowtime() throws Exception {
        long showtimeId = createShowtime(4, 80000);

        postBooking(999999, showtimeId, 1)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));
        postBooking(STANDARD_CUSTOMER, 999999, 1)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));

        assertShowtimeState(showtimeId, 4, 4, 0, 0);
    }

    @Test
    void insufficientSeatsTakesPrecedenceOverPaymentAndLeavesDataUnchanged() throws Exception {
        long showtimeId = createShowtime(2, 400001);

        postBooking(STANDARD_CUSTOMER, showtimeId, 3)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("NOT_ENOUGH_SEATS"));

        assertShowtimeState(showtimeId, 2, 2, 0, 0);
    }

    @Test
    void paymentDeclineRollsBackSeatChangeAndLeavesNoBooking() throws Exception {
        long showtimeId = createShowtime(4, 250001);

        postBooking(STANDARD_CUSTOMER, showtimeId, 4)
                .andExpect(status().isPaymentRequired())
                .andExpect(jsonPath("$.error").value("PAYMENT_FAILED"));

        assertShowtimeState(showtimeId, 4, 4, 0, 0);
        postBooking(GOLD_CUSTOMER, showtimeId, 4).andExpect(status().isCreated());
        assertShowtimeState(showtimeId, 4, 0, 1, 4);
    }

    @Test
    void concurrentBookingsDoNotOversell() throws Exception {
        long showtimeId = createShowtime(9, 80000);
        Callable<MockHttpServletResponse> book = () -> postBooking(STANDARD_CUSTOMER, showtimeId, 2)
                .andReturn().getResponse();

        List<MockHttpServletResponse> responses = concurrently(Collections.nCopies(12, book));

        assertResponses(responses, 201, 4, null);
        assertResponses(responses, 409, 8, "NOT_ENOUGH_SEATS");
        assertShowtimeState(showtimeId, 9, 1, 4, 8);
    }

    @Test
    void concurrentPaymentDeclinesDoNotConsumeSeats() throws Exception {
        long showtimeId = createShowtime(15, 400001);
        List<Callable<MockHttpServletResponse>> requests = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            requests.add(() -> postBooking(STANDARD_CUSTOMER, showtimeId, 3).andReturn().getResponse());
            requests.add(() -> postBooking(GOLD_CUSTOMER, showtimeId, 2).andReturn().getResponse());
        }

        List<MockHttpServletResponse> responses = concurrently(requests);

        assertResponses(responses, 201, 4, null);
        assertResponses(responses, 402, 4, "PAYMENT_FAILED");
        assertShowtimeState(showtimeId, 15, 7, 4, 8);
    }

    @Test
    void concurrentCancellationReturnsSeatsExactlyOnce() throws Exception {
        long showtimeId = createShowtime(5, 80000);
        MockHttpServletResponse created = postBooking(STANDARD_CUSTOMER, showtimeId, 2)
                .andExpect(status().isCreated()).andReturn().getResponse();
        JsonNode booking = json.readTree(created.getContentAsByteArray());
        long bookingId = booking.get("id").longValue();
        Callable<MockHttpServletResponse> cancel = () -> mvc.perform(post("/api/bookings/{id}/cancel", bookingId))
                .andReturn().getResponse();

        List<MockHttpServletResponse> responses = concurrently(Collections.nCopies(2, cancel));

        assertResponses(responses, 200, 1, null);
        assertResponses(responses, 409, 1, "INVALID_STATE");
        MockHttpServletResponse cancelled = responses.stream().filter(response -> response.getStatus() == 200)
                .findFirst().orElseThrow();
        ObjectNode expected = booking.deepCopy();
        expected.put("status", "CANCELLED");
        assertThat(json.readTree(cancelled.getContentAsByteArray())).isEqualTo(expected);
        assertThat(jdbc.queryForObject("select status from bookings where id = ?", String.class, bookingId))
                .isEqualTo("CANCELLED");
        assertShowtimeState(showtimeId, 5, 5, 1, 0);
    }

    @Test
    void cancellationReturnsNotFoundForMissingBooking() throws Exception {
        mvc.perform(post("/api/bookings/{id}/cancel", 999999))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));
    }

    @Test
    void concurrentBookingAndCancellationKeepSeatCountConsistent() throws Exception {
        long showtimeId = createShowtime(10, 80000);
        List<Callable<MockHttpServletResponse>> requests = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            MockHttpServletResponse created = postBooking(STANDARD_CUSTOMER, showtimeId, 2)
                    .andExpect(status().isCreated()).andReturn().getResponse();
            long bookingId = json.readTree(created.getContentAsByteArray()).get("id").longValue();
            requests.add(() -> mvc.perform(post("/api/bookings/{id}/cancel", bookingId)).andReturn().getResponse());
        }
        for (int i = 0; i < 2; i++) {
            requests.add(() -> postBooking(STANDARD_CUSTOMER, showtimeId, 1).andReturn().getResponse());
        }

        List<MockHttpServletResponse> responses = concurrently(requests);

        assertResponses(responses, 200, 4, null);
        assertResponses(responses, 201, 2, null);
        assertShowtimeState(showtimeId, 10, 8, 6, 2);
    }

    @Test
    void databaseRejectsNegativeSeats() {
        long showtimeId = createShowtime(3, 80000);

        assertThatThrownBy(() -> jdbc.update("update showtimes set available_seats = -1 where id = ?", showtimeId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertShowtimeState(showtimeId, 3, 3, 0, 0);
    }

    private ResultActions postBooking(long customerId, long showtimeId, int quantity) throws Exception {
        return mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of(
                        "customerId", customerId, "showtimeId", showtimeId, "quantity", quantity))));
    }

    private long createShowtime(int seats, long price) {
        return new SimpleJdbcInsert(jdbc).withTableName("showtimes")
                .usingColumns("movie_id", "room_id", "start_time", "price", "available_seats")
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(Map.of("movie_id", 1, "room_id", 1,
                        "start_time", LocalDateTime.of(2026, 12, 5, 14, 0),
                        "price", price, "available_seats", seats)).longValue();
    }

    private void assertShowtimeState(long id, int initialSeats, int remainingSeats, int bookings, int confirmedSeats) {
        Integer actualRemaining = jdbc.queryForObject("select available_seats from showtimes where id = ?",
                Integer.class, id);
        Integer actualConfirmed = jdbc.queryForObject("""
                select coalesce(sum(quantity), 0) from bookings where showtime_id = ? and status = 'CONFIRMED'
                """, Integer.class, id);
        assertThat(actualRemaining).isEqualTo(remainingSeats).isNotNegative();
        assertThat(actualConfirmed).isEqualTo(confirmedSeats);
        assertThat(actualRemaining + actualConfirmed).isEqualTo(initialSeats);
        assertThat(jdbc.queryForObject("select count(*) from bookings where showtime_id = ?", Integer.class, id))
                .isEqualTo(bookings);
        assertThat(jdbc.queryForObject("""
                select count(*) from bookings
                where showtime_id = ? and status = 'CONFIRMED' and (payment_ref is null or trim(payment_ref) = '')
                """, Integer.class, id)).isZero();
    }

    private void assertResponses(List<MockHttpServletResponse> responses, int statusCode, int count,
                                 String errorCode) throws Exception {
        List<MockHttpServletResponse> matching = responses.stream()
                .filter(response -> response.getStatus() == statusCode).toList();
        assertThat(matching).withFailMessage("Expected %s responses with status %s, got statuses %s",
                count, statusCode, responses.stream().map(MockHttpServletResponse::getStatus).toList()).hasSize(count);
        if (errorCode != null) {
            for (MockHttpServletResponse response : matching) {
                assertThat(json.readTree(response.getContentAsByteArray()).get("error").asText()).isEqualTo(errorCode);
            }
        }
    }

    private List<MockHttpServletResponse> concurrently(List<Callable<MockHttpServletResponse>> requests)
            throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(requests.size());
        CountDownLatch ready = new CountDownLatch(requests.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<MockHttpServletResponse>> futures = new ArrayList<>();
            for (Callable<MockHttpServletResponse> request : requests) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Test requests did not start");
                    }
                    return request.call();
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<MockHttpServletResponse> responses = new ArrayList<>();
            for (Future<MockHttpServletResponse> future : futures) {
                responses.add(future.get(20, TimeUnit.SECONDS));
            }
            return responses;
        } finally {
            executor.shutdownNow();
        }
    }
}
