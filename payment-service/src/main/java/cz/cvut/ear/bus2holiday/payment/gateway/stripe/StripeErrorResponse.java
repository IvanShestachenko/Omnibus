package cz.cvut.ear.bus2holiday.payment.gateway.stripe;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
record StripeErrorResponse(StripeError error) {}
