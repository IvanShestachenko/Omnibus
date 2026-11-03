package cz.cvut.ear.bus2holiday.payment.gateway.stripe;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/** The PaymentIntent fields this service reads. Stripe returns many more; they are ignored. */
@JsonIgnoreProperties(ignoreUnknown = true)
record StripePaymentIntent(
        String id,
        String status,
        Long amount,
        String currency,
        @JsonProperty("client_secret") String clientSecret,
        @JsonProperty("last_payment_error") StripeError lastPaymentError) {}
