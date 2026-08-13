package cz.cvut.ear.bus2holiday.payment.core;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class HttpBookingEligibilityClient implements BookingEligibilityClient {

    private final RestClient coreRestClient;

    public HttpBookingEligibilityClient(
            @Qualifier("coreRestClient") RestClient coreRestClient) {
        this.coreRestClient = coreRestClient;
    }

    @Override
    public PaymentEligibility getEligibility(Long reservationId) {
        if (reservationId == null || reservationId <= 0) {
            throw new IllegalArgumentException("Reservation ID must be positive");
        }

        PaymentEligibility response =
                coreRestClient
                        .get()
                        .uri(
                                "/api/booking/internal/reservations/{reservationId}",
                                reservationId)
                        .accept(MediaType.APPLICATION_JSON)
                        .retrieve()
                        .body(PaymentEligibility.class);
        if (response == null) {
            throw new IllegalStateException("Core Backend returned an empty eligibility response");
        }
        return response;
    }
}
