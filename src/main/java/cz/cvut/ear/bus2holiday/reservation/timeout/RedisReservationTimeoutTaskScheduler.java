package cz.cvut.ear.bus2holiday.reservation.timeout;

import org.redisson.api.RScoredSortedSet;
import org.redisson.api.RScript;
import org.redisson.api.RTopic;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.redisson.client.protocol.ScoredEntry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@Component
@ConditionalOnProperty(
        prefix = "app.reservation-timeout",
        name = "enabled",
        havingValue = "true")
/**
 * Distributed deadline queue that cancels reservations left unpaid.
 *
 * <p>An unpaid reservation holds a seat, so the deadline must fire even if the backend replica that
 * created it has since been replaced. A JVM timer cannot survive that, and a database poll across
 * replicas would either duplicate work or need a lock — so the queue lives in Redis and every
 * replica is an equal worker competing for the same tasks.
 *
 * <h2>Design</h2>
 *
 * Two sorted sets hold the state. {@code scheduled} is keyed by the reservation's expiry, and
 * {@code processing} by a lease deadline. All three transitions run as Lua scripts, because Redis
 * executes a script atomically and that is what makes the queue safe with several workers:
 *
 * <ul>
 *   <li><b>schedule</b> — adds the task only if it is in neither set, then publishes a wake-up.
 *       Idempotent, so a retried booking cannot enqueue the same reservation twice.
 *   <li><b>claim</b> — first moves tasks whose lease has expired from {@code processing} back to
 *       {@code scheduled}, then pops one due task into {@code processing} with a fresh lease. Since
 *       this is one atomic script, two replicas cannot claim the same reservation.
 *   <li><b>retry</b> — returns a failed task to {@code scheduled} with a new deadline.
 * </ul>
 *
 * <p>The lease is what makes a worker crash recoverable: a task claimed by a replica that dies is
 * not lost, it simply becomes claimable again once its lease expires.
 *
 * <p>Workers are woken by a Redis pub/sub topic rather than polling, with a local timer for the
 * next known deadline and a periodic {@link #recoverMissedWakeup()} sweep as a backstop for a
 * notification lost while a replica was restarting.
 *
 * <p>Patterns: <b>Strategy</b> — this is one implementation of
 * {@link ReservationTimeoutTaskScheduler}; {@link DisabledReservationTimeoutTaskScheduler} is the
 * no-op alternative selected when the feature is switched off, so a deployment without Redis
 * degrades instead of failing to start.
 */
