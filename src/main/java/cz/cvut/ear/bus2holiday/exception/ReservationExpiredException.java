package cz.cvut.ear.bus2holiday.exception;

public class ReservationExpiredException extends IllegalStateException {
    public ReservationExpiredException(String message) {
        super(message);
    }
}
