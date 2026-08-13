package cz.cvut.ear.bus2holiday.payment.core;

/** Outbound port used instead of reading the Core Backend database. */
public interface BookingEligibilityClient {

    PaymentEligibility getEligibility(Long reservationId);
}
