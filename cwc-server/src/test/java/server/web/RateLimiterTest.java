package server.web;

import org.junit.jupiter.api.Test;
import server.support.InMemoryServerEventLog;
import server.support.SettableClock;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RateLimiterTest {

    private final SettableClock clock = new SettableClock();
    private final InMemoryServerEventLog events =
            new InMemoryServerEventLog(new server.support.InMemoryStorageConfiguration.ResettableSecurityLogRepository());
    private final RateLimiter limiter = new RateLimiter("login", 10, Duration.ofMinutes(1), clock, events);

    @Test
    void tenPerMinuteThenRetryAfterTheRestOfTheMinute() {
        for (int i = 0; i < 10; i++) {
            limiter.acquire("192.0.2.1");
        }
        clock.advance(Duration.ofSeconds(20));
        RateLimitedException e = assertThrows(RateLimitedException.class, () -> limiter.acquire("192.0.2.1"));
        assertEquals(40, e.getRetryAfterSeconds());
        assertEquals(429, e.getStatus().value());
        assertDoesNotThrow(() -> limiter.acquire("192.0.2.2"), "keys are independent");

        clock.advance(Duration.ofSeconds(40));
        for (int i = 0; i < 10; i++) {
            limiter.acquire("192.0.2.1");
        }
        assertThrows(RateLimitedException.class, () -> limiter.acquire("192.0.2.1"));
    }

    @Test
    void onlyTheFirstRefusalOfAnEpisodeIsRecorded() {
        for (int i = 0; i < 10; i++) {
            limiter.acquire("192.0.2.1");
        }
        for (int i = 0; i < 5; i++) {
            assertThrows(RateLimitedException.class, () -> limiter.acquire("192.0.2.1"));
        }
        assertEquals(1, events.all().size());
        assertEquals("login: more than 10 per minute", events.all().get(0).detail());
        clock.advance(Duration.ofMinutes(1));
        limiter.acquire("192.0.2.1");
        for (int i = 0; i < 10; i++) {
            try {
                limiter.acquire("192.0.2.1");
            } catch (RateLimitedException expected) {
                // the 10th of the new minute is refused
            }
        }
        assertEquals(2, events.all().size(), "a new episode is recorded again");
    }

    @Test
    void ipv6AddressesShareTheLimitOfTheirSlash64() {
        assertEquals("2001:db8:1:2::/64", RateLimiter.bucketKey("2001:db8:1:2:0:0:0:1"));
        assertEquals("192.0.2.1", RateLimiter.bucketKey("192.0.2.1"));
        assertEquals("unknown", RateLimiter.bucketKey(null));
        for (int i = 0; i < 10; i++) {
            limiter.acquire("2001:db8:1:2:0:0:0:" + Integer.toHexString(i + 1));
        }
        assertThrows(RateLimitedException.class, () -> limiter.acquire("2001:db8:1:2:ffff:0:0:99"));
        assertDoesNotThrow(() -> limiter.acquire("2001:db8:1:3:0:0:0:1"), "another /64");
    }

    @Test
    void unknownClientsShareOneLimitAndInvalidLimitsAreRejected() {
        RateLimiter one = new RateLimiter("register", 1, Duration.ofHours(1), clock, events);
        one.acquire(null);
        assertEquals(3600, assertThrows(RateLimitedException.class, () -> one.acquire(null)).getRetryAfterSeconds());
        assertThrows(IllegalArgumentException.class, () -> new RateLimiter("x", 0, Duration.ofMinutes(1), clock, events));
    }
}
