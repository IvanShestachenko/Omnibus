package cz.cvut.ear.bus2holiday.service;

import com.github.benmanes.caffeine.cache.Cache;

import cz.cvut.ear.bus2holiday.dao.UserRepository;

import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.Set;

/**
 * Reconciles the local {@code bannedUsers} cache against the database, as a safety net for missed
 * real-time invalidation events (or a single-instance deployment with no such events at all yet).
 * Adds newly-banned IDs before evicting stale ones, so a banned ID is never briefly absent from
 * the cache during a reload. Scheduling is owned by {@link cz.cvut.ear.bus2holiday.config.CacheScheduler},
 * which drives every {@link CacheReloader} on one shared 12h tick rather than each cache scheduling
 * its own reload independently.
 */
@Component
public class BannedUsersCacheReloader implements CacheReloader {

    private static final int LOOKBACK_DAYS = 2;

    private final Cache<Long, Boolean> bannedUsersCache;
    private final UserRepository userRepository;

    public BannedUsersCacheReloader(Cache<Long, Boolean> bannedUsersCache, UserRepository userRepository) {
        this.bannedUsersCache = bannedUsersCache;
        this.userRepository = userRepository;
    }

    @Override
    public void reload() {
        OffsetDateTime since = OffsetDateTime.now().minusDays(LOOKBACK_DAYS);
        Set<Long> currentlyBanned = new HashSet<>(userRepository.findBannedUserIdsSince(since));

        currentlyBanned.forEach(id -> bannedUsersCache.put(id, Boolean.TRUE));

        bannedUsersCache.asMap().keySet().stream()
                .filter(id -> !currentlyBanned.contains(id))
                .forEach(bannedUsersCache::invalidate);
    }

    @Override
    public String getCacheName() {
        return "bannedUsers";
    }
}
