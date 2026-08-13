package cz.cvut.ear.bus2holiday.payment.application;

public record InitiatedPayment(PaymentSnapshot payment, boolean created) {}
