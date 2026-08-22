package cz.cvut.ear.bus2holiday.messaging;

import cz.cvut.ear.bus2holiday.service.TripSearchQueryService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

@Component
public class TripSearchCacheInvalidationHandler implements CacheInvalidationHandler {

    private static final Logger LOG =
            LoggerFactory.getLogger(TripSearchCacheInvalidationHandler.class);
    private static final Set<String> SEARCH_TABLES =
            Set.of(
                    "trip",
                    "route",
                    "route_stop",
                    "terminal",
                    "bus",
                    "user",
                    "reservation",
                    "reservation_passenger",
                    DatabaseChangeEvent.CACHE_BOOTSTRAP_TABLE);

    private final TripSearchQueryService tripSearchQueryService;

    public TripSearchCacheInvalidationHandler(TripSearchQueryService tripSearchQueryService) {
        this.tripSearchQueryService = tripSearchQueryService;
    }

    @Override
    public void handle(List<DatabaseChangeEvent> events) {
        long relevantEvents =
                events.stream().filter(event -> SEARCH_TABLES.contains(event.table())).count();
        if (relevantEvents == 0) {
            return;
        }

        invalidateAll();
        LOG.info("Invalidated local trip search cache after {} CDC event(s)", relevantEvents);
    }

    @Override
    public void invalidateAll() {
        tripSearchQueryService.invalidateAll();
    }
}
