package cz.cvut.ear.bus2holiday.payment.gateway;

public enum GatewayPaymentState {
    REQUIRES_ACTION,
    SUCCEEDED,
    DECLINED,
    CANCELLED
}
