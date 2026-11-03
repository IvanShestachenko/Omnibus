package cz.cvut.ear.bus2holiday.payment.api;

/**
 * Tells the browser whether online payment is available and, if so, which provider to load.
 * Only public values belong here.
 */
public record PaymentConfigResponse(boolean enabled, String provider, String publishableKey) {

    static PaymentConfigResponse disabled() {
        return new PaymentConfigResponse(false, null, null);
    }
}
