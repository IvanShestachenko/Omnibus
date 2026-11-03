package cz.cvut.ear.bus2holiday.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import cz.cvut.ear.bus2holiday.payment.core.BookingEligibilityClient;
import cz.cvut.ear.bus2holiday.payment.core.PaymentEligibility;
import cz.cvut.ear.bus2holiday.payment.core.ReservationStatus;
import cz.cvut.ear.bus2holiday.payment.core.TripStatus;
import cz.cvut.ear.bus2holiday.payment.domain.PaymentStatus;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentState;
import cz.cvut.ear.bus2holiday.payment.gateway.PaymentGateway;
import cz.cvut.ear.bus2holiday.payment.gateway.UnconfiguredPaymentGateway;
import cz.cvut.ear.bus2holiday.payment.gateway.mock.MockPaymentGateway;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

class PaymentApplicationServiceTest {

    private static final long USER_ID = 7L;
    private static final long RESERVATION_ID = 42L;
    private static final BigDecimal AMOUNT = new BigDecimal("9.11");
    private static final UUID TOKEN = UUID.randomUUID();

    private BookingEligibilityClient eligibility;
    private PaymentTransactionService transactions;

    @BeforeEach
    void setUp() {
        eligibility = mock(BookingEligibilityClient.class);
        transactions = mock(PaymentTransactionService.class);
        when(eligibility.getEligibility(RESERVATION_ID))
                .thenReturn(
                        new PaymentEligibility(
                                RESERVATION_ID,
                                AMOUNT,
                                "EUR",
                                USER_ID,
                                ReservationStatus.PENDING,
                                TripStatus.SCHEDULED));
    }

    @Test
    void withoutAProviderNothingIsPersistedOrCharged() {
        PaymentApplicationService service = service(new UnconfiguredPaymentGateway());

        assertThatThrownBy(() -> service.initiate(USER_ID, RESERVATION_ID, "pm_card_visa"))
                .isInstanceOf(PaymentOperationException.class)
                .extracting("reason")
                .isEqualTo(PaymentOperationException.Reason.PAYMENT_NOT_CONFIGURED);
        assertThat(service.clientConfiguration()).isEmpty();
        verifyNoInteractions(eligibility, transactions);
    }

    @Test
    void confirmingWithoutAProviderReportsNotConfigured() {
        PaymentApplicationService service = service(new UnconfiguredPaymentGateway());
        when(transactions.findOwned(TOKEN, USER_ID))
                .thenReturn(Optional.of(pending("pi_123", "pm_card_visa")));

        assertThatThrownBy(() -> service.confirm(USER_ID, TOKEN))
                .extracting("reason")
                .isEqualTo(PaymentOperationException.Reason.PAYMENT_NOT_CONFIGURED);
    }

    @Test
    void initiateReturnsTheClientSecretOfTheOpenSession() {
        PaymentApplicationService service = service(new MockPaymentGateway());
        String sessionId = "mock_pi_success_" + TOKEN;
        when(transactions.createOrReuse(
                        eq(RESERVATION_ID), eq(USER_ID), any(), eq(MockPaymentGateway.SUCCESS_METHOD)))
                .thenReturn(new InitiatedPayment(pending(null, MockPaymentGateway.SUCCESS_METHOD), true));
        when(transactions.attachGatewaySession(TOKEN, USER_ID, sessionId))
                .thenReturn(pending(sessionId, MockPaymentGateway.SUCCESS_METHOD));

        PaymentInitiation result =
                service.initiate(USER_ID, RESERVATION_ID, MockPaymentGateway.SUCCESS_METHOD);

        assertThat(result.created()).isTrue();
        assertThat(result.payment().externalTransactionId()).isEqualTo(sessionId);
        assertThat(result.clientSecret()).isEqualTo(sessionId + "_secret");
    }

    @Test
    void confirmCompletesOnlyWhenTheProviderReportsSuccess() {
        PaymentApplicationService service = service(new MockPaymentGateway());
        String sessionId = "mock_pi_success_" + TOKEN;
        when(transactions.findOwned(TOKEN, USER_ID))
                .thenReturn(Optional.of(pending(sessionId, MockPaymentGateway.SUCCESS_METHOD)));
        when(transactions.applyGatewayResult(TOKEN, USER_ID, GatewayPaymentState.SUCCEEDED))
                .thenReturn(
                        snapshot(sessionId, MockPaymentGateway.SUCCESS_METHOD, PaymentStatus.COMPLETED));

        assertThat(service.confirm(USER_ID, TOKEN).status()).isEqualTo(PaymentStatus.COMPLETED);
    }

    @Test
    void aDeclineIsReportedAsDeclined() {
        PaymentApplicationService service = service(new MockPaymentGateway());
        String sessionId = "mock_pi_decline_" + TOKEN;
        when(transactions.findOwned(TOKEN, USER_ID))
                .thenReturn(Optional.of(pending(sessionId, MockPaymentGateway.DECLINE_METHOD)));
        when(transactions.applyGatewayResult(TOKEN, USER_ID, GatewayPaymentState.DECLINED))
                .thenReturn(
                        snapshot(sessionId, MockPaymentGateway.DECLINE_METHOD, PaymentStatus.FAILED));

        assertThatThrownBy(() -> service.confirm(USER_ID, TOKEN))
                .extracting("reason")
                .isEqualTo(PaymentOperationException.Reason.PAYMENT_DECLINED);
    }

    @Test
    void anUnknownPaymentMethodFailsThePendingPayment() {
        PaymentGateway gateway = new MockPaymentGateway();
        PaymentApplicationService service = service(gateway);
        when(transactions.createOrReuse(anyLong(), anyLong(), any(), anyString()))
                .thenReturn(new InitiatedPayment(pending(null, "pm_unknown"), true));

        assertThatThrownBy(() -> service.initiate(USER_ID, RESERVATION_ID, "pm_unknown"))
                .extracting("reason")
                .isEqualTo(PaymentOperationException.Reason.INVALID_PAYMENT_METHOD);
        verify(transactions)
                .failPending(TOKEN, USER_ID, "Unsupported payment method");
    }

    private PaymentApplicationService service(PaymentGateway gateway) {
        return new PaymentApplicationService(eligibility, transactions, gateway);
    }

    private static PaymentSnapshot pending(String externalTransactionId, String paymentMethodId) {
        return snapshot(externalTransactionId, paymentMethodId, PaymentStatus.PENDING);
    }

    private static PaymentSnapshot snapshot(
            String externalTransactionId, String paymentMethodId, PaymentStatus status) {
        return new PaymentSnapshot(
                TOKEN,
                RESERVATION_ID,
                USER_ID,
                AMOUNT,
                "EUR",
                status,
                paymentMethodId,
                externalTransactionId,
                OffsetDateTime.now(),
                status == PaymentStatus.COMPLETED ? OffsetDateTime.now() : null);
    }
}
