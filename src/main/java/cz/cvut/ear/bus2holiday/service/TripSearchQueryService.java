package cz.cvut.ear.bus2holiday.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import cz.cvut.ear.bus2holiday.dto.response.TripResponse;
import cz.cvut.ear.bus2holiday.search.TripSearchCriteria;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/** Cache-aside facade that keeps cache hits outside the transactional search service. */
@Service
public class TripSearchQueryService {

    private final TripService tripService;
    private final Cache<TripSearchCriteria, CachedSearchResult> cache;
    private final AtomicLong cacheGeneration = new AtomicLong();
    private final boolean cacheEnabled;

    public TripSearchQueryService(
            TripService tripService,
            @Value("${app.cache.trip-search.enabled:true}") boolean cacheEnabled,
            @Value("${app.cache.trip-search.maximum-size:512}") long maximumSize,
            @Value("${app.cache.trip-search.ttl:30s}") Duration ttl) {
        if (maximumSize < 1) {
            throw new IllegalArgumentException("Trip search cache maximum size must be positive");
        }
        if (ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("Trip search cache TTL must be positive");
        }

        this.tripService = tripService;
        this.cacheEnabled = cacheEnabled;
        this.cache = Caffeine.newBuilder()
                .maximumSize(maximumSize)
                .expireAfterWrite(ttl)
                .recordStats()
                .build();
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
        if (!cacheEnabled) {
            return loadFromDatabase(criteria);
        }

        for (int attempt = 0; attempt < 2; attempt++) {
            CachedSearchResult cached = cache.get(criteria, this::loadCached);
            long currentGeneration = cacheGeneration.get();
            if (cached.generation() == currentGeneration) {
                return cached.trips();
            }
            cache.asMap().remove(criteria, cached);
        }

        // A continuously changing dataset should not make the request retry forever.
        return loadFromDatabase(criteria);
    }

    public void invalidateAll() {
        cacheGeneration.incrementAndGet();
        cache.invalidateAll();
    }

    private CachedSearchResult loadCached(TripSearchCriteria criteria) {
        long generationBeforeLoad = cacheGeneration.get();
        return new CachedSearchResult(generationBeforeLoad, List.copyOf(loadFromDatabase(criteria)));
    }

    private List<TripResponse> loadFromDatabase(TripSearchCriteria criteria) {
        return tripService.searchTripsNew(
                criteria.fromCity(),
                criteria.fromTerminalId(),
                criteria.toCity(),
                criteria.toTerminalId(),
                criteria.date(),
                criteria.passengers());
    }

    private record CachedSearchResult(long generation, List<TripResponse> trips) {}
}
