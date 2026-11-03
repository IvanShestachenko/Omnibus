package cz.cvut.ear.bus2holiday.payment.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

class StripeSignatureVerifierTest {

    private static final String SECRET = "whsec_test_secret";
    private static final long SIGNED_AT = 1_700_000_000L;
    private static final byte[] PAYLOAD = "{\"id\":\"evt_1\"}".getBytes(StandardCharsets.UTF_8);
    // Computed independently:
    //   printf '%s' '1700000000.{"id":"evt_1"}' | openssl dgst -sha256 -hmac whsec_test_secret
    private static final String SIGNATURE =
            "248a374f50f943a28b0f6ab50faf9a7e7e29b710fa26df9fb1618b9bf8ea9c9a";

    private final StripeSignatureVerifier verifier = verifierAt(SIGNED_AT + 30);

    @Test
    void acceptsTheSignatureStripeComputesForTheRawBody() {
        assertThatCode(() -> verifier.verify(PAYLOAD, "t=" + SIGNED_AT + ",v1=" + SIGNATURE))
                .doesNotThrowAnyException();
    }

    @Test
    void acceptsAnyOfSeveralSignaturesWhileASecretIsBeingRolledAndIgnoresV0() {
        String header =
                "t=" + SIGNED_AT
                        + ",v0=" + "0".repeat(64)
                        + ",v1=" + "f".repeat(64)
                        + ",v1=" + SIGNATURE;

        assertThatCode(() -> verifier.verify(PAYLOAD, header)).doesNotThrowAnyException();
    }

    @Test
    void refusesARequestWithoutTheHeader() {
        assertReason(() -> verifier.verify(PAYLOAD, null),
                StripeSignatureException.Reason.MISSING_HEADER);
        assertReason(() -> verifier.verify(PAYLOAD, "  "),
                StripeSignatureException.Reason.MISSING_HEADER);
    }

    @Test
    void refusesAHeaderWithoutATimestampOrAV1Signature() {
        assertReason(() -> verifier.verify(PAYLOAD, "v1=" + SIGNATURE),
                StripeSignatureException.Reason.MALFORMED_HEADER);
        assertReason(() -> verifier.verify(PAYLOAD, "t=" + SIGNED_AT + ",v0=" + SIGNATURE),
                StripeSignatureException.Reason.MALFORMED_HEADER);
        assertReason(() -> verifier.verify(PAYLOAD, "t=17e8,v1=" + SIGNATURE),
                StripeSignatureException.Reason.MALFORMED_HEADER);
    }

    @Test
    void refusesABodyThatWasChangedAfterSigning() {
        byte[] tampered = "{\"id\":\"evt_2\"}".getBytes(StandardCharsets.UTF_8);

        assertReason(() -> verifier.verify(tampered, "t=" + SIGNED_AT + ",v1=" + SIGNATURE),
                StripeSignatureException.Reason.NO_MATCHING_SIGNATURE);
    }

    @Test
    void refusesATimestampThatWasChangedAfterSigning() {
        assertReason(() -> verifier.verify(PAYLOAD, "t=" + (SIGNED_AT + 1) + ",v1=" + SIGNATURE),
                StripeSignatureException.Reason.NO_MATCHING_SIGNATURE);
    }

    @Test
    void refusesASignatureMadeWithAnotherSecret() {
        StripeSignatureVerifier other =
                StripeSignatureVerifier.of(
                        "whsec_other", Duration.ofMinutes(5), fixedClock(SIGNED_AT));

        assertReason(() -> other.verify(PAYLOAD, "t=" + SIGNED_AT + ",v1=" + SIGNATURE),
                StripeSignatureException.Reason.NO_MATCHING_SIGNATURE);
    }

    @Test
    void refusesAGenuineSignatureOutsideTheToleranceInEitherDirection() {
        String header = "t=" + SIGNED_AT + ",v1=" + SIGNATURE;

        assertReason(() -> verifierAt(SIGNED_AT + 301).verify(PAYLOAD, header),
                StripeSignatureException.Reason.TIMESTAMP_OUTSIDE_TOLERANCE);
        assertReason(() -> verifierAt(SIGNED_AT - 301).verify(PAYLOAD, header),
                StripeSignatureException.Reason.TIMESTAMP_OUTSIDE_TOLERANCE);
        assertThatCode(() -> verifierAt(SIGNED_AT + 300).verify(PAYLOAD, header))
                .doesNotThrowAnyException();
    }

    @Test
    void aBlankSecretLeavesTheVerifierUnconfigured() {
        StripeSignatureVerifier unconfigured =
                StripeSignatureVerifier.of(" ", Duration.ofMinutes(5), fixedClock(SIGNED_AT));

        assertThat(unconfigured.configured()).isFalse();
        assertThatThrownBy(() -> unconfigured.verify(PAYLOAD, "t=1,v1=" + SIGNATURE))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anAccountKeyInPlaceOfTheSigningSecretRefusesToStartWithoutPrintingIt() {
        assertThatThrownBy(
                        () ->
                                StripeSignatureVerifier.of(
                                        "sk_test_secret", Duration.ofMinutes(5), Clock.systemUTC()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("STRIPE_WEBHOOK_SECRET")
                .hasMessageNotContaining("sk_test_secret");
        assertThatThrownBy(
                        () -> StripeSignatureVerifier.of(SECRET, Duration.ZERO, Clock.systemUTC()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("STRIPE_WEBHOOK_TOLERANCE");
    }

    @Test
    void neverPrintsTheSecret() {
        assertThat(verifier.toString()).doesNotContain(SECRET);
    }

    private static StripeSignatureVerifier verifierAt(long epochSecond) {
        return StripeSignatureVerifier.of(SECRET, Duration.ofMinutes(5), fixedClock(epochSecond));
    }

    private static Clock fixedClock(long epochSecond) {
        return Clock.fixed(Instant.ofEpochSecond(epochSecond), ZoneOffset.UTC);
    }

    private static void assertReason(
            ThrowingCallable call,
            StripeSignatureException.Reason reason) {
        assertThatThrownBy(call)
                .isInstanceOf(StripeSignatureException.class)
                .extracting("reason")
                .isEqualTo(reason);
    }
}
