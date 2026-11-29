package server.context;

/**
 * The client address of the HTTP request being handled on this thread, so the security log
 * can record it without passing it through the core services. Set by
 * {@code server.web.ClientAddressFilter}; empty outside a request (e.g. the
 * {@code create-admin} command).
 */
public final class CurrentRequest {

    private static final ThreadLocal<String> CLIENT_IP = new ThreadLocal<>();

    private CurrentRequest() {
    }

    /**
     * @return the client IP address (an IPv4 or IPv6 literal), or null outside a request
     */
    public static String clientIp() {
        return CLIENT_IP.get();
    }

    /**
     * Sets the client address for the current thread.
     *
     * @param ip an IP literal, or null to clear it
     * @return the previous value, to restore with {@link #restore}
     */
    public static String enter(String ip) {
        String previous = CLIENT_IP.get();
        if (ip == null) {
            CLIENT_IP.remove();
        } else {
            CLIENT_IP.set(ip);
        }
        return previous;
    }

    /**
     * Restores the value returned by {@link #enter}.
     *
     * @param previous the earlier value, or null
     */
    public static void restore(String previous) {
        enter(previous);
    }
}
