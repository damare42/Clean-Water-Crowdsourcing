package server.persistence;

import java.util.List;

/**
 * Reads the whole security log (core and server events), newest first, in keyset pages.
 * <p>
 * Implementations must make rows visible in id order: a row may never become visible after
 * a row with a higher id. Then a reader that pages with {@code before} never misses a row
 * below the newest one it has seen, even while events are being written.
 */
public interface SecurityLogReader {

    /**
     * @param before only rows with a lower id ({@link Long#MAX_VALUE} for the newest page)
     * @param limit at most this many rows
     * @return the rows, highest id first
     */
    List<LoggedEvent> newestFirst(long before, int limit);
}
