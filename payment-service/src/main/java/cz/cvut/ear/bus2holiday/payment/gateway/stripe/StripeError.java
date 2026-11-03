package cz.cvut.ear.bus2holiday.payment.gateway.stripe;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonIgnoreProperties(ignoreUnknown = true)
record StripeError(
        String type,
        String code,
        @JsonProperty("decline_code") String declineCode,
        String param) {}
