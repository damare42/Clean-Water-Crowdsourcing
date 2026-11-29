package server.web;

import org.springframework.http.HttpStatus;

/**
 * A client went over a request limit: answered with 429 and {@code Retry-After}.
 */
public final class RateLimitedException extends ApiException {

    private final long retryAfterSeconds;

    /**
     * @param retryAfterSeconds whole seconds until the next request is allowed, at least 1
     */
    public RateLimitedException(long retryAfterSeconds) {
        super(HttpStatus.TOO_MANY_REQUESTS, "Too many requests. Please try again in "
                + Math.max(1, retryAfterSeconds) + (retryAfterSeconds <= 1 ? " second." : " seconds."));
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
