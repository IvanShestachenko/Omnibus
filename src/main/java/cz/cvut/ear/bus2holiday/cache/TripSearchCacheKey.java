package cz.cvut.ear.bus2holiday.cache;

import cz.cvut.ear.bus2holiday.search.TripSearchCriteria;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Builds a stable, version-independent digest from the effective search criteria. */
public record TripSearchCacheKey(String digest) {

    public TripSearchCacheKey {
        if (digest == null || digest.isBlank()) {
            throw new IllegalArgumentException("Cache-key digest must not be blank");
        }
    }

    public static TripSearchCacheKey from(TripSearchCriteria criteria) {
        String from = endpoint(criteria.fromTerminalId(), criteria.fromCity());
        String to = endpoint(criteria.toTerminalId(), criteria.toCity());
        String canonical =
                encode(from)
                        + encode(to)
                        + encode(criteria.date().toString())
                        + encode(Integer.toString(criteria.passengers()));

        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            return new TripSearchCacheKey(
                    HexFormat.of().formatHex(sha256.digest(canonical.getBytes(StandardCharsets.UTF_8))));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime", ex);
        }
    }

    private static String endpoint(Long terminalId, String city) {
        if (terminalId != null && terminalId > 0) {
            return "terminal:" + terminalId;
        }
        if (city == null || city.isBlank()) {
            return "*";
        }
        return "city:" + city;
    }

    private static String encode(String value) {
        return value.length() + ":" + value;
    }
}
