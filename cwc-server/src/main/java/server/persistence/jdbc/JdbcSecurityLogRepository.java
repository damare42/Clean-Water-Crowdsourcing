package server.persistence.jdbc;

import model.Validation;
import model.persistence.DataAccessException;
import model.persistence.SecurityLogRepository;
import model.security.SecurityEvent;
import model.security.SecurityEventType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import server.context.CurrentRequest;
import server.persistence.ServerEventLog;
import server.persistence.ServerEventType;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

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
public final class JdbcSecurityLogRepository implements SecurityLogRepository, ServerEventLog {

    /** How long {@code login_failures} rows are kept; far longer than any lockout window. */
    public static final java.time.Duration LOGIN_FAILURE_RETENTION = java.time.Duration.ofDays(1);

    private static final List<String> CORE_TYPES =
            Arrays.stream(SecurityEventType.values()).map(Enum::name).toList();

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;

    public JdbcSecurityLogRepository(JdbcClient jdbc, TransactionTemplate tx, Clock clock) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.tx = Objects.requireNonNull(tx, "tx");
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

    private long insert(Instant at, String type, String actor, String subject, String detail) {
        return jdbc.sql("""
                        insert into security_log (occurred_at, event_type, actor_id, actor_name, subject_id,
                                                  subject_name, ip, detail)
                        values (:at, :type,
                                (select id from accounts where username_key = :actorKey
                                 order by deleted_at desc nulls first limit 1),
                                :actor,
                                (select id from accounts where username_key = :subjectKey
                                 order by deleted_at desc nulls first limit 1),
                                :subject, cast(:ip as inet), :detail)
                        returning id""")
                .param("at", Timestamps.of(at))
                .param("type", type)
                .param("actorKey", Validation.idKey(actor))
                .param("actor", actor)
                .param("subjectKey", Validation.idKey(subject))
                .param("subject", subject)
                .param("ip", CurrentRequest.clientIp())
                .param("detail", detail)
                .query(Long.class).single();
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
        Instant latest = jdbc.sql("""
                        select max(occurred_at) as latest from security_log
                        where event_type = :type and subject_name = :subject""")
                .param("type", type.name())
                .param("subject", SecurityEvent.clean(subject))
                .query((rs, n) -> Timestamps.read(rs, "latest"))
                .single();
        return Optional.ofNullable(latest);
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
}
