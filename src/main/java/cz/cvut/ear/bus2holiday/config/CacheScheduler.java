package cz.cvut.ear.bus2holiday.config;

import cz.cvut.ear.bus2holiday.service.CacheReloader;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Single coordinator for every {@link CacheReloader} (bannedUsers today; terminals/routeStops/trips
 * to follow), so all caches reload on one shared tick instead of each scheduling its own — avoiding
 * several concurrent DB queries firing at slightly different offsets, and giving one place to hang
 * a manual "reload all caches" admin trigger later.
 */
@Component
public class CacheScheduler {

    private static final Logger LOG = LoggerFactory.getLogger(CacheScheduler.class);
    private static final long RELOAD_INTERVAL_MS = 12 * 60 * 60 * 1000L;

    private final List<CacheReloader> cacheReloaders;

    public CacheScheduler(List<CacheReloader> cacheReloaders) {
        this.cacheReloaders = cacheReloaders;
    }

    @Scheduled(fixedRate = RELOAD_INTERVAL_MS)
    public void reloadAllCaches() {
        LOG.info("Starting scheduled full reload for all application caches...");
        int failedReloads = 0;
        for (CacheReloader reloader : cacheReloaders) {
            try {
                LOG.info("Reloading cache: {}", reloader.getCacheName());
                reloader.reload();
            } catch (Exception e) {
                failedReloads++;
                LOG.error("Failed to reload cache: {}", reloader.getCacheName(), e);
                // Continue so one cache's failure doesn't block the others' reload.
            }
        }
        if (failedReloads == 0) {
            LOG.info("All {} application caches successfully reloaded.", cacheReloaders.size());
        } else {
            LOG.warn(
                    "Cache reload completed with {} failure(s) out of {} cache(s).",
                    failedReloads,
                    cacheReloaders.size());
        }
    }
}
