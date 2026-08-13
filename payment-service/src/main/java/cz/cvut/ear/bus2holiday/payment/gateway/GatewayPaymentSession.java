package cz.cvut.ear.bus2holiday.payment.gateway;

public record GatewayPaymentSession(
        String externalTransactionId,
        GatewayPaymentState state) {}
