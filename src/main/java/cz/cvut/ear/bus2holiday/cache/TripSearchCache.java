package cz.cvut.ear.bus2holiday.cache;

import cz.cvut.ear.bus2holiday.dto.response.TripResponse;

import java.util.List;

/** Shared, disposable cache for final public trip-search responses. */
public interface TripSearchCache {

    TripSearchCacheLookup find(TripSearchCacheKey key);

    void store(TripSearchCacheKey key, List<TripResponse> trips);
}
