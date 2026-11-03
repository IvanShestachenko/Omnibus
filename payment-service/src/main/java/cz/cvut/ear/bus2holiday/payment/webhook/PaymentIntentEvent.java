package cz.cvut.ear.bus2holiday.payment.webhook;

import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentState;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * A verified Stripe PaymentIntent event, reduced to what this service acts on.
 *
 * @param paymentToken the token this service put in the intent's metadata, or {@code null} when
 *     the intent carries none (it was not created by Omnibus)
 * @param state the outcome the event reports, in provider-neutral terms. {@code REQUIRES_ACTION}
 *     means the event only announces the session and changes no status.
 */
public record PaymentIntentEvent(
        String eventId,
        String eventType,
        String paymentIntentId,
        UUID paymentToken,
        BigDecimal amount,
        String currency,
        GatewayPaymentState state) {}
