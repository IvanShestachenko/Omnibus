package cz.cvut.ear.bus2holiday.dto.response;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

public record ReservationNotificationResponse(
        String bookingReference,
        String userEmail,
        String userFirstName,
        String userLastName,
        String status,
        String cancelReason,
        BigDecimal totalAmount,
        String currency,
        String routeName,
        OffsetDateTime departureDatetime,
        OffsetDateTime arrivalDatetime,
        String originTerminalName,
        String targetTerminalName,
        String driverName,
        String busName,
        String busRegistrationNumber,
        List<PassengerSummary> passengers,
        boolean isUserBanned
) {
    public record PassengerSummary(
            String firstName,
            String lastName,
            String seatNumber,
            boolean isPanoramic
    ) {}
}
