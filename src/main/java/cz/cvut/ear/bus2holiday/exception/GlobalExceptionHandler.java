package cz.cvut.ear.bus2holiday.exception;

import jakarta.persistence.EntityNotFoundException;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Translates exceptions into HTTP responses, so controllers can throw domain exceptions and stay
 * free of status-code handling.
 *
 * <p>The mapping is deliberate about which failures are the client's and which are ours. A seat
 * already taken is 409, not 400 — the request was well-formed, the world simply changed. An expired
 * reservation is 410 rather than 404, which tells a client the resource existed and is gone instead
 * of implying it never existed. Validation failures return the offending fields so a form can
 * highlight them rather than showing one generic message.
 *
 * <p>Response bodies use {@link ApiError} — a short machine-readable label plus a human message —
 * and never carry a stack trace or an internal identifier.
 *
 * <p>The catch-all at the bottom is the one to be careful with: anything not mapped above becomes
 * 500. Spring reports several ordinary situations as exceptions, so an unmatched path and an
 * unsupported HTTP verb are handled explicitly just above it — without those they would land in the
 * catch-all and report a client mistake as a server fault, logging a stack trace for every stray
 * request.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger LOG = LoggerFactory.getLogger(GlobalExceptionHandler.class);


    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiError> handleAccessDenied(AccessDeniedException ex) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(
                        new ApiError(
                                "Access denied",
                                "You do not have permission to perform this action"));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidationErrors(
            MethodArgumentNotValidException ex) {
        LOG.warn(
                "Request validation failed for {} field(s)",
                ex.getBindingResult().getFieldErrorCount());
        Map<String, Object> errors = new HashMap<>();
        errors.put("error", "Validation failed");

        Map<String, String> fieldErrors = new HashMap<>();
        ex.getBindingResult()
                .getFieldErrors()
                .forEach(error -> fieldErrors.put(error.getField(), error.getDefaultMessage()));

        errors.put("fieldErrors", fieldErrors);
        errors.put("message", "Request validation failed. Check fieldErrors for details.");

        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(errors);
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiError> handleDataIntegrityViolation(
            DataIntegrityViolationException ex) {
        String message = "Cannot delete entity because it is referenced by other records";
        if (ex.getMessage() != null && ex.getMessage().contains("route")) {
            message = "Cannot delete route because it has associated trips or other dependencies";
        } else if (ex.getMessage() != null && ex.getMessage().contains("bus")) {
            message = "Cannot delete bus because it has associated trips";
        }
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("Data integrity violation", message));
    }

    @ExceptionHandler(EntityNotFoundException.class)
    public ResponseEntity<ApiError> handleEntityNotFound(EntityNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ApiError("Entity not found", ex.getMessage()));
    }

    @ExceptionHandler(ReservationNotFoundException.class)
    public ResponseEntity<ApiError> handleNotFound(ReservationNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ApiError("Reservation not found", ex.getMessage()));
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ApiError> handleResourceNotFound(ResourceNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ApiError("Resource not found", ex.getMessage()));
    }

    @ExceptionHandler(CancellationNotAllowedException.class)
    public ResponseEntity<ApiError> handleCancellationNotAllowed(
            CancellationNotAllowedException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ApiError("Cancellation not allowed", ex.getMessage()));
    }

    @ExceptionHandler(SeatUnavailableException.class)
    public ResponseEntity<ApiError> handleSeatUnavailable(SeatUnavailableException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("Seat unavailable", ex.getMessage()));
    }

    @ExceptionHandler(ReservationExpiredException.class)
    public ResponseEntity<ApiError> handleReservationExpired(ReservationExpiredException ex) {
        return ResponseEntity.status(HttpStatus.GONE)
                .body(new ApiError("Reservation expired", ex.getMessage()));
    }

    @ExceptionHandler(PaymentEligibilityExpiredException.class)
    public ResponseEntity<ApiError> handlePaymentEligibilityExpired(
            PaymentEligibilityExpiredException ex) {
        return ResponseEntity.status(HttpStatus.GONE)
                .body(new ApiError("Reservation expired", ex.getMessage()));
    }

    @ExceptionHandler(PaymentNotAllowedException.class)
    public ResponseEntity<ApiError> handlePaymentNotAllowed(PaymentNotAllowedException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ApiError("Payment not allowed", ex.getMessage()));
    }

    @ExceptionHandler(ForbiddenException.class)
    public ResponseEntity<ApiError> handleForbidden(ForbiddenException ex) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ApiError("Forbidden", ex.getMessage()));
    }

    @ExceptionHandler(UnauthorizedException.class)
    public ResponseEntity<ApiError> handleUnauthorized(UnauthorizedException ex) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(new ApiError("Unauthorized", ex.getMessage()));
    }

    @ExceptionHandler(org.springframework.security.core.AuthenticationException.class)
    public ResponseEntity<ApiError> handleAuthenticationException(org.springframework.security.core.AuthenticationException ex) {
        LOG.error("AuthenticationException caught: ", ex);
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(new ApiError("Authentication failed", "Invalid email or password"));
    }


    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ApiError> handleIllegalState(IllegalStateException ex) {
        LOG.error("IllegalStateException caught: ", ex);
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("Illegal state", ex.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handleIllegalArgument(IllegalArgumentException ex) {
        LOG.error("IllegalArgumentException caught: ", ex);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ApiError("Bad request", ex.getMessage()));
    }

    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> handleHttpMessageNotReadable(org.springframework.http.converter.HttpMessageNotReadableException ex) {
        LOG.error("HttpMessageNotReadableException caught: ", ex);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ApiError("Bad request", "Malformed JSON request body"));
    }

    // An unmatched path falls through to the static resource handler, which throws
    // NoResourceFoundException. Without this mapping the catch-all below answers every unknown URL
    // with 500 and logs a full stack trace at ERROR, when the accurate answer is a quiet 404.
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiError> handleNoResourceFound(NoResourceFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ApiError("Not found", "No endpoint matches this request"));
    }

    // Same reason: a known path reached with an unsupported verb is a 405, not a server fault.
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiError> handleMethodNotSupported(
            HttpRequestMethodNotSupportedException ex) {
        HttpHeaders headers = new HttpHeaders();
        Set<HttpMethod> supported = ex.getSupportedHttpMethods();
        if (supported != null && !supported.isEmpty()) {
            // RFC 9110 requires Allow on a 405 response.
            headers.setAllow(supported);
        }
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .headers(headers)
                .body(
                        new ApiError(
                                "Method not allowed",
                                ex.getMethod() + " is not supported for this endpoint"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleAllExceptions(Exception ex) {
        LOG.error("Unhandled exception caught: ", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(
                        new ApiError(
                                "Internal server error",
                                "An unexpected error occurred"));
    }
}
