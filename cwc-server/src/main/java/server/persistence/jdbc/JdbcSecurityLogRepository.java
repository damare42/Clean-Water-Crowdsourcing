package server.persistence.jdbc;

import model.Validation;
import model.persistence.DataAccessException;
import model.persistence.SecurityLogRepository;
import model.security.SecurityEvent;
import model.security.SecurityEventType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import server.context.CurrentRequest;
import server.persistence.LoggedEvent;
import server.persistence.SecurityLogReader;
import server.persistence.ServerEventLog;
import server.persistence.ServerEventType;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The security log in PostgreSQL ({@code security_log}, append-only by trigger), for the
 * core's events and the server's own ({@link ServerEventType}). Every event records the
 * client address of the current request, if any, and links actor and subject to their
 * accounts when they name one.
 * <p>
 * Failed logins are also written to {@code login_failures} in the same transaction, and
 * {@link #countAfter} answers {@link SecurityEventType#LOGIN_FAILURE} from there. That table
 * only keeps the last day ({@link #pruneLoginFailures}); the lockout policy only looks back
 * a few minutes, so its counts are the same as from the full log.
 */
public final class JdbcSecurityLogRepository implements SecurityLogRepository, ServerEventLog, SecurityLogReader {

    /** How long {@code login_failures} rows are kept; far longer than any lockout window. */
    public static final java.time.Duration LOGIN_FAILURE_RETENTION = java.time.Duration.ofDays(1);

    /**
     * Events younger than this are never deleted: {@code security_log_retain} (V5) clamps its
     * cutoff to it, whoever calls it.
     */
    public static final java.time.Duration MIN_RETENTION = java.time.Duration.ofDays(30);

    /** Makes rows commit in id order (see {@link #insertRow}). */
    private static final long ORDER_LOCK = 0x4357_4353_4543_4c47L;

    private static final List<String> CORE_TYPES =
            Arrays.stream(SecurityEventType.values()).map(Enum::name).toList();

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    /** Always a transaction of its own: the retention switch never leaks into a caller's. */
    private final TransactionTemplate ownTx;
    private final Clock clock;

    public JdbcSecurityLogRepository(JdbcClient jdbc, TransactionTemplate tx, Clock clock) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.tx = Objects.requireNonNull(tx, "tx");
        this.ownTx = new TransactionTemplate(Objects.requireNonNull(tx.getTransactionManager(), "transaction manager"));
        this.ownTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public SecurityEvent append(Instant occurredAt, SecurityEventType type, String actor, String subject,
                                String detail) {
        // Cleans the text exactly like every other implementation (sequence filled in below).
        SecurityEvent cleaned = new SecurityEvent(1, occurredAt, type, actor, subject, detail);
        Long id = tx.execute(status -> {
            long newId = insert(cleaned.occurredAt(), type.name(), cleaned.actor(), cleaned.subject(),
                    cleaned.detail());
            if (type == SecurityEventType.LOGIN_FAILURE) {
                jdbc.sql("insert into login_failures (username_key, occurred_at) values (:key, :at)")
                        .param("key", cleaned.subject())
                        .param("at", Timestamps.of(cleaned.occurredAt()))
                        .update();
            }
            return newId;
        });
        if (id == null) {
            throw new DataAccessException("Could not write the security event");
        }
        return new SecurityEvent(id, cleaned.occurredAt(), type, cleaned.actor(), cleaned.subject(),
                cleaned.detail());
    }

    @Override
    public void record(ServerEventType type, String actor, String subject, String detail) {
        Objects.requireNonNull(type, "type");
        insert(clock.instant().truncatedTo(ChronoUnit.MILLIS), type.name(), SecurityEvent.clean(actor),
                SecurityEvent.clean(subject), SecurityEvent.clean(detail));
    }

    @Override
    public void recordByTool(ServerEventType type, String tool, String subject, String detail) {
        Objects.requireNonNull(type, "type");
        insertRow(clock.instant().truncatedTo(ChronoUnit.MILLIS), type.name(), null, SecurityEvent.clean(tool), false,
                null, SecurityEvent.clean(subject), false, SecurityEvent.clean(detail));
    }

    @Override
    public void record(SecurityEventType type, Party actor, Party subject, String detail) {
        Objects.requireNonNull(type, "type");
        insertFor(type.name(), actor, subject, detail);
    }

    @Override
    public void record(ServerEventType type, Party actor, Party subject, String detail) {
        Objects.requireNonNull(type, "type");
        insertFor(type.name(), actor, subject, detail);
    }

    private void insertFor(String type, Party actor, Party subject, String detail) {
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(subject, "subject");
        insertRow(clock.instant().truncatedTo(ChronoUnit.MILLIS), type, actor.id(), SecurityEvent.clean(actor.name()),
                true, subject.id(), SecurityEvent.clean(subject.name()), true, SecurityEvent.clean(detail));
    }

    /** Links actor and subject to the account that has (or last had) their username. */
    private long insert(Instant at, String type, String actor, String subject, String detail) {
        return insertRow(at, type, null, actor, true, null, subject, true, detail);
    }

    /**
     * Appends one row. The transaction-scoped advisory lock makes rows commit in id order (it
     * is held until the surrounding transaction, or this statement alone, commits), so a
     * reader paging with {@code before} never misses a row that commits late
     * ({@link SecurityLogReader}). Ids given are used as they are; null ones are looked up by
     * the username key if {@code linkActor} / {@code linkSubject} say so.
     */
    private long insertRow(Instant at, String type, UUID actorId, String actor, boolean linkActor, UUID subjectId,
                           String subject, boolean linkSubject, String detail) {
        return jdbc.sql("""
                        insert into security_log (occurred_at, event_type, actor_id, actor_name, subject_id,
                                                  subject_name, ip, detail)
                        select :at, :type,
                               coalesce(cast(:actorId as uuid),
                                        (select id from accounts where username_key = :actorKey
                                         order by deleted_at desc nulls first limit 1)),
                               :actor,
                               coalesce(cast(:subjectId as uuid),
                                        (select id from accounts where username_key = :subjectKey
                                         order by deleted_at desc nulls first limit 1)),
                               :subject, cast(:ip as inet), :detail
                        from (select pg_advisory_xact_lock(:lock)) as ordered
                        returning id""")
                .param("lock", ORDER_LOCK)
                .param("at", Timestamps.of(at))
                .param("type", type)
                .param("actorId", actorId)
                .param("actorKey", linkActor ? Validation.idKey(actor) : null)
                .param("actor", actor)
                .param("subjectId", subjectId)
                .param("subjectKey", linkSubject ? Validation.idKey(subject) : null)
                .param("subject", subject)
                .param("ip", CurrentRequest.clientIp())
                .param("detail", detail)
                .query(Long.class).single();
    }

    @Override
    public List<LoggedEvent> newestFirst(long before, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("Limit must be positive: " + limit);
        }
        return List.copyOf(jdbc.sql("""
                        select id, occurred_at, event_type, actor_id, actor_name, subject_id, subject_name,
                               host(ip) as ip, detail
                        from security_log where id < :before
                        order by id desc limit :limit""")
                .param("before", before)
                .param("limit", limit)
                .query((rs, n) -> new LoggedEvent(rs.getLong("id"), Timestamps.read(rs, "occurred_at"),
                        rs.getString("event_type"), rs.getObject("actor_id", UUID.class), rs.getString("actor_name"),
                        rs.getObject("subject_id", UUID.class), rs.getString("subject_name"), rs.getString("ip"),
                        rs.getString("detail")))
                .list());
    }

    @Override
    public List<SecurityEvent> findNewestFirst(int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("Limit must be positive: " + limit);
        }
        return List.copyOf(jdbc.sql("""
                        select id, occurred_at, event_type, actor_name, subject_name, detail
                        from security_log where event_type in (:types)
                        order by id desc limit :limit""")
                .param("types", CORE_TYPES)
                .param("limit", limit)
                .query((rs, n) -> new SecurityEvent(rs.getLong("id"), Timestamps.read(rs, "occurred_at"),
                        SecurityEventType.valueOf(rs.getString("event_type")), rs.getString("actor_name"),
                        rs.getString("subject_name"), rs.getString("detail")))
                .list());
    }

    @Override
    public Optional<Instant> findLatest(SecurityEventType type, String subject) {
        return jdbc.sql("""
                        select occurred_at from security_log
                        where event_type = :type and subject_name = :subject
                        order by occurred_at desc limit 1""")
                .param("type", type.name())
                .param("subject", SecurityEvent.clean(subject))
                .query((rs, n) -> Timestamps.read(rs, "occurred_at"))
                .optional();
    }

    @Override
    public int countAfter(SecurityEventType type, String subject, Instant after) {
        Objects.requireNonNull(after, "after");
        // Stored times have millisecond precision: "strictly after" a time between two
        // milliseconds means after the earlier one (PostgreSQL would round to microseconds).
        Instant bound = after.truncatedTo(ChronoUnit.MILLIS);
        String sql = type == SecurityEventType.LOGIN_FAILURE
                ? "select count(*) from login_failures where username_key = :subject and occurred_at > :after"
                : "select count(*) from security_log where event_type = :type and subject_name = :subject"
                        + " and occurred_at > :after";
        JdbcClient.StatementSpec statement = jdbc.sql(sql)
                .param("subject", SecurityEvent.clean(subject))
                .param("after", Timestamps.of(bound));
        if (type != SecurityEventType.LOGIN_FAILURE) {
            statement = statement.param("type", type.name());
        }
        return statement.query(Integer.class).single();
    }

    /**
     * Deletes {@code login_failures} rows from before the given time. The security log itself
     * is not touched.
     *
     * @return how many rows were deleted
     */
    public int pruneLoginFailures(Instant before) {
        return jdbc.sql("delete from login_failures where occurred_at < :before")
                .param("before", Timestamps.of(before))
                .update();
    }

    /**
     * The security log's retention: deletes the events from before the given time, and only
     * those, through the {@code security_log_retain} function (V5), which runs with the schema
     * owner's rights: the runtime role itself may not delete from the log. The function never
     * deletes events younger than {@link #MIN_RETENTION} and turns the append-only trigger's
     * exception on for its own delete only. This is the only code that deletes from the log.
     *
     * @return how many events were deleted
     */
    public int deleteEventsBefore(Instant before) {
        Objects.requireNonNull(before, "before");
        Long deleted = ownTx.execute(status -> jdbc.sql("select security_log_retain(:before)")
                .param("before", Timestamps.of(before))
                .query(Long.class).single());
        return deleted == null ? 0 : Math.toIntExact(deleted);
    }
}
