package cz.cvut.ear.bus2holiday.payment.reservation;

public class ReservationClosurePaymentException extends RuntimeException {

    public ReservationClosurePaymentException(String message) {
        super(message);
    }

    public ReservationClosurePaymentException(String message, Throwable cause) {
        super(message, cause);
    }
}
