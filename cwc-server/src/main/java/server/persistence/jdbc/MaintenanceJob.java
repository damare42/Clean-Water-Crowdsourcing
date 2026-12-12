package server.persistence.jdbc;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import server.config.CwcProperties;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Nightly housekeeping:
 * <ul>
 *     <li>deletes sessions that can no longer be used;</li>
 *     <li>prunes {@code login_failures} (older than a day) and {@code revoked_sessions}
 *         (older than the longest a session can live);</li>
 *     <li>the security log's retention: deletes events older than
 *         {@code cwc.security-log.retention-days} (default 365), in a transaction of its own,
 *         the only place where the append-only log may be deleted from.</li>
 * </ul>
 * Each step runs on its own, so one failing step does not stop the others.
 */
public class MaintenanceJob {

    private static final Logger LOGGER = LoggerFactory.getLogger(MaintenanceJob.class);

    private final JdbcSessionRepository sessions;
    private final JdbcSecurityLogRepository log;
    private final Clock clock;
    private final CwcProperties properties;

    public MaintenanceJob(JdbcSessionRepository sessions, JdbcSecurityLogRepository log, Clock clock,
                          CwcProperties properties) {
        this.sessions = sessions;
        this.log = log;
        this.clock = clock;
        this.properties = properties;
    }

    /**
     * Runs every night at 03:17 server time (cron {@code cwc.maintenance.cron}).
     */
    @Scheduled(cron = "${cwc.maintenance.cron:0 17 3 * * *}")
    public void run() {
        Instant now = clock.instant();
        CwcProperties.Sessions s = properties.getSessions();
        step("expired sessions", () -> sessions.deleteExpired(now, s.getWebIdle(), s.getDesktopIdle()));
        step("old login-failure rows",
                () -> log.pruneLoginFailures(now.minus(JdbcSecurityLogRepository.LOGIN_FAILURE_RETENTION)));
        step("old revocations", () -> sessions.pruneRevocations(now.minus(s.getDesktopAbsolute())));
        retainSecurityLog(now);
    }

    /**
     * Deletes the security log events older than the retention period (and only those).
     *
     * @param now the current time
     * @return how many events were deleted, or -1 if it failed
     */
    public int retainSecurityLog(Instant now) {
        Duration retention = Duration.ofDays(properties.getSecurityLog().getRetentionDays());
        return step("security log events older than " + retention.toDays() + " days",
                () -> log.deleteEventsBefore(now.minus(retention)));
    }

    private static int step(String what, java.util.function.IntSupplier work) {
        try {
            int count = work.getAsInt();
            LOGGER.info("Maintenance: deleted {} {}", count, what);
            return count;
        } catch (RuntimeException e) {
            LOGGER.error("Maintenance: could not delete {}", what, e);
            return -1;
        }
    }
}
