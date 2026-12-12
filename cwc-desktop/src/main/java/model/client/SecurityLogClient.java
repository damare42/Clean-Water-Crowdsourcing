package model.client;

import model.Account;

import java.util.List;
import java.util.Objects;

/**
 * The security log for administrators, newest event first, in pages ("Load older").
 *
 * @see LogEntry
 */
public interface SecurityLogClient {

    /**
     * One page of the log.
     *
     * @param items      the events, newest first
     * @param nextBefore pass this to {@link #newestFirst} for the next (older) page; null if
     *                   there are no older events
     */
    record LogPage(List<LogEntry> items, Long nextBefore) {
        public LogPage {
            items = List.copyOf(Objects.requireNonNull(items, "items"));
        }
    }

    /**
     * @param viewer the signed-in administrator
     * @param before null for the newest events, otherwise the previous page's {@code nextBefore}
     * @return the page
     * @throws model.service.PermissionDeniedException if the viewer may not read the log
     * @throws model.persistence.DataAccessException if the storage or server fails
     */
    LogPage newestFirst(Account viewer, Long before);
}
