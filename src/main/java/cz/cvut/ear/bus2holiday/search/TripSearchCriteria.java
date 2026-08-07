package cz.cvut.ear.bus2holiday.search;

import java.text.Normalizer;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Objects;

/** Normalized criteria shared by the cache key and the PostgreSQL search. */
public record TripSearchCriteria(
        String fromCity,
        Long fromTerminalId,
        String toCity,
        Long toTerminalId,
        LocalDate date,
        int passengers) {

    public TripSearchCriteria {
        Objects.requireNonNull(date, "Search date must not be null");
        if (passengers < 1 || passengers > 20) {
            throw new IllegalArgumentException("Passenger count must be between 1 and 20");
        }
    }

    public static TripSearchCriteria from(
            String fromCity,
            Long fromTerminalId,
            String toCity,
            Long toTerminalId,
            LocalDate date,
            Integer passengers) {
        Long normalizedFromTerminalId = normalizeTerminalId(fromTerminalId);
        Long normalizedToTerminalId = normalizeTerminalId(toTerminalId);
        int requiredSeats = passengers == null ? 1 : passengers;

        return new TripSearchCriteria(
                normalizedFromTerminalId == null ? normalizeCity(fromCity) : null,
                normalizedFromTerminalId,
                normalizedToTerminalId == null ? normalizeCity(toCity) : null,
                normalizedToTerminalId,
                date,
                requiredSeats);
    }

    private static Long normalizeTerminalId(Long terminalId) {
        return terminalId != null && terminalId > 0 ? terminalId : null;
    }

    private static String normalizeCity(String city) {
        if (city == null || city.isBlank()) {
            return null;
        }
        return Normalizer.normalize(city.strip(), Normalizer.Form.NFC)
                .toLowerCase(Locale.ROOT);
    }
}
