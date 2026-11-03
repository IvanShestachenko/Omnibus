package cz.cvut.ear.bus2holiday.payment.application;

public class PaymentOperationException extends RuntimeException {

    public enum Reason {
        PAYMENT_NOT_FOUND,
        OWNERSHIP_MISMATCH,
        PAYMENT_ALREADY_IN_PROGRESS,
        PAYMENT_STATE_CONFLICT,
        PAYMENT_DECLINED,
        INVALID_PAYMENT_METHOD,
        CORE_NOT_FOUND,
        CORE_FORBIDDEN,
        CORE_EXPIRED,
        CORE_NOT_PAYABLE,
        CORE_BAD_RESPONSE,
        CORE_UNAVAILABLE,
        CORE_TIMEOUT,
        GATEWAY_BAD_RESPONSE,
        GATEWAY_UNAVAILABLE,
        PAYMENT_NOT_CONFIGURED
    }

    private final Reason reason;

    public PaymentOperationException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
