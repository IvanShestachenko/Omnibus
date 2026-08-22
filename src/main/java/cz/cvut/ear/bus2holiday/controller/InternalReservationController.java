package cz.cvut.ear.bus2holiday.controller;

import cz.cvut.ear.bus2holiday.dto.response.InternalPaymentEligibilityResponse;
import cz.cvut.ear.bus2holiday.service.PaymentEligibilityService;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/booking/internal/reservations")
public class InternalReservationController {

    private final PaymentEligibilityService paymentEligibilityService;

    public InternalReservationController(PaymentEligibilityService paymentEligibilityService) {
        this.paymentEligibilityService = paymentEligibilityService;
    }

    @GetMapping("/{reservationId}")
    @PreAuthorize("hasAuthority('ROLE_SYSTEM')")
    public ResponseEntity<InternalPaymentEligibilityResponse> getPaymentEligibility(
            @PathVariable Long reservationId) {
        return ResponseEntity.ok(paymentEligibilityService.getEligibility(reservationId));
    }
}
