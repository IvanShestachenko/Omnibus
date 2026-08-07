package cz.cvut.ear.bus2holiday.cache;

import cz.cvut.ear.bus2holiday.dto.response.TripResponse;

import java.util.List;
import java.util.Optional;

/** Distinguishes a normal cache miss from an unavailable cache. */
public record TripSearchCacheLookup(
        Optional<List<TripResponse>> trips, boolean cacheAvailable) {

    public TripSearchCacheLookup {
        trips = trips.map(List::copyOf);
    }

    public static TripSearchCacheLookup hit(List<TripResponse> trips) {
        return new TripSearchCacheLookup(Optional.of(trips), true);
    }

    public static TripSearchCacheLookup miss() {
        return new TripSearchCacheLookup(Optional.empty(), true);
    }

    public static TripSearchCacheLookup unavailable() {
        return new TripSearchCacheLookup(Optional.empty(), false);
    }
}
