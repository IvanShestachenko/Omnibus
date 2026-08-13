package cz.cvut.ear.bus2holiday.payment.core;

import java.math.BigDecimal;

/** Local representation of the Core Backend's internal payment contract. */
public record PaymentEligibility(
        Long id,
        BigDecimal amount,
        String currency,
        Long userId,
        ReservationStatus status,
        TripStatus tripStatus) {}
