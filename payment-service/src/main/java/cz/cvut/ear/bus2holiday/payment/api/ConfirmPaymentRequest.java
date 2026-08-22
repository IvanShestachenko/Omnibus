package cz.cvut.ear.bus2holiday.payment.api;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record ConfirmPaymentRequest(@NotNull UUID paymentToken) {}
