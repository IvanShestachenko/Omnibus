package cz.cvut.ear.bus2holiday.payment.refund;

public class PaymentRefundException extends RuntimeException {

    public PaymentRefundException(String message) {
        super(message);
    }

    public PaymentRefundException(String message, Throwable cause) {
        super(message, cause);
    }
}
