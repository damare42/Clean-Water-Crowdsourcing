package server.persistence.jdbc;

import model.BoundingBox;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import server.persistence.ServerBusyException;

import java.sql.SQLException;

/**
 * SQL pieces shared by the report repositories.
 */
final class ReportSql {

    private ReportSql() {
    }

    /**
     * @return the condition for "inside the box" on latitude/longitude columns; parameters
     *         :minLat, :maxLat, :minLon and :maxLon (see {@link #bind})
     */
    static String insideBox(BoundingBox box) {
        return "latitude between :minLat and :maxLat and "
                + (box.crossesAntimeridian()
                ? "(longitude >= :minLon or longitude <= :maxLon)"
                : "longitude between :minLon and :maxLon");
    }

    static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec statement, BoundingBox box) {
        return statement.param("minLat", box.minLatitude()).param("maxLat", box.maxLatitude())
                .param("minLon", box.minLongitude()).param("maxLon", box.maxLongitude());
    }

    /**
     * How long filing a report waits for the report number lock. Filing holds it for a moment;
     * an import holds it for the whole import, and a request should not hold a pool connection
     * waiting for that.
     */
    static final String NUMBER_LOCK_TIMEOUT = "2500ms";
    /** PostgreSQL's lock_not_available (here: lock_timeout expired). */
    private static final String LOCK_NOT_AVAILABLE = "55P03";

    /**
     * Takes a transaction-scoped advisory lock for a new report number, waiting at most
     * {@link #NUMBER_LOCK_TIMEOUT}; the transaction's own lock_timeout is restored afterwards.
     *
     * @throws ServerBusyException if the lock is not free in time (an import is running)
     */
    static void lockNumbers(JdbcClient jdbc, long lock) {
        String previous = jdbc.sql("select current_setting('lock_timeout')").query(String.class).single();
        setLockTimeout(jdbc, NUMBER_LOCK_TIMEOUT);
        try {
            jdbc.sql("select pg_advisory_xact_lock(:lock)").param("lock", lock).query((rs, n) -> 1).list();
        } catch (DataAccessException e) {
            for (Throwable cause = e; cause != null; cause = cause.getCause()) {
                if (cause instanceof SQLException sql && LOCK_NOT_AVAILABLE.equals(sql.getSQLState())) {
                    throw new ServerBusyException();
                }
            }
            throw e;
        }
        setLockTimeout(jdbc, previous);
    }

    private static void setLockTimeout(JdbcClient jdbc, String value) {
        jdbc.sql("select set_config('lock_timeout', :value, true)").param("value", value).query(String.class).single();
    }

    /**
     * The reporter's account id: the not-deleted account with this username key.
     */
    static final String REPORTER_ID =
            "(select id from accounts where username_key = :reporterKey and deleted_at is null)";
}
