package fxapp;

import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Counts sessions, so that an answer from a server that arrives after the session it was
 * asked for has ended (signed out, ended by the server, another server chosen, app closed,
 * or someone signed in again) is dropped instead of acting on the app.
 * <p>
 * Used on the FX thread only.
 */
public final class SessionGeneration {

    private static final Logger LOGGER = Logger.getLogger(SessionGeneration.class.getName());

    private long current;

    /**
     * @return the session now; pass it to {@link #onlyIn} when a request starts
     */
    public long current() {
        return current;
    }

    /**
     * The session ended or a new one began: answers to earlier requests are dropped from now on.
     */
    public void next() {
        current++;
    }

    /**
     * Wraps a callback so that it runs only while the session is still the one given.
     *
     * @param session the session when the request started, from {@link #current()}
     * @param callback what to do with the answer
     * @param <T> the answer type
     * @return the wrapped callback
     */
    public <T> Consumer<T> onlyIn(long session, Consumer<T> callback) {
        return value -> {
            if (session == current) {
                callback.accept(value);
            } else {
                LOGGER.log(Level.FINE, "Dropped an answer that arrived after its session ended");
            }
        };
    }
}
