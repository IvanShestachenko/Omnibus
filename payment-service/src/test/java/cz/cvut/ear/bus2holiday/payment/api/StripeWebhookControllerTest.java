package cz.cvut.ear.bus2holiday.payment.api;

import static cz.cvut.ear.bus2holiday.payment.webhook.StripeEvents.paymentIntentEvent;
import static cz.cvut.ear.bus2holiday.payment.webhook.StripeEvents.signatureHeader;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;

import cz.cvut.ear.bus2holiday.payment.config.SecurityConfig;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentState;
import cz.cvut.ear.bus2holiday.payment.webhook.PaymentIntentEvent;
import cz.cvut.ear.bus2holiday.payment.webhook.StripeEventParser;
import cz.cvut.ear.bus2holiday.payment.webhook.StripeSignatureVerifier;
import cz.cvut.ear.bus2holiday.payment.webhook.StripeWebhookOutcome;
import cz.cvut.ear.bus2holiday.payment.webhook.StripeWebhookService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.UUID;

/** Runs the webhook through the real security chain, which is where a JWT would be demanded. */
@WebMvcTest(
        controllers = StripeWebhookController.class,
        properties = "payment.core.system-token=test-internal-token-at-least-32-characters")
@Import({SecurityConfig.class, StripeWebhookControllerTest.WebhookBeans.class})
class StripeWebhookControllerTest {

    private static final String SECRET = "whsec_controller_test";
    private static final long NOW = 1_700_000_000L;
    private static final UUID TOKEN = UUID.fromString("7d1f9a52-6f53-4c1b-9b0e-3c2c4d5e6f70");

    @TempDir static Path keys;

    @Autowired private MockMvc mvc;

    @MockitoBean private StripeWebhookService webhooks;

    @DynamicPropertySource
    static void jwtPublicKey(DynamicPropertyRegistry registry) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        byte[] encoded = generator.generateKeyPair().getPublic().getEncoded();
        String pem =
                "-----BEGIN PUBLIC KEY-----\n"
                        + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                                .encodeToString(encoded)
                        + "\n-----END PUBLIC KEY-----\n";
        Path publicKey = Files.writeString(keys.resolve("jwt-public.pem"), pem);
        registry.add(
                "spring.security.oauth2.resourceserver.jwt.public-key-location",
                () -> "file:" + publicKey);
    }

    @Test
    void aSignedEventIsHandledWithoutAJwt() throws Exception {
        byte[] body = succeeded("evt_1");
        when(webhooks.handle(any())).thenReturn(StripeWebhookOutcome.PROCESSED);

        mvc.perform(
                        post(StripeWebhookController.PATH)
                                .contentType(MediaType.APPLICATION_JSON)
                                .header("Stripe-Signature", signatureHeader(SECRET, NOW, body))
                                .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("PROCESSED"));

        verify(webhooks)
                .handle(
                        new PaymentIntentEvent(
                                "evt_1",
                                "payment_intent.succeeded",
                                "pi_3Q0abc",
                                TOKEN,
                                new BigDecimal("9.11"),
                                "EUR",
                                GatewayPaymentState.SUCCEEDED));
    }

    @Test
    void aStrayAuthorizationHeaderDoesNotFailAWebhook() throws Exception {
        byte[] body = succeeded("evt_2");
        when(webhooks.handle(any())).thenReturn(StripeWebhookOutcome.DUPLICATE);

        mvc.perform(
                        post(StripeWebhookController.PATH)
                                .header("Authorization", "Bearer not-a-jwt")
                                .header("Stripe-Signature", signatureHeader(SECRET, NOW, body))
                                .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("DUPLICATE"));
    }

    @Test
    void anUnsignedRequestIsRefusedAndChangesNothing() throws Exception {
        mvc.perform(post(StripeWebhookController.PATH).content(succeeded("evt_3")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("WEBHOOK_SIGNATURE_INVALID"));

        verifyNoInteractions(webhooks);
    }

    @Test
    void aStaleOrForgedSignatureIsRefused() throws Exception {
        byte[] body = succeeded("evt_4");

        mvc.perform(
                        post(StripeWebhookController.PATH)
                                .header(
                                        "Stripe-Signature",
                                        signatureHeader(SECRET, NOW - 301, body))
                                .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("WEBHOOK_SIGNATURE_INVALID"));
        mvc.perform(
                        post(StripeWebhookController.PATH)
                                .header(
                                        "Stripe-Signature",
                                        signatureHeader("whsec_attacker", NOW, body))
                                .content(body))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(webhooks);
    }

    @Test
    void anUnhandledEventTypeIsAcknowledgedAndIgnored() throws Exception {
        byte[] body =
                """
                {"id": "evt_5", "object": "event", "type": "charge.refunded",
                 "data": {"object": {"id": "ch_1", "object": "charge"}}}
                """
                        .getBytes(StandardCharsets.UTF_8);

        mvc.perform(
                        post(StripeWebhookController.PATH)
                                .header("Stripe-Signature", signatureHeader(SECRET, NOW, body))
                                .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("IGNORED"));

        verifyNoInteractions(webhooks);
    }

    @Test
    void aSignedBodyThatIsNotAnEventIsRefused() throws Exception {
        byte[] body = "{\"hello\": \"world\"}".getBytes(StandardCharsets.UTF_8);

        mvc.perform(
                        post(StripeWebhookController.PATH)
                                .header("Stripe-Signature", signatureHeader(SECRET, NOW, body))
                                .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test
    void theRestOfThePaymentApiStillNeedsAJwt() throws Exception {
        mvc.perform(get("/api/payments/config")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/payments/webhooks/other").content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(StripeWebhookController.PATH)).andExpect(status().isUnauthorized());
    }

    private static byte[] succeeded(String eventId) {
        return paymentIntentEvent(eventId, "payment_intent.succeeded", "succeeded", 911, TOKEN)
                .getBytes(StandardCharsets.UTF_8);
    }

    @TestConfiguration
    static class WebhookBeans {

        @Bean
        StripeSignatureVerifier stripeSignatureVerifier() {
            return StripeSignatureVerifier.of(
                    SECRET,
                    Duration.ofMinutes(5),
                    Clock.fixed(Instant.ofEpochSecond(NOW), ZoneOffset.UTC));
        }

        @Bean
        StripeEventParser stripeEventParser(ObjectMapper objectMapper) {
            return new StripeEventParser(objectMapper);
        }
    }
}
