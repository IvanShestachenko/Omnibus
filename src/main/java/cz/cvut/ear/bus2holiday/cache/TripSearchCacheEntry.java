package cz.cvut.ear.bus2holiday.cache;

import cz.cvut.ear.bus2holiday.dto.response.TripResponse;

import java.time.OffsetDateTime;
import java.util.List;

/** Versioned JSON value stored in Redis rather than serializing JPA entities. */
public record TripSearchCacheEntry(
        int schemaVersion, OffsetDateTime cachedAt, List<TripResponse> trips) {

    public TripSearchCacheEntry {
        trips = List.copyOf(trips);
    }
}
