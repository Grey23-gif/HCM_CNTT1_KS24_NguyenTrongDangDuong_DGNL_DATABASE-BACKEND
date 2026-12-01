package vn.rikkei.cinemabox.booking;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record BookingRequest(
        @NotNull(message = "customerId phải là số nguyên") Long customerId,
        @NotNull(message = "showtimeId phải là số nguyên") Long showtimeId,
        @NotNull(message = "quantity phải là số nguyên")
        @Min(value = 1, message = "quantity phải từ 1 đến 6")
        @Max(value = 6, message = "quantity phải từ 1 đến 6") Long quantity) {

    @JsonCreator
    public static BookingRequest fromJson(
            @JsonProperty("customerId") JsonNode customerId,
            @JsonProperty("showtimeId") JsonNode showtimeId,
            @JsonProperty("quantity") JsonNode quantity) {
        return new BookingRequest(integerValue(customerId), integerValue(showtimeId), integerValue(quantity));
    }

    private static Long integerValue(JsonNode value) {
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) {
            return null;
        }
        return value.longValue();
    }
}
