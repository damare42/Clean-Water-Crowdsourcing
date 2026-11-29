package server.web;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.TimeMeter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import server.persistence.ServerEventLog;
import server.persistence.ServerEventType;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A request limit per key (a client address): at most {@code capacity} requests per
 * {@code period}, refilled in full each period (token buckets, in memory). Going over the
 * limit throws {@link RateLimitedException}, answered with 429 and {@code Retry-After}. The
 * first refused request of an episode is written to the security log ({@code RATE_LIMITED});
 * the rest are not, so a flood cannot flood the log.
 */
public final class RateLimiter {

    private static final Logger LOGGER = LoggerFactory.getLogger(RateLimiter.class);

    private record Entry(Bucket bucket, AtomicBoolean limited) {
    }

    private final String name;
    private final int capacity;
    private final Duration period;
    private final TimeMeter time;
    private final ServerEventLog events;
    private final Cache<String, Entry> entries;

    /**
     * @param name what is limited, for the log (e.g. "login")
     * @param capacity requests allowed per period, at least 1
     * @param period the period
     * @param clock the time source (a fake clock in tests)
     * @param events where the first refusal of an episode is recorded
     */
    public RateLimiter(String name, int capacity, Duration period, Clock clock, ServerEventLog events) {
        if (capacity < 1 || period.isZero() || period.isNegative()) {
            throw new IllegalArgumentException("Invalid rate limit for " + name + ": " + capacity + " per " + period);
        }
        this.name = Objects.requireNonNull(name, "name");
        this.capacity = capacity;
        this.period = period;
        this.time = new ClockTimeMeter(clock);
        this.events = Objects.requireNonNull(events, "events");
        this.entries = Caffeine.newBuilder()
                .expireAfterAccess(period.multipliedBy(2))
                .maximumSize(100_000)
                .build();
    }

    /**
     * Counts one request for the key.
     *
     * @param key the client address, or null if unknown (all unknown clients share one limit)
     * @throws RateLimitedException if the key is over the limit
     */
    public void acquire(String key) {
        String k = bucketKey(key);
        Entry entry = entries.get(k, unused -> new Entry(newBucket(), new AtomicBoolean()));
        ConsumptionProbe probe = entry.bucket().tryConsumeAndReturnRemaining(1);
        if (probe.isConsumed()) {
            entry.limited().set(false);
            return;
        }
        long seconds = Math.max(1, (probe.getNanosToWaitForRefill() + 999_999_999L) / 1_000_000_000L);
        if (entry.limited().compareAndSet(false, true)) {
            LOGGER.warn("Rate limit {} reached by {}", name, k);
            try {
                events.record(ServerEventType.RATE_LIMITED, "", "",
                        name + ": more than " + capacity + " per " + describe(period));
            } catch (RuntimeException e) {
                LOGGER.error("Could not record a rate-limit event", e);
            }
        }
        throw new RateLimitedException(seconds);
    }

    /**
     * @param ip a normalized client address, or null
     * @return the limit's key: IPv4 addresses as they are, IPv6 addresses by their /64
     *         prefix (one subscriber usually gets a whole /64, so single addresses would be
     *         free to rotate)
     */
    static String bucketKey(String ip) {
        if (ip == null) {
            return "unknown";
        }
        if (ip.indexOf(':') < 0) {
            return ip;
        }
        String[] groups = ip.split(":", -1);
        if (groups.length != 8) {
            return ip;
        }
        return String.join(":", groups[0], groups[1], groups[2], groups[3]) + "::/64";
    }

    private Bucket newBucket() {
        return Bucket.builder()
                .addLimit(limit -> limit.capacity(capacity).refillIntervally(capacity, period))
                .withCustomTimePrecision(time)
                .build();
    }

    private static String describe(Duration d) {
        if (d.toHours() > 0 && d.toMinutesPart() == 0 && d.toSecondsPart() == 0) {
            return d.toHours() == 1 ? "hour" : d.toHours() + " hours";
        }
        if (d.toMinutes() > 0 && d.toSecondsPart() == 0) {
            return d.toMinutes() == 1 ? "minute" : d.toMinutes() + " minutes";
        }
        return d.toSeconds() + " seconds";
    }

    /** Bucket4j time from a {@link Clock}, so tests can move time. */
    private record ClockTimeMeter(Clock clock) implements TimeMeter {
        @Override
        public long currentTimeNanos() {
            Instant now = clock.instant();
            return now.getEpochSecond() * 1_000_000_000L + now.getNano();
        }

        @Override
        public boolean isWallClockBased() {
            return true;
        }
    }
}
