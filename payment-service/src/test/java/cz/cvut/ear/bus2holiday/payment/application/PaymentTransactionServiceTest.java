package cz.cvut.ear.bus2holiday.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cz.cvut.ear.bus2holiday.payment.domain.Payment;
import cz.cvut.ear.bus2holiday.payment.domain.PaymentStatus;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentState;
import cz.cvut.ear.bus2holiday.payment.persistence.PaymentRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

class PaymentTransactionServiceTest {

    private static final long USER_ID = 7L;
    private static final BigDecimal AMOUNT = new BigDecimal("9.11");

    private PaymentRepository repository;
    private PaymentTransactionService transactions;

    @BeforeEach
    void setUp() {
        repository = mock(PaymentRepository.class);
        transactions = new PaymentTransactionService(repository);
        when(repository.findByExternalTransactionIdForUpdate(any())).thenReturn(Optional.empty());
        when(repository.findByPaymentTokenForUpdate(any())).thenReturn(Optional.empty());
    }

    @Test
    void aNotificationMovesAPendingPaymentLikeConfirmDoes() {
        assertThat(notifiedStatus(GatewayPaymentState.SUCCEEDED))
                .isEqualTo(PaymentStatus.COMPLETED);
        assertThat(notifiedStatus(GatewayPaymentState.DECLINED)).isEqualTo(PaymentStatus.FAILED);
        assertThat(notifiedStatus(GatewayPaymentState.CANCELLED))
                .isEqualTo(PaymentStatus.CANCELLED);
        assertThat(notifiedStatus(GatewayPaymentState.REQUIRES_ACTION))
                .isEqualTo(PaymentStatus.PENDING);
    }

    @Test
    void aNotificationLeavesATerminalPaymentAsItIs() {
        Payment payment = attached("pi_1");
        payment.complete();
        when(repository.findByExternalTransactionIdForUpdate("pi_1"))
                .thenReturn(Optional.of(payment));

        Optional<PaymentSnapshot> result =
                transactions.applyProviderNotification(
                        "pi_1", payment.getPaymentToken(), AMOUNT, "EUR",
                        GatewayPaymentState.CANCELLED);

        assertThat(result).map(PaymentSnapshot::status).contains(PaymentStatus.COMPLETED);
    }

    @Test
    void aPaymentWhoseSessionIdWasLostAdoptsItFromTheEchoedToken() {
        Payment payment = Payment.pending(42L, USER_ID, AMOUNT, "pm_card_visa");
        when(repository.findByPaymentTokenForUpdate(payment.getPaymentToken()))
                .thenReturn(Optional.of(payment));

        Optional<PaymentSnapshot> result =
                transactions.applyProviderNotification(
                        "pi_lost", payment.getPaymentToken(), AMOUNT, "EUR",
                        GatewayPaymentState.SUCCEEDED);

        assertThat(result).isPresent();
        assertThat(result.get().externalTransactionId()).isEqualTo("pi_lost");
        assertThat(result.get().status()).isEqualTo(PaymentStatus.COMPLETED);
    }

    @Test
    void creationAloneAttachesTheLostIdWithoutChangingTheStatus() {
        Payment payment = Payment.pending(42L, USER_ID, AMOUNT, "pm_card_visa");
        when(repository.findByPaymentTokenForUpdate(payment.getPaymentToken()))
                .thenReturn(Optional.of(payment));

        transactions.applyProviderNotification(
                "pi_lost", payment.getPaymentToken(), AMOUNT, "EUR",
                GatewayPaymentState.REQUIRES_ACTION);

        assertThat(payment.getExternalTransactionId()).isEqualTo("pi_lost");
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
    }

    @Test
    void anEchoedTokenDoesNotOverrideAnotherSessionOrADifferentAmount() {
        Payment otherSession = attached("pi_current");
        Payment otherAmount = Payment.pending(43L, USER_ID, new BigDecimal("5.00"), "pm_card_visa");
        when(repository.findByPaymentTokenForUpdate(otherSession.getPaymentToken()))
                .thenReturn(Optional.of(otherSession));
        when(repository.findByPaymentTokenForUpdate(otherAmount.getPaymentToken()))
                .thenReturn(Optional.of(otherAmount));

        assertThat(
                        transactions.applyProviderNotification(
                                "pi_stale", otherSession.getPaymentToken(), AMOUNT, "EUR",
                                GatewayPaymentState.SUCCEEDED))
                .isEmpty();
        assertThat(
                        transactions.applyProviderNotification(
                                "pi_other", otherAmount.getPaymentToken(), AMOUNT, "EUR",
                                GatewayPaymentState.SUCCEEDED))
                .isEmpty();
        assertThat(otherSession.getExternalTransactionId()).isEqualTo("pi_current");
        assertThat(otherSession.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(otherAmount.getExternalTransactionId()).isNull();
        assertThat(otherAmount.getStatus()).isEqualTo(PaymentStatus.PENDING);
    }

    @Test
    void withoutATokenOnlyTheSessionIdCanMatch() {
        assertThat(
                        transactions.applyProviderNotification(
                                "pi_foreign", null, AMOUNT, "EUR",
                                GatewayPaymentState.SUCCEEDED))
                .isEmpty();
        verify(repository, never()).findByPaymentTokenForUpdate(any());
    }

    @Test
    void confirmStillAppliesTheSameTransition() {
        Payment payment = attached("pi_1");
        when(repository.findOwnedForUpdate(payment.getPaymentToken(), USER_ID))
                .thenReturn(Optional.of(payment));

        assertThat(
                        transactions
                                .applyGatewayResult(
                                        payment.getPaymentToken(),
                                        USER_ID,
                                        GatewayPaymentState.DECLINED)
                                .status())
                .isEqualTo(PaymentStatus.FAILED);
        assertThat(
                        transactions
                                .applyGatewayResult(
                                        payment.getPaymentToken(),
                                        USER_ID,
                                        GatewayPaymentState.SUCCEEDED)
                                .status())
                .isEqualTo(PaymentStatus.FAILED);
    }

    private PaymentStatus notifiedStatus(GatewayPaymentState state) {
        Payment payment = attached("pi_" + state.name().toLowerCase().replace("_", ""));
        when(repository.findByExternalTransactionIdForUpdate(payment.getExternalTransactionId()))
                .thenReturn(Optional.of(payment));
        return transactions
                .applyProviderNotification(
                        payment.getExternalTransactionId(),
                        payment.getPaymentToken(),
                        AMOUNT,
                        "EUR",
                        state)
                .orElseThrow()
                .status();
    }

    private static Payment attached(String externalTransactionId) {
        Payment payment = Payment.pending(42L, USER_ID, AMOUNT, "pm_card_visa");
        payment.recordGatewaySession(externalTransactionId);
        return payment;
    }
}
