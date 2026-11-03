package cz.cvut.ear.bus2holiday.payment.api;

import cz.cvut.ear.bus2holiday.payment.application.PaymentOperationException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class PaymentExceptionHandler {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentExceptionHandler.class);

    @ExceptionHandler(PaymentOperationException.class)
    public ResponseEntity<ApiError> handlePaymentFailure(PaymentOperationException exception) {
        ErrorDescriptor descriptor = describe(exception.reason());
        return ResponseEntity.status(descriptor.status())
                .body(new ApiError(exception.reason().name(), descriptor.message()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleValidation(MethodArgumentNotValidException exception) {
        return ResponseEntity.badRequest()
                .body(new ApiError("VALIDATION_ERROR", "Payment request is invalid"));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> handleMalformedBody(HttpMessageNotReadableException exception) {
        return ResponseEntity.badRequest()
                .body(new ApiError("MALFORMED_REQUEST", "Request body is malformed"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleUnexpected(Exception exception) {
        LOG.error("Unhandled Payment Service error", exception);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new ApiError("INTERNAL_ERROR", "An unexpected error occurred"));
    }

    private ErrorDescriptor describe(PaymentOperationException.Reason reason) {
        return switch (reason) {
            case PAYMENT_NOT_FOUND, CORE_NOT_FOUND ->
                    new ErrorDescriptor(HttpStatus.NOT_FOUND, "Payment resource was not found");
            case OWNERSHIP_MISMATCH, CORE_FORBIDDEN ->
                    new ErrorDescriptor(HttpStatus.FORBIDDEN, "Payment is not allowed");
            case PAYMENT_ALREADY_IN_PROGRESS ->
                    new ErrorDescriptor(
                            HttpStatus.CONFLICT,
                            "A payment is already active for this reservation");
            case PAYMENT_STATE_CONFLICT ->
                    new ErrorDescriptor(
                            HttpStatus.CONFLICT,
                            "Payment state does not allow this operation");
            case PAYMENT_DECLINED ->
                    new ErrorDescriptor(HttpStatus.PAYMENT_REQUIRED, "Payment was declined");
            case INVALID_PAYMENT_METHOD ->
                    new ErrorDescriptor(HttpStatus.BAD_REQUEST, "Payment method is not supported");
            case CORE_EXPIRED ->
                    new ErrorDescriptor(HttpStatus.GONE, "Reservation payment window has expired");
            case CORE_NOT_PAYABLE ->
                    new ErrorDescriptor(HttpStatus.BAD_REQUEST, "Reservation is not payable");
            case CORE_BAD_RESPONSE, GATEWAY_BAD_RESPONSE ->
                    new ErrorDescriptor(
                            HttpStatus.BAD_GATEWAY,
                            "A required service returned an invalid response");
            case CORE_UNAVAILABLE, GATEWAY_UNAVAILABLE ->
                    new ErrorDescriptor(
                            HttpStatus.SERVICE_UNAVAILABLE,
                            "A required service is unavailable");
            case CORE_TIMEOUT ->
                    new ErrorDescriptor(
                            HttpStatus.GATEWAY_TIMEOUT,
                            "Core Backend request timed out");
            case PAYMENT_NOT_CONFIGURED ->
                    new ErrorDescriptor(
                            HttpStatus.SERVICE_UNAVAILABLE,
                            "Online payment is not set up for this deployment");
        };
    }

    private record ErrorDescriptor(HttpStatus status, String message) {}
}