public class RedisReservationTimeoutTaskScheduler
        implements ReservationTimeoutTaskScheduler, SmartLifecycle {

    private static final Logger LOG =
            LoggerFactory.getLogger(RedisReservationTimeoutTaskScheduler.class);
    private static final String SCHEDULE_SCRIPT =
            """
            if redis.call('ZSCORE', KEYS[1], ARGV[2]) or redis.call('ZSCORE', KEYS[2], ARGV[2]) then
                return 0
            end
            redis.call('ZADD', KEYS[1], ARGV[1], ARGV[2])
            redis.call('PUBLISH', KEYS[3], ARGV[1])
            return 1
            """;
    private static final String CLAIM_SCRIPT =
            """
            local expired = redis.call('ZRANGEBYSCORE', KEYS[2], '-inf', ARGV[1], 'LIMIT', 0, 100)
            for _, member in ipairs(expired) do
                if redis.call('ZREM', KEYS[2], member) == 1 then
                    redis.call('ZADD', KEYS[1], ARGV[1], member)
                end
            end
            local due = redis.call('ZRANGEBYSCORE', KEYS[1], '-inf', ARGV[1], 'LIMIT', 0, 1)
            if #due == 0 then
                return nil
            end
            local member = due[1]
            if redis.call('ZREM', KEYS[1], member) == 1 then
                redis.call('ZADD', KEYS[2], ARGV[2], member)
                return member
            end
            return nil
            """;
    private static final String RETRY_SCRIPT =
            """
            redis.call('ZREM', KEYS[2], ARGV[1])
            redis.call('ZADD', KEYS[1], ARGV[2], ARGV[1])
            redis.call('PUBLISH', KEYS[3], ARGV[2])
            return 1
            """;

    private final ReservationTimeoutProperties properties;
    private final ReservationTimeoutService timeoutService;
    private final RScoredSortedSet<String> scheduledTasks;
    private final RScoredSortedSet<String> processingTasks;
    private final RTopic wakeupTopic;
    private final RScript script;
    private final ScheduledExecutorService executor;
    private final Object wakeupMonitor = new Object();
    private final AtomicReference<String> redisFailure = new AtomicReference<>();
    private final AtomicReference<WorkerFailure> workerFailure = new AtomicReference<>();

    private volatile boolean running;
    private int topicListenerId = -1;
    private ScheduledFuture<?> localWakeup;
    private long localWakeupAt = Long.MAX_VALUE;

    public RedisReservationTimeoutTaskScheduler(
            RedissonClient reservationTimeoutRedissonClient,
            ReservationTimeoutProperties properties,
            ReservationTimeoutService timeoutService) {
        this.properties = validated(properties);
        this.timeoutService = timeoutService;
        this.scheduledTasks =
                reservationTimeoutRedissonClient.getScoredSortedSet(
                        properties.scheduledQueueKey(), StringCodec.INSTANCE);
        this.processingTasks =
                reservationTimeoutRedissonClient.getScoredSortedSet(
                        properties.processingQueueKey(), StringCodec.INSTANCE);
        this.wakeupTopic =
                reservationTimeoutRedissonClient.getTopic(
                        properties.wakeupTopic(), StringCodec.INSTANCE);
        this.script = reservationTimeoutRedissonClient.getScript(StringCodec.INSTANCE);
        this.executor =
                Executors.newSingleThreadScheduledExecutor(
                        task -> {
                            Thread thread = new Thread(task, "reservation-timeout-worker");
                            thread.setDaemon(true);
                            return thread;
                        });
    }

    /**
     * Enqueues a reservation for cancellation at {@code expiresAt}.
     *
     * <p>Silent when the reservation is already queued: the script checks both sets first, so
     * calling this again after a retried booking neither duplicates the task nor moves its
     * deadline. Only a genuine insert is logged.
     *
     * @throws IllegalArgumentException if the reservation ID is not positive or the expiry is null
     */
    @Override
    public void schedule(Long reservationId, OffsetDateTime expiresAt) {
        if (reservationId == null || reservationId <= 0 || expiresAt == null) {
            throw new IllegalArgumentException("A positive reservation ID and expiry are required");
        }

        long deadline = expiresAt.toInstant().toEpochMilli();
        try {
            Long added =
                    script.eval(
                            RScript.Mode.READ_WRITE,
                            SCHEDULE_SCRIPT,
                            RScript.ReturnType.INTEGER,
                            List.of(
                                    properties.scheduledQueueKey(),
                                    properties.processingQueueKey(),
                                    properties.wakeupTopic()),
                            Long.toString(deadline),
                            reservationId.toString());
            redisFailure.set(null);
            scheduleLocalWakeup(deadline);

            if (Long.valueOf(1L).equals(added)) {
                LOG.atInfo()
                        .addKeyValue("event.action", "reservation_timeout_scheduled")
                        .addKeyValue("reservation.id", reservationId)
                        .addKeyValue("reservation.timeout_at", expiresAt)
                        .log("Scheduled reservation timeout task");
            }
        } catch (RuntimeException exception) {
            redisFailure.set(exception.getClass().getSimpleName());
            throw exception;
        }
    }

    @Override
    public void start() {
        if (running) {
            return;
        }
        running = true;
        try {
            topicListenerId =
                    wakeupTopic.addListener(
                            String.class,
                            (channel, deadline) -> onDistributedWakeup(deadline));
            requestQueueRefresh();
        } catch (RuntimeException exception) {
            running = false;
            redisFailure.set(exception.getClass().getSimpleName());
            throw exception;
        }
    }

    @Override
    public void stop() {
        running = false;
        if (topicListenerId >= 0) {
            try {
                wakeupTopic.removeListener(topicListenerId);
            } catch (RuntimeException exception) {
                LOG.warn("Could not remove reservation timeout wake-up listener", exception);
            }
        }
        synchronized (wakeupMonitor) {
            if (localWakeup != null) {
                localWakeup.cancel(true);
            }
        }
        executor.shutdownNow();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 100;
    }

    /**
     * Periodic backstop for the pub/sub wake-up.
     *
     * <p>Redis pub/sub does not retain messages, so a notification published while this replica was
     * restarting or briefly disconnected is gone. Without this sweep such a task would wait for the
     * next unrelated wake-up; with it, the worst case is one interval of delay.
     */
    @Scheduled(fixedDelayString = "${app.reservation-timeout.recovery-interval:30s}")
    public void recoverMissedWakeup() {
        requestQueueRefresh();
    }

    Health health() {
        if (!running) {
            return Health.down().withDetail("enabled", true).withDetail("running", false).build();
        }
        try {
            String pong =
                    script.eval(
                            RScript.Mode.READ_ONLY,
                            "return redis.call('PING')",
                            RScript.ReturnType.STATUS,
                            List.of());
            if (!"PONG".equals(pong)) {
                return Health.down()
                        .withDetail("enabled", true)
                        .withDetail("redis", String.valueOf(pong))
                        .build();
            }
        } catch (RuntimeException exception) {
            return Health.down()
                    .withDetail("enabled", true)
                    .withDetail("error", exception.getClass().getSimpleName())
                    .build();
        }

        String redisError = redisFailure.get();
        if (redisError != null) {
            return Health.down()
                    .withDetail("enabled", true)
                    .withDetail("error", redisError)
                    .build();
        }
        WorkerFailure processingError = workerFailure.get();
        if (processingError != null) {
            return Health.down()
                    .withDetail("enabled", true)
                    .withDetail("task", processingError.member())
                    .withDetail("error", processingError.error())
                    .build();
        }
        return Health.up().withDetail("enabled", true).withDetail("running", true).build();
    }

    private void onDistributedWakeup(String value) {
        try {
            scheduleLocalWakeup(Long.parseLong(value));
        } catch (NumberFormatException exception) {
            workerFailure.set(new WorkerFailure(value, exception.getClass().getSimpleName()));
            LOG.warn("Ignored malformed reservation timeout wake-up: {}", value);
        }
    }

    private void requestQueueRefresh() {
        if (!running || executor.isShutdown()) {
            return;
        }
        executor.execute(this::refreshLocalWakeup);
    }

    private void refreshLocalWakeup() {
        try {
            Long next = nextWakeupAt();
            if (next != null) {
                scheduleLocalWakeup(next);
            }
            redisFailure.set(null);
        } catch (RuntimeException exception) {
            redisFailure.set(exception.getClass().getSimpleName());
            LOG.error("Could not refresh reservation timeout queue", exception);
            scheduleLocalWakeup(
                    System.currentTimeMillis() + properties.retryDelay().toMillis());
        }
    }

    private Long nextWakeupAt() {
        ScoredEntry<String> scheduled = scheduledTasks.firstEntry();
        ScoredEntry<String> processing = processingTasks.firstEntry();
        if (scheduled == null) {
            return processing == null ? null : processing.getScore().longValue();
        }
        if (processing == null) {
            return scheduled.getScore().longValue();
        }
        return Math.min(
                scheduled.getScore().longValue(), processing.getScore().longValue());
    }

    private void scheduleLocalWakeup(long deadline) {
        synchronized (wakeupMonitor) {
            if (!running || executor.isShutdown()) {
                return;
            }
            if (localWakeup != null
                    && !localWakeup.isDone()
                    && localWakeupAt <= deadline) {
                return;
            }
            if (localWakeup != null) {
                localWakeup.cancel(false);
            }

            localWakeupAt = deadline;
            long delay = Math.max(0L, deadline - System.currentTimeMillis());
            localWakeup = executor.schedule(this::drainAndReschedule, delay, TimeUnit.MILLISECONDS);
        }
    }

    private void drainAndReschedule() {
        synchronized (wakeupMonitor) {
            localWakeup = null;
            localWakeupAt = Long.MAX_VALUE;
        }

        while (running) {
            String member;
            try {
                member = claimDueTask();
            } catch (RuntimeException exception) {
                redisFailure.set(exception.getClass().getSimpleName());
                LOG.error("Could not claim a reservation timeout task", exception);
                scheduleLocalWakeup(
                        System.currentTimeMillis() + properties.retryDelay().toMillis());
                return;
            }
            if (member == null) {
                break;
            }
            process(member);
        }
        refreshLocalWakeup();
    }

    private String claimDueTask() {
        long now = System.currentTimeMillis();
        long leaseDeadline = now + properties.processingLease().toMillis();
        return script.eval(
                RScript.Mode.READ_WRITE,
                CLAIM_SCRIPT,
                RScript.ReturnType.VALUE,
                List.of(properties.scheduledQueueKey(), properties.processingQueueKey()),
                Long.toString(now),
                Long.toString(leaseDeadline));
    }

    private void process(String member) {
        Long reservationId;
        try {
            reservationId = Long.valueOf(member);
        } catch (NumberFormatException exception) {
            processingTasks.remove(member);
            workerFailure.set(new WorkerFailure(member, exception.getClass().getSimpleName()));
            LOG.error("Discarded malformed reservation timeout task: {}", member);
            return;
        }

        try {
            ReservationTimeoutService.Result result =
                    timeoutService.expireIfPending(reservationId);
            processingTasks.remove(member);
            workerFailure.updateAndGet(
                    failure -> failure != null && failure.member().equals(member) ? null : failure);
            logResult(reservationId, result);
        } catch (RuntimeException exception) {
            workerFailure.set(new WorkerFailure(member, exception.getClass().getSimpleName()));
            requeue(member);
            LOG.atError()
                    .addKeyValue("event.action", "reservation_timeout_failed")
                    .addKeyValue("reservation.id", reservationId)
                    .setCause(exception)
                    .log("Reservation timeout task will be retried");
        }
    }

    private void requeue(String member) {
        long retryAt = System.currentTimeMillis() + properties.retryDelay().toMillis();
        script.eval(
                RScript.Mode.READ_WRITE,
                RETRY_SCRIPT,
                RScript.ReturnType.INTEGER,
                List.of(
                        properties.scheduledQueueKey(),
                        properties.processingQueueKey(),
                        properties.wakeupTopic()),
                member,
                Long.toString(retryAt));
    }

    private void logResult(Long reservationId, ReservationTimeoutService.Result result) {
        if (result == ReservationTimeoutService.Result.TIMED_OUT) {
            LOG.atInfo()
                    .addKeyValue("event.action", "reservation_timed_out")
                    .addKeyValue("reservation.id", reservationId)
                    .log("Reservation payment window elapsed");
            return;
        }
        LOG.atDebug()
                .addKeyValue("event.action", "reservation_timeout_noop")
                .addKeyValue("reservation.id", reservationId)
                .addKeyValue("result", result)
                .log("Reservation timeout task was already resolved");
    }

    private ReservationTimeoutProperties validated(ReservationTimeoutProperties candidate) {
        requireText(candidate.scheduledQueueKey(), "scheduled queue key");
        requireText(candidate.processingQueueKey(), "processing queue key");
        requireText(candidate.wakeupTopic(), "wake-up topic");
        requirePositive(candidate.processingLease(), "processing lease");
        requirePositive(candidate.retryDelay(), "retry delay");
        requirePositive(candidate.recoveryInterval(), "recovery interval");
        requirePositive(candidate.reconciliationInterval(), "reconciliation interval");
        return candidate;
    }

    private void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Reservation timeout " + name + " is required");
        }
    }

    private void requirePositive(Duration value, String name) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalStateException("Reservation timeout " + name + " must be positive");
        }
    }

    private record WorkerFailure(String member, String error) {}
}
