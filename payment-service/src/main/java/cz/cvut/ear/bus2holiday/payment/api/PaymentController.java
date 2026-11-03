package cz.cvut.ear.bus2holiday.payment.api;

import cz.cvut.ear.bus2holiday.payment.application.PaymentApplicationService;
import cz.cvut.ear.bus2holiday.payment.application.PaymentInitiation;
import cz.cvut.ear.bus2holiday.payment.application.PaymentSnapshot;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;

@RestController
@RequestMapping("/api/payments")
public class PaymentController {

    private final PaymentApplicationService paymentService;

    public PaymentController(PaymentApplicationService paymentService) {
        this.paymentService = paymentService;
    }

    @GetMapping("/config")
    public PaymentConfigResponse configuration() {
        return paymentService
                .clientConfiguration()
                .map(
                        settings ->
                                new PaymentConfigResponse(
                                        true, settings.provider(), settings.publishableKey()))
                .orElseGet(PaymentConfigResponse::disabled);
    }

    @PostMapping
    public ResponseEntity<PaymentResponse> initiate(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody CreatePaymentRequest request) {
        Long userId = currentUserId(jwt);
        PaymentInitiation result =
                paymentService.initiate(
                        userId,
                        request.reservationId(),
                        request.paymentMethodId());
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status)
                .body(PaymentResponse.from(result.payment(), result.clientSecret()));
    }

    @PostMapping("/confirm")
    public ResponseEntity<PaymentResponse> confirm(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody ConfirmPaymentRequest request) {
        PaymentSnapshot payment =
                paymentService.confirm(currentUserId(jwt), request.paymentToken());
        return ResponseEntity.ok(PaymentResponse.from(payment));
    }

    private Long currentUserId(Jwt jwt) {
        Object claim = jwt == null ? null : jwt.getClaim("userId");
        if (!(claim instanceof Number number)) {
            throw new IllegalStateException("Authenticated JWT has no numeric user ID");
        }
        try {
            long userId = new BigDecimal(number.toString()).longValueExact();
            if (userId <= 0) {
                throw new ArithmeticException("User ID must be positive");
            }
            return userId;
        } catch (ArithmeticException exception) {
            throw new IllegalStateException("Authenticated JWT has an invalid user ID");
        }
    }
}
