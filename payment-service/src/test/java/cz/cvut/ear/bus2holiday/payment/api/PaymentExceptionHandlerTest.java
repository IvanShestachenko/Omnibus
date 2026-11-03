package cz.cvut.ear.bus2holiday.payment.api;

import static org.assertj.core.api.Assertions.assertThat;

import cz.cvut.ear.bus2holiday.payment.application.PaymentOperationException;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class PaymentExceptionHandlerTest {

    @Test
    void anUnconfiguredProviderIsAServiceUnavailableWithItsOwnCode() {
        ResponseEntity<ApiError> response =
                new PaymentExceptionHandler()
                        .handlePaymentFailure(
                                new PaymentOperationException(
                                        PaymentOperationException.Reason.PAYMENT_NOT_CONFIGURED));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody())
                .isEqualTo(
                        new ApiError(
                                "PAYMENT_NOT_CONFIGURED",
                                "Online payment is not set up for this deployment"));
    }
}
