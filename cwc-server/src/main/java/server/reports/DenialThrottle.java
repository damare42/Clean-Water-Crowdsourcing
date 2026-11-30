package server.reports;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import model.Permission;
import model.service.AccessControl;
import model.service.PermissionDeniedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import server.auth.CurrentSession;
import server.persistence.ServerEventLog;
import server.persistence.ServerEventType;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Permission checks whose denials are audited without letting one account fill the security
 * log. Every denied request is refused (403). The first denial of a permission for an
 * account within {@link #window} is recorded as usual ({@code PERMISSION_DENIED}, through
 * the core {@link AccessControl}). Further denials of the same permission for that account
 * in the window are refused without a row each: the first of them adds one
 * {@code RATE_LIMITED} row saying they are not recorded. So a loop of forbidden requests
 * costs at most two rows per account, permission and window.
 */
public final class DenialThrottle {

    private static final Logger LOGGER = LoggerFactory.getLogger(DenialThrottle.class);

    private static final class Window {
        Instant start;
        boolean recorded;
        boolean suppressionNoted;

        Window(Instant start) {
            this.start = start;
        }
    }

    private final AccessControl access;
    private final ServerEventLog events;
    private final Clock clock;
    private final Duration window;
    private final Cache<String, Window> windows;

    /**
     * @param access the core permission check that records denials
     * @param events where suppressed denials are noted
     * @param clock the time source
     * @param window how long further denials of a permission for an account are not recorded
     */
    public DenialThrottle(AccessControl access, ServerEventLog events, Clock clock, Duration window) {
        this.access = Objects.requireNonNull(access, "access");
        this.events = Objects.requireNonNull(events, "events");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.window = Objects.requireNonNull(window, "window");
        this.windows = Caffeine.newBuilder().expireAfterAccess(window.multipliedBy(2)).maximumSize(100_000).build();
    }

    /**
     * @param session the signed-in session
     * @param permission what the request needs
     * @throws PermissionDeniedException if the account type lacks the permission
     */
    public void require(CurrentSession session, Permission permission) {
        if (session.account().hasPermission(permission)) {
            return;
        }
        Instant now = clock.instant();
        Window w = windows.get(session.accountId() + "|" + permission.name(), key -> new Window(now));
        boolean record;
        boolean note = false;
        synchronized (w) {
            if (!now.isBefore(w.start.plus(window)) || now.isBefore(w.start)) {
                w.start = now;
                w.recorded = false;
                w.suppressionNoted = false;
            }
            record = !w.recorded;
            w.recorded = true;
            if (!record && !w.suppressionNoted) {
                w.suppressionNoted = true;
                note = true;
            }
        }
        if (record) {
            access.require(session.account(), permission);   // records the denial and throws
        }
        if (note) {
            try {
                events.record(ServerEventType.RATE_LIMITED, session.account().getId(), "",
                        "further " + permission.name() + " denials of this account in the next "
                                + window.toMinutes() + " min are not recorded");
            } catch (RuntimeException e) {
                LOGGER.error("Could not record the suppression of permission denials", e);
            }
        }
        throw new PermissionDeniedException(permission, session.account().getType());
    }
}
