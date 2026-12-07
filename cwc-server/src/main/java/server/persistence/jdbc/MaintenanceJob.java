package server.persistence.jdbc;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import server.config.CwcProperties;

import java.time.Clock;
import java.time.Instant;

/**
 * Daily housekeeping: deletes sessions that can no longer be used and prunes
 * {@code login_failures}. (The security log's retention job comes with P4.4.)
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
     * Runs every night at 03:17 server time.
     */
    @Scheduled(cron = "${cwc.maintenance.cron:0 17 3 * * *}")
    public void run() {
        Instant now = clock.instant();
        CwcProperties.Sessions s = properties.getSessions();
        int expired = sessions.deleteExpired(now, s.getWebIdle(), s.getDesktopIdle());
        int pruned = log.pruneLoginFailures(now.minus(JdbcSecurityLogRepository.LOGIN_FAILURE_RETENTION));
        int revocations = sessions.pruneRevocations(now.minus(s.getDesktopAbsolute()));
        LOGGER.info("Maintenance: deleted {} expired sessions, {} old login-failure rows and {} old revocations",
                expired, pruned, revocations);
    }
}
