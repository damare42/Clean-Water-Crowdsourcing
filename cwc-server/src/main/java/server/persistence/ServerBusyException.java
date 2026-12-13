package server.persistence;

/**
 * The database could not take a lock in time: something long (an {@code import-sqlite} run)
 * holds it. Nothing was written; the client is asked to try again shortly (503 with
 * {@code Retry-After}). Carries no stack trace: this is an expected, passing state.
 */
public final class ServerBusyException extends RuntimeException {

    /** The message for clients. */
    public static final String MSG_BUSY = "The server is busy. Please try again shortly.";
    /** Seconds a client is asked to wait. */
    public static final long RETRY_AFTER_SECONDS = 5;

    public ServerBusyException() {
        super(MSG_BUSY, null, false, false);
    }
}
