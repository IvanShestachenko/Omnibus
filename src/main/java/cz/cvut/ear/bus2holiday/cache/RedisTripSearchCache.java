package cz.cvut.ear.bus2holiday.cache;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import cz.cvut.ear.bus2holiday.dto.response.TripResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Redis adapter with bounded staleness and fail-open fallback to PostgreSQL. */
@Component
@ConditionalOnProperty(
        prefix = "app.cache.trip-search", name = "enabled", havingValue = "true")
public class RedisTripSearchCache implements TripSearchCache {

    private static final Logger LOG = LoggerFactory.getLogger(RedisTripSearchCache.class);
    private static final int SCHEMA_VERSION = 1;

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final String keyPrefix;
    private final Duration ttl;
    private final Duration emptyTtl;
    private final AtomicBoolean redisFailureLogged = new AtomicBoolean();

    public RedisTripSearchCache(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            @Value("${app.cache.trip-search.key-prefix}") String keyPrefix,
            @Value("${app.cache.trip-search.ttl}") Duration ttl,
            @Value("${app.cache.trip-search.empty-ttl}") Duration emptyTtl) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.keyPrefix = keyPrefix;
        this.ttl = ttl;
        this.emptyTtl = emptyTtl;
    }

    @Override
    public TripSearchCacheLookup find(TripSearchCacheKey key) {
        String redisKey = redisKey(key);
        try {
            String json = redisTemplate.opsForValue().get(redisKey);
            markRedisAvailable();
            if (json == null) {
                return TripSearchCacheLookup.miss();
            }

            TripSearchCacheEntry entry =
                    objectMapper.readValue(json, TripSearchCacheEntry.class);
            if (entry.schemaVersion() != SCHEMA_VERSION) {
                return deleteQuietly(redisKey)
                        ? TripSearchCacheLookup.miss()
                        : TripSearchCacheLookup.unavailable();
            }
            return TripSearchCacheLookup.hit(entry.trips());
        } catch (JsonProcessingException ex) {
            LOG.warn("Discarding unreadable trip-search cache entry {}", redisKey);
            return deleteQuietly(redisKey)
                    ? TripSearchCacheLookup.miss()
                    : TripSearchCacheLookup.unavailable();
        } catch (DataAccessException ex) {
            logRedisFailure("read", ex);
            return TripSearchCacheLookup.unavailable();
        }
    }

    @Override
    public void store(TripSearchCacheKey key, List<TripResponse> trips) {
        try {
            TripSearchCacheEntry entry =
                    new TripSearchCacheEntry(
                            SCHEMA_VERSION, OffsetDateTime.now(ZoneOffset.UTC), trips);
            String json = objectMapper.writeValueAsString(entry);
            Duration entryTtl = trips.isEmpty() ? emptyTtl : ttl;
            redisTemplate.opsForValue().set(redisKey(key), json, entryTtl);
            markRedisAvailable();
        } catch (JsonProcessingException ex) {
            LOG.warn("Trip-search response could not be serialized for Redis", ex);
        } catch (DataAccessException ex) {
            logRedisFailure("write", ex);
        }
    }

    private String redisKey(TripSearchCacheKey key) {
        return keyPrefix + key.digest();
    }

    private boolean deleteQuietly(String redisKey) {
        try {
            redisTemplate.delete(redisKey);
            return true;
        } catch (DataAccessException ex) {
            logRedisFailure("delete", ex);
            return false;
        }
    }

    private void logRedisFailure(String operation, DataAccessException ex) {
        if (redisFailureLogged.compareAndSet(false, true)) {
            LOG.warn(
                    "Trip-search Redis {} failed; requests will use PostgreSQL until it recovers: {}",
                    operation,
                    ex.getMostSpecificCause().getMessage());
        } else {
            LOG.debug("Trip-search Redis {} is still unavailable", operation);
        }
    }

    private void markRedisAvailable() {
        if (redisFailureLogged.compareAndSet(true, false)) {
            LOG.info("Trip-search Redis cache recovered");
        }
    }
}
