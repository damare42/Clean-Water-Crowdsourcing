package server.support;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Hands out client addresses for the API scenario tests, unique within the test JVM.
 *
 * <p>The scenario classes share one cached Spring context, and so one rate limiter, and each test
 * sets the clock back to the same start. An address used by one class must therefore never be
 * used by another, or the login and registration limits it used up would carry over, depending
 * on the order in which the classes run.
 */
public final class TestAddresses {

    private static final AtomicInteger NEXT = new AtomicInteger(1);

    private TestAddresses() {
    }

    /** @return a fresh IPv4 address in 198.51.0.0/16, never handed out before in this JVM */
    public static String next() {
        int n = NEXT.getAndIncrement();
        if (n >= 250 * 256) {
            throw new IllegalStateException("Out of test client addresses");
        }
        return "198.51." + (n / 250) + "." + (1 + n % 250);
    }
}
