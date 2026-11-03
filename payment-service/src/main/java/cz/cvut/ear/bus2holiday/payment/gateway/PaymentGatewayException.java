package cz.cvut.ear.bus2holiday.payment.gateway;

public class PaymentGatewayException extends RuntimeException {

    public enum Reason {
        INVALID_PAYMENT_METHOD,
        INVALID_SESSION,
        UNAVAILABLE,
        NOT_CONFIGURED
    }

    private final Reason reason;

    public PaymentGatewayException(Reason reason) {
        super("Payment gateway request failed: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
