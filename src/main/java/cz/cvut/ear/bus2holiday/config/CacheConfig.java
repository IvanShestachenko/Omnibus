package cz.cvut.ear.bus2holiday.config;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.util.concurrent.TimeUnit;

/**
 * Local per-instance revocation cache for banned users. A 48h expiry gives a safe buffer over the
 * 12h token lifetime (server clock drift), and is refreshed on every ban/unban plus a periodic
 * full reload (see {@link cz.cvut.ear.bus2holiday.service.BannedUsersCacheReloader}).
 */
@Configuration
@EnableScheduling
public class CacheConfig {

    @Bean
    public Cache<Long, Boolean> bannedUsersCache() {
        return Caffeine.newBuilder().expireAfterWrite(48, TimeUnit.HOURS).build();
    }
}
