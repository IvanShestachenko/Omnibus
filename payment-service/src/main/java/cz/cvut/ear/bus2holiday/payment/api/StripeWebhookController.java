package cz.cvut.ear.bus2holiday.payment.api;

import cz.cvut.ear.bus2holiday.payment.webhook.PaymentIntentEvent;
import cz.cvut.ear.bus2holiday.payment.webhook.StripeEventParser;
import cz.cvut.ear.bus2holiday.payment.webhook.StripeSignatureException;
import cz.cvut.ear.bus2holiday.payment.webhook.StripeSignatureVerifier;
import cz.cvut.ear.bus2holiday.payment.webhook.StripeWebhookOutcome;
import cz.cvut.ear.bus2holiday.payment.webhook.StripeWebhookService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Optional;

/**
 * Receives Stripe webhook events.
 *
 * <p>There is no JWT here: Stripe cannot present one. The {@code Stripe-Signature} header is the
 * authentication, so it is checked against the raw body before anything is read from it. The body
 * is taken as bytes because the signature covers the exact bytes sent.
 *
 * <p>A request that fails verification gets 400 and changes nothing. Anything Stripe sent and
 * this service handled, or deliberately ignored, gets 200, so Stripe stops retrying it. An
 * unexpected failure gets 500 from {@link PaymentExceptionHandler}, and Stripe delivers the event
 * again later.
 */
@RestController
public class StripeWebhookController {

    public static final String PATH = "/api/payments/webhooks/stripe";

    private static final Logger LOG = LoggerFactory.getLogger(StripeWebhookController.class);

    private final StripeSignatureVerifier verifier;
    private final StripeEventParser parser;
    private final StripeWebhookService webhooks;

    public StripeWebhookController(
            StripeSignatureVerifier verifier,
            StripeEventParser parser,
            StripeWebhookService webhooks) {
        this.verifier = verifier;
        this.parser = parser;
        this.webhooks = webhooks;
    }

    @PostMapping(PATH)
    public ResponseEntity<?> receive(
            @RequestHeader(name = "Stripe-Signature", required = false) String signature,
            @RequestBody(required = false) byte[] payload) {
        if (!verifier.configured()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(
                            new ApiError(
                                    "WEBHOOK_NOT_CONFIGURED",
                                    "Stripe webhooks are not set up for this deployment"));
        }

        try {
            verifier.verify(payload, signature);
        } catch (StripeSignatureException exception) {
            LOG.warn("Rejected a Stripe webhook request: {}", exception.reason());
            return ResponseEntity.badRequest()
                    .body(
                            new ApiError(
                                    "WEBHOOK_SIGNATURE_INVALID",
                                    "Stripe signature is missing, invalid, or too old"));
        }

        Optional<PaymentIntentEvent> event;
        try {
            event = parser.parse(payload);
        } catch (IOException exception) {
            LOG.warn("Rejected a signed Stripe webhook whose body is not JSON");
            return malformed();
        } catch (IllegalArgumentException exception) {
            LOG.warn("Rejected a signed Stripe webhook: {}", exception.getMessage());
            return malformed();
        }

        StripeWebhookOutcome outcome =
                event.map(webhooks::handle).orElse(StripeWebhookOutcome.IGNORED);
        return ResponseEntity.ok(new StripeWebhookResponse(outcome));
    }

    private static ResponseEntity<ApiError> malformed() {
        return ResponseEntity.badRequest()
                .body(new ApiError("MALFORMED_REQUEST", "Request body is malformed"));
    }
}
