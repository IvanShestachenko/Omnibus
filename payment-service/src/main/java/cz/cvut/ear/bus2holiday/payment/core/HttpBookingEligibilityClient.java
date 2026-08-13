package cz.cvut.ear.bus2holiday.payment.core;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;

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

        PaymentEligibility response;
        try {
            response =
                    coreRestClient
                            .get()
                            .uri(
                                    "/api/booking/internal/reservations/{reservationId}",
                                    reservationId)
                            .accept(MediaType.APPLICATION_JSON)
                            .retrieve()
                            .body(PaymentEligibility.class);
        } catch (RestClientResponseException ex) {
            throw mapResponseError(ex);
        } catch (ResourceAccessException ex) {
            CoreClientException.Reason reason =
                    hasTimeoutCause(ex)
                            ? CoreClientException.Reason.TIMEOUT
                            : CoreClientException.Reason.UNAVAILABLE;
            throw new CoreClientException(reason, ex);
        } catch (RestClientException ex) {
            throw new CoreClientException(CoreClientException.Reason.BAD_RESPONSE, ex);
        }
        if (response == null) {
            throw new CoreClientException(CoreClientException.Reason.BAD_RESPONSE);
        }
        return response;
    }

    private CoreClientException mapResponseError(RestClientResponseException exception) {
        CoreClientException.Reason reason =
                switch (exception.getStatusCode().value()) {
                    case 400 -> CoreClientException.Reason.NOT_PAYABLE;
                    case 403 -> CoreClientException.Reason.FORBIDDEN;
                    case 404 -> CoreClientException.Reason.NOT_FOUND;
                    case 410 -> CoreClientException.Reason.EXPIRED;
                    default ->
                            exception.getStatusCode().is5xxServerError()
                                    ? CoreClientException.Reason.UNAVAILABLE
                                    : CoreClientException.Reason.BAD_RESPONSE;
                };
        return new CoreClientException(reason, exception);
    }

    private boolean hasTimeoutCause(Throwable exception) {
        Throwable current = exception;
        while (current != null) {
            if (current instanceof SocketTimeoutException
                    || current instanceof HttpTimeoutException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
