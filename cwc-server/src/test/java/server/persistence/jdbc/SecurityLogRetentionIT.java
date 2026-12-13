package server.persistence.jdbc;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import server.config.CwcProperties;
import server.support.TestDatabase;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The security log's retention: the nightly job deletes the events older than the configured
 * number of days, and only those; nothing else may delete from the log, and the job's
 * permission does not outlive its own transaction (checked on one shared connection, as a
 * pool would reuse it). Runs as the runtime role (in split-role mode), like the server.
 */
class SecurityLogRetentionIT {

    private static final Instant NOW = Instant.parse("2026-06-01T03:17:00Z");

    private SingleConnectionDataSource connection;
    private JdbcClient db;
    private JdbcSecurityLogRepository log;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        connection = new SingleConnectionDataSource(TestDatabase.runtimeUrl(), true);
        connection.setDriverClassName("org.postgresql.Driver");
        db = JdbcClient.create(connection);
        TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(connection));
        log = new JdbcSecurityLogRepository(db, tx, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @AfterEach
    void tearDown() {
        connection.destroy();
    }

    private void event(String detail, Duration age) {
        db.sql("insert into security_log (occurred_at, event_type, detail) values (:at, 'LOGIN_SUCCESS', :detail)")
                .param("at", Timestamp.from(NOW.minus(age)))
                .param("detail", detail)
                .update();
    }

    private List<String> remaining() {
        return db.sql("select detail from security_log order by id").query(String.class).list();
    }

    private MaintenanceJob job(int retentionDays) {
        CwcProperties properties = new CwcProperties();
        properties.getSecurityLog().setRetentionDays(retentionDays);
        return new MaintenanceJob(new JdbcSessionRepository(db), log, Clock.fixed(NOW, ZoneOffset.UTC), properties);
    }

    @Test
    void theJobDeletesOnlyEventsOlderThanTheRetentionPeriod() {
        event("two years", Duration.ofDays(730));
        event("just over a year", Duration.ofDays(365).plusMinutes(1));
        event("just under a year", Duration.ofDays(365).minusMinutes(1));
        event("today", Duration.ofHours(1));

        assertEquals(2, job(365).retainSecurityLog(NOW));
        assertEquals(List.of("just under a year", "today"), remaining());

        assertEquals(1, job(30).retainSecurityLog(NOW));
        assertEquals(List.of("today"), remaining());
        assertEquals(0, job(30).retainSecurityLog(NOW), "nothing left to delete");
    }

    @Test
    void theNightlyRunIncludesTheRetention() {
        event("old", Duration.ofDays(400));
        event("new", Duration.ofDays(10));
        job(365).run();
        assertEquals(List.of("new"), remaining());
    }

    @Test
    void nothingButTheJobMayDeleteAndItsPermissionEndsWithItsTransaction() {
        event("old", Duration.ofDays(400));
        event("older", Duration.ofDays(500));

        assertThrows(DataAccessException.class, () -> db.sql("delete from security_log").update());
        assertThrows(DataAccessException.class, () -> db.sql("truncate security_log").update());
        assertEquals(2, remaining().size());

        assertEquals(2, log.deleteEventsBefore(NOW.minus(Duration.ofDays(365))));

        // The same connection, after the job: deleting is refused again.
        event("after the job", Duration.ofDays(400));
        assertEquals("", db.sql("select coalesce(current_setting('cwc.retention_job', true), '')")
                .query(String.class).single());
        assertThrows(DataAccessException.class, () -> db.sql("delete from security_log").update());
        assertThrows(DataAccessException.class, () -> db.sql("update security_log set detail = 'x'").update());
        assertEquals(List.of("after the job"), remaining());
    }

    @Test
    void theRetentionPeriodIsAtLeastThirtyDays() {
        CwcProperties properties = new CwcProperties();
        assertEquals(365, properties.getSecurityLog().getRetentionDays());
        assertThrows(IllegalArgumentException.class, () -> properties.getSecurityLog().setRetentionDays(29));
        properties.getSecurityLog().setRetentionDays(30);
    }

    @Test
    void theDatabaseNeverDeletesEventsYoungerThanThirtyDaysWhateverTheCutoff() {
        Instant now = Instant.now();
        insertAt("40 days", now.minus(Duration.ofDays(40)));
        insertAt("29 days", now.minus(Duration.ofDays(29)));
        insertAt("an hour", now.minus(Duration.ofHours(1)));

        assertEquals(1, log.deleteEventsBefore(now.minus(Duration.ofDays(5))), "clamped to 30 days: only 40 days");
        assertEquals(0, log.deleteEventsBefore(now.plus(Duration.ofDays(3650))), "a future cutoff too");
        assertEquals(List.of("29 days", "an hour"), remaining());
        assertEquals(30, JdbcSecurityLogRepository.MIN_RETENTION.toDays());
        assertThrows(DataAccessException.class, () -> db.sql("select security_log_retain(null)").query(Long.class)
                .single());
    }

    private void insertAt(String detail, Instant at) {
        db.sql("insert into security_log (occurred_at, event_type, detail) values (:at, 'LOGIN_SUCCESS', :detail)")
                .param("at", Timestamp.from(at))
                .param("detail", detail)
                .update();
    }
}
