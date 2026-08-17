package cz.cvut.ear.bus2holiday.payment.reservation;

public class ReservationTimeoutPaymentException extends RuntimeException {

    public ReservationTimeoutPaymentException(String message) {
        super(message);
    }

    public ReservationTimeoutPaymentException(String message, Throwable cause) {
        super(message, cause);
    }
}
