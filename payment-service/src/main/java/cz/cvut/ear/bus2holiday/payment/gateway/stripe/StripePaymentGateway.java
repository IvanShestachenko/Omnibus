package cz.cvut.ear.bus2holiday.payment.gateway.stripe;

import cz.cvut.ear.bus2holiday.payment.gateway.GatewayClientConfiguration;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentResult;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentSession;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayPaymentState;
import cz.cvut.ear.bus2holiday.payment.gateway.GatewayRefundResult;
import cz.cvut.ear.bus2holiday.payment.gateway.PaymentGateway;
import cz.cvut.ear.bus2holiday.payment.gateway.PaymentGatewayException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Stripe adapter over the PaymentIntents API.
 *
 * <p>The browser collects card details with Stripe.js and sends only the resulting PaymentMethod
 * ID, so card data never reaches this service. {@link #openSession} creates an unconfirmed
 * PaymentIntent for that method. The browser confirms it with {@link #clientSecret}, which is
 * where Strong Customer Authentication (3-D Secure) happens, and {@link #retrieve} reads the
 * outcome that Stripe recorded.
 *
 * <p>Every write carries an idempotency key derived from the payment token, so a retried request
 * returns Stripe's original response instead of creating a second intent, cancellation, or refund.
 */
public class StripePaymentGateway implements PaymentGateway {

    public static final String PROVIDER = "stripe";

    private static final Logger LOG = LoggerFactory.getLogger(StripePaymentGateway.class);
    private static final String SUPPORTED_CURRENCY = "EUR";
    private static final Pattern PAYMENT_INTENT_ID = Pattern.compile("pi_[A-Za-z0-9]{1,96}");

    private final RestClient stripe;
    private final String publishableKey;

    public StripePaymentGateway(RestClient stripe, String publishableKey) {
        this.stripe = stripe;
        this.publishableKey = publishableKey;
    }

    /** Applies the base URL, credentials, and pinned API version every Stripe call needs. */
    public static RestClient client(RestClient.Builder builder, StripeSettings settings) {
        return builder.baseUrl(settings.apiBase().toString())
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + settings.secretKey())
                .defaultHeader("Stripe-Version", settings.apiVersion())
                .build();
    }

    @Override
    public Optional<GatewayClientConfiguration> clientConfiguration() {
        return Optional.of(new GatewayClientConfiguration(PROVIDER, publishableKey));
    }

    @Override
    public GatewayPaymentSession openSession(
            UUID idempotencyKey,
            BigDecimal amount,
            String currency,
            String paymentMethodReference) {
        requireSupportedCurrency(currency);
        long minorAmount = minorUnits(amount);

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("amount", Long.toString(minorAmount));
        form.add("currency", currency.toLowerCase(Locale.ROOT));
        form.add("payment_method", paymentMethodReference);
        form.add("payment_method_types[]", "card");
        form.add("metadata[payment_token]", idempotencyKey.toString());

        StripePaymentIntent intent =
                post(
                        "/v1/payment_intents",
                        "omnibus-payment-intent-" + idempotencyKey,
                        form,
                        StripePaymentIntent.class,
                        Operation.OPEN_SESSION);
        if (intent == null
                || intent.id() == null
                || !PAYMENT_INTENT_ID.matcher(intent.id()).matches()
                || intent.amount() == null
                || intent.amount() != minorAmount
                || !currency.equalsIgnoreCase(intent.currency())) {
            throw invalidSession();
        }
        return new GatewayPaymentSession(intent.id(), stateOf(intent));
    }

    @Override
    public GatewayPaymentResult retrieve(String externalTransactionId) {
        return new GatewayPaymentResult(stateOf(fetch(externalTransactionId)));
    }

    @Override
    public Optional<String> clientSecret(String externalTransactionId) {
        return Optional.ofNullable(fetch(externalTransactionId).clientSecret());
    }

    @Override
    public void cancel(UUID idempotencyKey, String externalTransactionId) {
        requirePaymentIntentId(externalTransactionId);
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("cancellation_reason", "abandoned");
        try {
            post(
                    "/v1/payment_intents/" + externalTransactionId + "/cancel",
                    "omnibus-payment-cancel-" + idempotencyKey,
                    form,
                    StripePaymentIntent.class,
                    Operation.CANCEL);
        } catch (PaymentGatewayException exception) {
            // Stripe refuses to cancel an intent that is already cancelled. That is the outcome
            // the caller asked for; any other refusal (for example a succeeded charge) is not.
            if (exception.reason() == PaymentGatewayException.Reason.INVALID_SESSION
                    && stateOf(fetch(externalTransactionId)) == GatewayPaymentState.CANCELLED) {
                return;
            }
            throw exception;
        }
    }

    @Override
    public GatewayRefundResult refund(
            UUID idempotencyKey,
            String externalTransactionId,
            BigDecimal amount,
            String currency) {
        requirePaymentIntentId(externalTransactionId);
        requireSupportedCurrency(currency);

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("payment_intent", externalTransactionId);
        form.add("amount", Long.toString(minorUnits(amount)));
        form.add("metadata[payment_token]", idempotencyKey.toString());

        StripeRefund refund =
                post(
                        "/v1/refunds",
                        "omnibus-payment-refund-" + idempotencyKey,
                        form,
                        StripeRefund.class,
                        Operation.REFUND);
        if (refund == null || refund.id() == null || refund.id().isBlank()) {
            throw invalidSession();
        }
        return new GatewayRefundResult(refund.id());
    }

    private StripePaymentIntent fetch(String externalTransactionId) {
        requirePaymentIntentId(externalTransactionId);
        StripePaymentIntent intent;
        try {
            intent =
                    stripe.get()
                            .uri("/v1/payment_intents/{id}", externalTransactionId)
                            .accept(MediaType.APPLICATION_JSON)
                            .retrieve()
                            .body(StripePaymentIntent.class);
        } catch (RestClientResponseException exception) {
            throw translate(exception, Operation.RETRIEVE);
        } catch (ResourceAccessException exception) {
            throw unavailable();
        } catch (RestClientException exception) {
            throw invalidSession();
        }
        if (intent == null || !externalTransactionId.equals(intent.id())) {
            throw invalidSession();
        }
        return intent;
    }

    private <T> T post(
            String path,
            String idempotencyKey,
            MultiValueMap<String, String> form,
            Class<T> responseType,
            Operation operation) {
        try {
            return stripe.post()
                    .uri(path)
                    .header("Idempotency-Key", idempotencyKey)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(form)
                    .retrieve()
                    .body(responseType);
        } catch (RestClientResponseException exception) {
            throw translate(exception, operation);
        } catch (ResourceAccessException exception) {
            throw unavailable();
        } catch (RestClientException exception) {
            throw invalidSession();
        }
    }

    /**
     * Maps a PaymentIntent status onto the provider-neutral states the application understands.
     * Anything that can still move forward stays {@code REQUIRES_ACTION}, so a payment is only
     * ever completed on Stripe's {@code succeeded}.
     */
    static GatewayPaymentState stateOf(StripePaymentIntent intent) {
        String status = intent.status() == null ? "" : intent.status();
        return switch (status) {
            case "succeeded" -> GatewayPaymentState.SUCCEEDED;
            case "canceled" -> GatewayPaymentState.CANCELLED;
            case "requires_payment_method" ->
                    // An intent falls back to this status after a failed attempt, and the error
                    // of that attempt stays on it. Without an error it was simply never tried.
                    intent.lastPaymentError() != null
                            ? GatewayPaymentState.DECLINED
                            : GatewayPaymentState.REQUIRES_ACTION;
            case "requires_confirmation", "requires_action", "processing", "requires_capture" ->
                    GatewayPaymentState.REQUIRES_ACTION;
            default -> throw invalidSession();
        };
    }

    private PaymentGatewayException translate(
            RestClientResponseException exception, Operation operation) {
        int status = exception.getStatusCode().value();
        StripeError error = errorOf(exception);

        if (status == 401 || status == 403) {
            // The key is wrong or lacks a permission. Retrying will not help, but this is an
            // operator problem, not the customer's, so it surfaces as the provider being down.
            LOG.error("Stripe rejected the configured API key ({} on {})", status, operation);
            return unavailable();
        }
        if (status == 409 || status == 429 || exception.getStatusCode().is5xxServerError()) {
            return unavailable();
        }
        if (operation == Operation.OPEN_SESSION
                && error != null
                && "payment_method".equals(error.param())) {
            return new PaymentGatewayException(
                    PaymentGatewayException.Reason.INVALID_PAYMENT_METHOD);
        }
        LOG.warn(
                "Stripe refused {} with HTTP {} ({})",
                operation,
                status,
                error == null ? "no error body" : error.type() + "/" + error.code());
        return invalidSession();
    }

    private static StripeError errorOf(RestClientResponseException exception) {
        try {
            StripeErrorResponse body = exception.getResponseBodyAs(StripeErrorResponse.class);
            return body == null ? null : body.error();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static long minorUnits(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            throw invalidSession();
        }
        try {
            return amount.setScale(2, RoundingMode.UNNECESSARY).movePointRight(2).longValueExact();
        } catch (ArithmeticException exception) {
            throw invalidSession();
        }
    }

    private static void requireSupportedCurrency(String currency) {
        if (!SUPPORTED_CURRENCY.equals(currency)) {
            throw invalidSession();
        }
    }

    private static void requirePaymentIntentId(String externalTransactionId) {
        // Also keeps IDs recorded by a previous provider from being sent to Stripe at all.
        if (externalTransactionId == null
                || !PAYMENT_INTENT_ID.matcher(externalTransactionId).matches()) {
            throw invalidSession();
        }
    }

    private static PaymentGatewayException invalidSession() {
        return new PaymentGatewayException(PaymentGatewayException.Reason.INVALID_SESSION);
    }

    private static PaymentGatewayException unavailable() {
        return new PaymentGatewayException(PaymentGatewayException.Reason.UNAVAILABLE);
    }

    private enum Operation {
        OPEN_SESSION,
        RETRIEVE,
        CANCEL,
        REFUND
    }
}
