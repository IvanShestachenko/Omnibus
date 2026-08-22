package cz.cvut.ear.bus2holiday.exception;

public class PaymentEligibilityExpiredException extends RuntimeException {

    public PaymentEligibilityExpiredException(String message) {
        super(message);
    }
}
