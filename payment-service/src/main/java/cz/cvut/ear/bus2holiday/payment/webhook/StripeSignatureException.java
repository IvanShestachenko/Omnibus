package cz.cvut.ear.bus2holiday.payment.webhook;

/** A webhook request whose {@code Stripe-Signature} does not prove that Stripe sent it. */
public class StripeSignatureException extends RuntimeException {

    public enum Reason {
        MISSING_HEADER,
        MALFORMED_HEADER,
        NO_MATCHING_SIGNATURE,
        TIMESTAMP_OUTSIDE_TOLERANCE
    }

    private final Reason reason;

    public StripeSignatureException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
