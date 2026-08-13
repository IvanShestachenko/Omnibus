package cz.cvut.ear.bus2holiday.payment.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record CreatePaymentRequest(
        @NotNull @Positive Long reservationId,
        @NotBlank
                @Size(max = 100)
                @Pattern(regexp = "pm_[A-Za-z0-9_]{1,96}")
                String paymentMethodId) {}
