package cz.cvut.ear.bus2holiday.payment.webhook;

/** What happened to a verified Stripe event. Every outcome is acknowledged to Stripe with 200. */
public enum StripeWebhookOutcome {
    /** The event was applied to its payment. A payment already terminal kept its status. */
    PROCESSED,
    /** This event ID was processed before; the redelivery changed nothing. */
    DUPLICATE,
    /** No payment of this service matches the PaymentIntent. */
    UNMATCHED,
    /** The event type is not one this service acts on. */
    IGNORED
}
