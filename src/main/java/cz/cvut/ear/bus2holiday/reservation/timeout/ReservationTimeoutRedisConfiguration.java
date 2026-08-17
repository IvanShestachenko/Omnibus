package cz.cvut.ear.bus2holiday.reservation.timeout;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.Config;
import org.redisson.config.SingleServerConfig;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ReservationTimeoutProperties.class)
@ConditionalOnProperty(
        prefix = "app.reservation-timeout",
        name = "enabled",
        havingValue = "true")
public class ReservationTimeoutRedisConfiguration {

    @Bean(destroyMethod = "shutdown")
    public RedissonClient reservationTimeoutRedissonClient(
            ReservationTimeoutProperties properties) {
        ReservationTimeoutProperties.Redis redis = properties.redis();
        if (redis == null || redis.address() == null || redis.address().isBlank()) {
            throw new IllegalStateException("Reservation timeout Redis address is required");
        }
        if (!redis.address().startsWith("redis://")
                && !redis.address().startsWith("rediss://")) {
            throw new IllegalStateException(
                    "Reservation timeout Redis address must use redis:// or rediss://");
        }

        Config config = new Config();
        config.setCodec(StringCodec.INSTANCE);
        SingleServerConfig server = config.useSingleServer().setAddress(redis.address());
        if (redis.password() != null && !redis.password().isBlank()) {
            server.setPassword(redis.password());
        }
        return Redisson.create(config);
    }
}
