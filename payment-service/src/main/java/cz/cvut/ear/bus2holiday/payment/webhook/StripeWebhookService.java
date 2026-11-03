package cz.cvut.ear.bus2holiday.payment.webhook;

import cz.cvut.ear.bus2holiday.payment.application.PaymentSnapshot;
import cz.cvut.ear.bus2holiday.payment.application.PaymentTransactionService;
import cz.cvut.ear.bus2holiday.payment.domain.PaymentStatus;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentState;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/**
 * Records what Stripe reports about a payment when the browser does not come back to say so: the
 * tab closed after 3-D Secure, or this service stopped between creating a PaymentIntent and
 * storing its ID.
 *
 * <p>It is the push counterpart of {@code /api/payments/confirm} and changes a payment the same
 * way, through {@link PaymentTransactionService#applyProviderNotification}. Whichever of the two
 * arrives first moves the payment; the other finds it terminal and leaves it. A completed payment
 * then reaches Core through the same CDC flow, whatever recorded it.
 *
 * <p>The event ID and the payment change commit in one transaction. A redelivery of the same
 * event is therefore a no-op, and a failure rolls both back, so the error response makes Stripe
 * deliver the event again.
 */
@Service
public class StripeWebhookService {

    private static final Logger LOG = LoggerFactory.getLogger(StripeWebhookService.class);

    private final ProcessedStripeEventRepository processedEvents;
    private final PaymentTransactionService transactions;

    public StripeWebhookService(
            ProcessedStripeEventRepository processedEvents,
            PaymentTransactionService transactions) {
        this.processedEvents = processedEvents;
        this.transactions = transactions;
    }

    @Transactional
    public StripeWebhookOutcome handle(PaymentIntentEvent event) {
        if (processedEvents.recordIfAbsent(
                        event.eventId(), event.eventType(), event.paymentIntentId())
                == 0) {
            return StripeWebhookOutcome.DUPLICATE;
        }

        Optional<PaymentSnapshot> payment =
                transactions.applyProviderNotification(
                        event.paymentIntentId(),
                        event.paymentToken(),
                        event.amount(),
                        event.currency(),
                        event.state());
        if (payment.isEmpty()) {
            reportUnmatched(event);
            return StripeWebhookOutcome.UNMATCHED;
        }

        PaymentStatus status = payment.get().status();
        if (event.state() == GatewayPaymentState.SUCCEEDED
                && status != PaymentStatus.COMPLETED
                && status != PaymentStatus.REFUNDED) {
            // Money was taken, but the payment had already ended another way. No transition
            // leads back to COMPLETED, so this needs a person, not a retry.
            LOG.error(
                    "Stripe reports PaymentIntent {} succeeded, but its payment is {}."
                            + " Reconcile the charge manually, for example by refunding it in"
                            + " the Stripe Dashboard.",
                    event.paymentIntentId(),
                    status);
        }
        return StripeWebhookOutcome.PROCESSED;
    }

    private void reportUnmatched(PaymentIntentEvent event) {
        if (event.paymentToken() == null) {
            // The account may serve other integrations; an intent without our metadata is theirs.
            LOG.info(
                    "Ignored {} for PaymentIntent {}: it was not created by this service",
                    event.eventType(),
                    event.paymentIntentId());
        } else if (event.state() == GatewayPaymentState.SUCCEEDED) {
            LOG.error(
                    "Stripe reports PaymentIntent {} succeeded, but no payment can record it."
                            + " Reconcile the charge manually.",
                    event.paymentIntentId());
        } else {
            LOG.warn(
                    "Ignored {} for PaymentIntent {}: no payment matches it",
                    event.eventType(),
                    event.paymentIntentId());
        }
    }
}
