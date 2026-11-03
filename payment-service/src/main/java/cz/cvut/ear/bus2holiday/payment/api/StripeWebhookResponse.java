package cz.cvut.ear.bus2holiday.payment.api;

import cz.cvut.ear.bus2holiday.payment.webhook.StripeWebhookOutcome;

/** Shown in the Stripe Dashboard next to each delivery, which makes them easier to audit. */
public record StripeWebhookResponse(StripeWebhookOutcome outcome) {}
