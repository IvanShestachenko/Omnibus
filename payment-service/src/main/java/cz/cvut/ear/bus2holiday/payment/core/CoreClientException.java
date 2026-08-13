package cz.cvut.ear.bus2holiday.payment.core;

public class CoreClientException extends RuntimeException {

    public enum Reason {
        NOT_FOUND,
        FORBIDDEN,
        EXPIRED,
        NOT_PAYABLE,
        BAD_RESPONSE,
        UNAVAILABLE,
        TIMEOUT
    }

    private final Reason reason;

    public CoreClientException(Reason reason) {
        super("Core Backend request failed: " + reason);
        this.reason = reason;
    }

    public CoreClientException(Reason reason, Throwable cause) {
        super("Core Backend request failed: " + reason, cause);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
