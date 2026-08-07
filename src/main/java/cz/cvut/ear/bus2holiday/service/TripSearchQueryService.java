package cz.cvut.ear.bus2holiday.service;

import cz.cvut.ear.bus2holiday.cache.TripSearchCache;
import cz.cvut.ear.bus2holiday.cache.TripSearchCacheKey;
import cz.cvut.ear.bus2holiday.cache.TripSearchCacheLookup;
import cz.cvut.ear.bus2holiday.dto.response.TripResponse;
import cz.cvut.ear.bus2holiday.search.TripSearchCriteria;

import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;

/** Checks the shared cache before entering the transactional PostgreSQL search service. */
@Service
public class TripSearchQueryService {

    private final TripSearchCache tripSearchCache;
    private final TripService tripService;

    public TripSearchQueryService(TripSearchCache tripSearchCache, TripService tripService) {
        this.tripSearchCache = tripSearchCache;
        this.tripService = tripService;
    }

    public List<TripResponse> searchTrips(
            String fromCity,
            Long fromTerminalId,
            String toCity,
            Long toTerminalId,
            LocalDate date,
            Integer passengers) {
        TripSearchCriteria criteria =
                TripSearchCriteria.from(
                        fromCity, fromTerminalId, toCity, toTerminalId, date, passengers);
        TripSearchCacheKey key = TripSearchCacheKey.from(criteria);

        TripSearchCacheLookup lookup = tripSearchCache.find(key);
        if (lookup.trips().isPresent()) {
            return lookup.trips().orElseThrow();
        }

        List<TripResponse> trips =
                tripService.searchTripsNew(
                        criteria.fromCity(),
                        criteria.fromTerminalId(),
                        criteria.toCity(),
                        criteria.toTerminalId(),
                        criteria.date(),
                        criteria.passengers());
        if (lookup.cacheAvailable()) {
            tripSearchCache.store(key, trips);
        }
        return trips;
    }
}
