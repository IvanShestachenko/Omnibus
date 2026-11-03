package cz.cvut.ear.bus2holiday.payment.application;

/**
 * Result of {@link PaymentApplicationService#initiate}. The client secret is present while the
 * provider session waits for the customer to confirm it, and is never stored by this service.
 */
public record PaymentInitiation(PaymentSnapshot payment, boolean created, String clientSecret) {

    @Override
    public String toString() {
        return "PaymentInitiation[payment=" + payment + ", created=" + created + "]";
    }
}
