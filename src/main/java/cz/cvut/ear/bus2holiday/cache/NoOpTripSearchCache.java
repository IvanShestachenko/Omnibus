package cz.cvut.ear.bus2holiday.cache;

import cz.cvut.ear.bus2holiday.dto.response.TripResponse;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;

/** Keeps direct local Maven runs independent from Redis unless caching is explicitly enabled. */
@Component
@ConditionalOnProperty(
        prefix = "app.cache.trip-search",
        name = "enabled",
        havingValue = "false",
        matchIfMissing = true)
public class NoOpTripSearchCache implements TripSearchCache {

    @Override
    public TripSearchCacheLookup find(TripSearchCacheKey key) {
        return TripSearchCacheLookup.unavailable();
    }

    @Override
    public void store(TripSearchCacheKey key, List<TripResponse> trips) {
        // PostgreSQL already produced the response; there is nothing else to do.
    }
}
