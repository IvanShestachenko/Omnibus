package cz.cvut.ear.bus2holiday.dto.response;

import cz.cvut.ear.bus2holiday.model.enums.ReservationStatus;
import cz.cvut.ear.bus2holiday.model.enums.TripStatus;

import java.math.BigDecimal;

/** Stable Core Backend contract consumed by the Payment Service. */
public record InternalPaymentEligibilityResponse(
        Long id,
        BigDecimal amount,
        String currency,
        Long userId,
        ReservationStatus status,
        TripStatus tripStatus) {}
