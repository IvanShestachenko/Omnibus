package cz.cvut.ear.bus2holiday.payment.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.net.URI;
import java.time.Duration;
import java.util.Set;

@Validated
@ConfigurationProperties("payment.core")
public record CoreClientProperties(
        @NotNull URI baseUrl,
        @NotBlank @Size(min = 32) String systemToken,
        @NotNull Duration connectTimeout,
        @NotNull Duration readTimeout) {

    private static final Set<String> SUPPORTED_SCHEMES = Set.of("http", "https");

    public CoreClientProperties {
        if (baseUrl != null && !SUPPORTED_SCHEMES.contains(baseUrl.getScheme())) {
            throw new IllegalArgumentException("Core Backend URL must use HTTP or HTTPS");
        }
        requirePositive(connectTimeout, "Core connect timeout");
        requirePositive(readTimeout, "Core read timeout");
    }

    private static void requirePositive(Duration duration, String propertyName) {
        if (duration != null && (duration.isZero() || duration.isNegative())) {
            throw new IllegalArgumentException(propertyName + " must be positive");
        }
    }
}
