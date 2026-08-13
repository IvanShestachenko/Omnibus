package cz.cvut.ear.bus2holiday.dao.projection;

import cz.cvut.ear.bus2holiday.model.enums.ReservationStatus;
import cz.cvut.ear.bus2holiday.model.enums.TripStatus;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/** Minimal booking snapshot required before a payment can be initiated. */
public interface PaymentEligibilityProjection {

    Long getId();

    BigDecimal getAmount();

    Long getUserId();

    ReservationStatus getStatus();

    TripStatus getTripStatus();

    OffsetDateTime getCreatedAt();
}
