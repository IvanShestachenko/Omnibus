package cz.cvut.ear.bus2holiday.payment.gateway.stripe;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentSession;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentState;
import cz.cvut.ear.bus2holiday.payment.gateway.PaymentGatewayException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

class StripePaymentGatewayTest {

    private static final String API = "https://api.stripe.test";
    private static final UUID TOKEN = UUID.fromString("7d1f9a52-6f53-4c1b-9b0e-3c2c4d5e6f70");
    private static final StripeSettings SETTINGS =
            StripeSettings.validated(
                    "sk_test_unit",
                    "pk_test_unit",
                    URI.create(API),
                    "2025-03-31.basil",
                    Duration.ofSeconds(1),
                    Duration.ofSeconds(1));

    private MockRestServiceServer server;
    private StripePaymentGateway gateway;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        gateway =
                new StripePaymentGateway(
                        StripePaymentGateway.client(builder, SETTINGS), SETTINGS.publishableKey());
    }

    @Test
    void openSessionCreatesAnUnconfirmedCardIntentWithAnIdempotencyKey() {
        server.expect(requestTo(API + "/v1/payment_intents"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer sk_test_unit"))
                .andExpect(header("Stripe-Version", "2025-03-31.basil"))
                .andExpect(header("Idempotency-Key", "omnibus-payment-intent-" + TOKEN))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(content().formDataContains(Map.of(
                        "amount", "911",
                        "currency", "eur",
                        "payment_method", "pm_card_visa",
                        "payment_method_types[]", "card",
                        "metadata[payment_token]", TOKEN.toString())))
                .andRespond(json(intent("pi_123", "requires_confirmation", 911, null)));

        GatewayPaymentSession session =
                gateway.openSession(TOKEN, new BigDecimal("9.11"), "EUR", "pm_card_visa");

        assertThat(session.externalTransactionId()).isEqualTo("pi_123");
        assertThat(session.state()).isEqualTo(GatewayPaymentState.REQUIRES_ACTION);
        server.verify();
    }

    @Test
    void openSessionRejectsAnIntentForADifferentAmount() {
        server.expect(requestTo(API + "/v1/payment_intents"))
                .andRespond(json(intent("pi_123", "requires_confirmation", 100, null)));

        assertThatThrownBy(
                        () -> gateway.openSession(TOKEN, new BigDecimal("9.11"), "EUR", "pm_x"))
                .isInstanceOf(PaymentGatewayException.class)
                .extracting("reason")
                .isEqualTo(PaymentGatewayException.Reason.INVALID_SESSION);
    }

    @Test
    void openSessionReportsAnUnusablePaymentMethod() {
        server.expect(requestTo(API + "/v1/payment_intents"))
                .andRespond(
                        withStatus(HttpStatus.BAD_REQUEST)
                                .contentType(MediaType.APPLICATION_JSON)
                                .body(
                                        """
                                        {"error": {"type": "invalid_request_error",
                                         "code": "resource_missing", "param": "payment_method"}}
                                        """));

        assertThatThrownBy(
                        () -> gateway.openSession(TOKEN, new BigDecimal("9.11"), "EUR", "pm_gone"))
                .extracting("reason")
                .isEqualTo(PaymentGatewayException.Reason.INVALID_PAYMENT_METHOD);
    }

    @Test
    void retrieveMapsStripeStatusesConservatively() {
        expectIntent("pi_ok", "succeeded", null);
        expectIntent("pi_wait", "requires_action", null);
        expectIntent("pi_declined", "requires_payment_method", "{\"code\": \"card_declined\"}");
        expectIntent("pi_cancelled", "canceled", null);

        assertThat(gateway.retrieve("pi_ok").state()).isEqualTo(GatewayPaymentState.SUCCEEDED);
        assertThat(gateway.retrieve("pi_wait").state())
                .isEqualTo(GatewayPaymentState.REQUIRES_ACTION);
        assertThat(gateway.retrieve("pi_declined").state())
                .isEqualTo(GatewayPaymentState.DECLINED);
        assertThat(gateway.retrieve("pi_cancelled").state())
                .isEqualTo(GatewayPaymentState.CANCELLED);
        server.verify();
    }

    @Test
    void retrieveTreatsAMissingIntentAsAnInvalidSession() {
        server.expect(requestTo(API + "/v1/payment_intents/pi_missing"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> gateway.retrieve("pi_missing"))
                .extracting("reason")
                .isEqualTo(PaymentGatewayException.Reason.INVALID_SESSION);
    }

    @Test
    void retrieveTreatsAStripeOutageAsUnavailable() {
        server.expect(requestTo(API + "/v1/payment_intents/pi_123"))
                .andRespond(withServerError());

        assertThatThrownBy(() -> gateway.retrieve("pi_123"))
                .extracting("reason")
                .isEqualTo(PaymentGatewayException.Reason.UNAVAILABLE);
    }

    @Test
    void idsFromAnotherProviderNeverReachStripe() {
        assertThatThrownBy(() -> gateway.retrieve("mock_pi_success_" + TOKEN))
                .extracting("reason")
                .isEqualTo(PaymentGatewayException.Reason.INVALID_SESSION);
        server.verify();
    }

    @Test
    void clientSecretComesFromTheIntent() {
        server.expect(requestTo(API + "/v1/payment_intents/pi_123"))
                .andRespond(
                        json(
                                """
                                {"id": "pi_123", "status": "requires_confirmation",
                                 "amount": 911, "currency": "eur",
                                 "client_secret": "pi_123_secret_abc"}
                                """));

        assertThat(gateway.clientSecret("pi_123")).contains("pi_123_secret_abc");
    }

    @Test
    void cancellingAnAlreadyCancelledIntentSucceeds() {
        server.expect(requestTo(API + "/v1/payment_intents/pi_123/cancel"))
                .andExpect(header("Idempotency-Key", "omnibus-payment-cancel-" + TOKEN))
                .andRespond(
                        withStatus(HttpStatus.BAD_REQUEST)
                                .contentType(MediaType.APPLICATION_JSON)
                                .body(
                                        "{\"error\": {\"type\": \"invalid_request_error\","
                                                + " \"code\": \"payment_intent_unexpected_state\"}}"));
        expectIntent("pi_123", "canceled", null);

        gateway.cancel(TOKEN, "pi_123");

        server.verify();
    }

    @Test
    void cancellingASucceededIntentFails() {
        server.expect(requestTo(API + "/v1/payment_intents/pi_123/cancel"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST));
        expectIntent("pi_123", "succeeded", null);

        assertThatThrownBy(() -> gateway.cancel(TOKEN, "pi_123"))
                .extracting("reason")
                .isEqualTo(PaymentGatewayException.Reason.INVALID_SESSION);
    }

    @Test
    void refundSendsTheAmountInMinorUnits() {
        server.expect(requestTo(API + "/v1/refunds"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Idempotency-Key", "omnibus-payment-refund-" + TOKEN))
                .andExpect(content().formDataContains(Map.of(
                        "payment_intent", "pi_123",
                        "amount", "1250")))
                .andRespond(json("{\"id\": \"re_456\", \"status\": \"succeeded\"}"));

        assertThat(gateway.refund(TOKEN, "pi_123", new BigDecimal("12.5"), "EUR").externalRefundId())
                .isEqualTo("re_456");
    }

    @Test
    void clientConfigurationExposesOnlyThePublishableKey() {
        assertThat(gateway.clientConfiguration())
                .hasValueSatisfying(
                        configuration -> {
                            assertThat(configuration.provider()).isEqualTo("stripe");
                            assertThat(configuration.publishableKey()).isEqualTo("pk_test_unit");
                        });
    }

    private void expectIntent(String id, String status, String lastPaymentError) {
        server.expect(requestTo(API + "/v1/payment_intents/" + id))
                .andExpect(method(HttpMethod.GET))
                .andRespond(json(intent(id, status, 911, lastPaymentError)));
    }

    private static String intent(String id, String status, long amount, String lastPaymentError) {
        return """
                {"id": "%s", "object": "payment_intent", "status": "%s", "amount": %d,
                 "currency": "eur", "last_payment_error": %s}
                """
                .formatted(id, status, amount, lastPaymentError == null ? "null" : lastPaymentError);
    }

    private static ResponseCreator json(String body) {
        return withSuccess(body, MediaType.APPLICATION_JSON);
    }
}
