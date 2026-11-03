package cz.cvut.ear.bus2holiday.payment.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import cz.cvut.ear.bus2holiday.payment.application.PaymentSnapshot;
import cz.cvut.ear.bus2holiday.payment.application.PaymentTransactionService;
import cz.cvut.ear.bus2holiday.payment.domain.PaymentStatus;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentState;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

class StripeWebhookServiceTest {

    private static final UUID TOKEN = UUID.randomUUID();
    private static final BigDecimal AMOUNT = new BigDecimal("9.11");

    private ProcessedStripeEventRepository processedEvents;
    private PaymentTransactionService transactions;
    private StripeWebhookService service;

    @BeforeEach
    void setUp() {
        processedEvents = mock(ProcessedStripeEventRepository.class);
        transactions = mock(PaymentTransactionService.class);
        service = new StripeWebhookService(processedEvents, transactions);
    }

    @Test
    void appliesANewEventToItsPayment() {
        when(processedEvents.recordIfAbsent("evt_1", "payment_intent.succeeded", "pi_1"))
                .thenReturn(1);
        when(transactions.applyProviderNotification(
                        "pi_1", TOKEN, AMOUNT, "EUR", GatewayPaymentState.SUCCEEDED))
                .thenReturn(Optional.of(snapshot(PaymentStatus.COMPLETED)));

        assertThat(service.handle(event("evt_1", GatewayPaymentState.SUCCEEDED, TOKEN)))
                .isEqualTo(StripeWebhookOutcome.PROCESSED);
        verify(transactions)
                .applyProviderNotification(
                        "pi_1", TOKEN, AMOUNT, "EUR", GatewayPaymentState.SUCCEEDED);
    }

    @Test
    void aRedeliveredEventChangesNothing() {
        when(processedEvents.recordIfAbsent("evt_1", "payment_intent.succeeded", "pi_1"))
                .thenReturn(0);

        assertThat(service.handle(event("evt_1", GatewayPaymentState.SUCCEEDED, TOKEN)))
                .isEqualTo(StripeWebhookOutcome.DUPLICATE);
        verifyNoInteractions(transactions);
    }

    @Test
    void anIntentNoPaymentMatchesIsAcknowledgedAsUnmatched() {
        when(processedEvents.recordIfAbsent(any(), any(), any())).thenReturn(1);
        when(transactions.applyProviderNotification(any(), any(), any(), any(), any()))
                .thenReturn(Optional.empty());

        assertThat(service.handle(event("evt_2", GatewayPaymentState.CANCELLED, null)))
                .isEqualTo(StripeWebhookOutcome.UNMATCHED);
        assertThat(service.handle(event("evt_3", GatewayPaymentState.SUCCEEDED, TOKEN)))
                .isEqualTo(StripeWebhookOutcome.UNMATCHED);
    }

    @Test
    void aSuccessForAPaymentThatAlreadyEndedIsStillAcknowledged() {
        // Retrying cannot help, so Stripe gets 200 and the mismatch is left to the error log.
        when(processedEvents.recordIfAbsent(any(), any(), any())).thenReturn(1);
        when(transactions.applyProviderNotification(any(), any(), any(), any(), any()))
                .thenReturn(Optional.of(snapshot(PaymentStatus.FAILED)));

        assertThat(service.handle(event("evt_4", GatewayPaymentState.SUCCEEDED, TOKEN)))
                .isEqualTo(StripeWebhookOutcome.PROCESSED);
    }

    private static PaymentIntentEvent event(
            String eventId, GatewayPaymentState state, UUID paymentToken) {
        String type =
                switch (state) {
                    case SUCCEEDED -> "payment_intent.succeeded";
                    case DECLINED -> "payment_intent.payment_failed";
                    case CANCELLED -> "payment_intent.canceled";
                    case REQUIRES_ACTION -> "payment_intent.created";
                };
        return new PaymentIntentEvent(eventId, type, "pi_1", paymentToken, AMOUNT, "EUR", state);
    }

    private static PaymentSnapshot snapshot(PaymentStatus status) {
        return new PaymentSnapshot(
                TOKEN,
                42L,
                7L,
                AMOUNT,
                "EUR",
                status,
                "pm_card_visa",
                "pi_1",
                OffsetDateTime.now(),
                status == PaymentStatus.COMPLETED ? OffsetDateTime.now() : null);
    }
}
