package cz.cvut.ear.bus2holiday.service;

/**
 * A cache that can be fully reconciled against its source of truth. Implementations register
 * themselves as Spring beans; {@link cz.cvut.ear.bus2holiday.config.CacheScheduler} discovers all
 * of them and drives the shared 12h reload schedule, so each cache never needs its own
 * {@code @Scheduled} method.
 */
public interface CacheReloader {

    void reload();

    String getCacheName();
}
