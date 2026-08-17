package cz.cvut.ear.bus2holiday.service;

import java.time.Duration;

final class ReservationPaymentPolicy {

    static final Duration PAYMENT_WINDOW = Duration.ofMinutes(10);

    private ReservationPaymentPolicy() {}
}
