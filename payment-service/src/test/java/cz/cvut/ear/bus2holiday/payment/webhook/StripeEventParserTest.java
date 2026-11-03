package cz.cvut.ear.bus2holiday.payment.webhook;

import static cz.cvut.ear.bus2holiday.payment.webhook.StripeEvents.paymentIntentEvent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;

import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentState;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

class StripeEventParserTest {

    private static final UUID TOKEN = UUID.fromString("7d1f9a52-6f53-4c1b-9b0e-3c2c4d5e6f70");

    private final StripeEventParser parser = new StripeEventParser(new ObjectMapper());

    @Test
    void readsASucceededIntentWithItsTokenAmountAndCurrency() throws IOException {
        PaymentIntentEvent event =
                parse(paymentIntentEvent(
                                "evt_1", "payment_intent.succeeded", "succeeded", 911, TOKEN))
                        .orElseThrow();

        assertThat(event.eventId()).isEqualTo("evt_1");
        assertThat(event.eventType()).isEqualTo("payment_intent.succeeded");
        assertThat(event.paymentIntentId()).isEqualTo("pi_3Q0abc");
        assertThat(event.paymentToken()).isEqualTo(TOKEN);
        assertThat(event.amount()).isEqualByComparingTo(new BigDecimal("9.11"));
        assertThat(event.currency()).isEqualTo("EUR");
        assertThat(event.state()).isEqualTo(GatewayPaymentState.SUCCEEDED);
    }

    @Test
    void mapsEachHandledTypeToTheTransitionConfirmWouldApply() throws IOException {
        assertThat(stateOf("payment_intent.payment_failed", "requires_payment_method"))
                .isEqualTo(GatewayPaymentState.DECLINED);
        assertThat(stateOf("payment_intent.canceled", "canceled"))
                .isEqualTo(GatewayPaymentState.CANCELLED);
        assertThat(stateOf("payment_intent.created", "requires_confirmation"))
                .isEqualTo(GatewayPaymentState.REQUIRES_ACTION);
    }

    @Test
    void anUnhandledTypeIsIgnoredWithoutReadingItsObject() throws IOException {
        String charge =
                """
                {"id": "evt_2", "object": "event", "type": "charge.succeeded",
                 "data": {"object": {"id": "ch_1", "object": "charge"}}}
                """;

        assertThat(parse(charge)).isEmpty();
    }

    @Test
    void anIntentWithoutOurMetadataHasNoToken() throws IOException {
        assertThat(
                        parse(paymentIntentEvent(
                                        "evt_3", "payment_intent.canceled", "canceled", 100, null))
                                .orElseThrow()
                                .paymentToken())
                .isNull();

        String unreadableToken =
                paymentIntentEvent("evt_4", "payment_intent.canceled", "canceled", 100, TOKEN)
                        .replace(TOKEN.toString(), "not-a-token");
        assertThat(parse(unreadableToken).orElseThrow().paymentToken()).isNull();
    }

    @Test
    void aSucceededEventMustCarryASucceededIntent() {
        assertThatThrownBy(
                        () ->
                                parse(paymentIntentEvent(
                                        "evt_5",
                                        "payment_intent.succeeded",
                                        "processing",
                                        911,
                                        TOKEN)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void refusesBodiesThatAreNotAStripeEvent() {
        assertThatThrownBy(() -> parse("not json")).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> parse("{\"id\": \"evt_6\", \"type\": \"x\"}"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> parse("{\"object\": \"event\", \"type\": \"x\"}"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void refusesAHandledEventWithoutAUsablePaymentIntent() {
        String notAnIntent =
                paymentIntentEvent("evt_7", "payment_intent.canceled", "canceled", 100, TOKEN)
                        .replace("\"payment_intent\",", "\"charge\",");
        String badId =
                paymentIntentEvent("evt_8", "payment_intent.canceled", "canceled", 100, TOKEN)
                        .replace("pi_3Q0abc", "ch_3Q0abc");
        String noAmount =
                paymentIntentEvent("evt_9", "payment_intent.canceled", "canceled", 0, TOKEN);

        assertThatThrownBy(() -> parse(notAnIntent)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> parse(badId)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> parse(noAmount)).isInstanceOf(IllegalArgumentException.class);
    }

    private GatewayPaymentState stateOf(String type, String status) throws IOException {
        return parse(paymentIntentEvent("evt_x", type, status, 911, TOKEN)).orElseThrow().state();
    }

    private Optional<PaymentIntentEvent> parse(String json) throws IOException {
        return parser.parse(json.getBytes(StandardCharsets.UTF_8));
    }
}
