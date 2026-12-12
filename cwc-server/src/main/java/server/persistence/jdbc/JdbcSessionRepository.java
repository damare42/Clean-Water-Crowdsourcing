package server.persistence.jdbc;

import org.springframework.jdbc.core.simple.JdbcClient;
import server.persistence.ClientType;
import server.persistence.Revocation;
import server.persistence.SessionRepository;
import server.persistence.StoredSession;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Sessions in PostgreSQL ({@code sessions}); only token hashes are stored.
 */
public final class JdbcSessionRepository implements SessionRepository {

    private final JdbcClient jdbc;

    public JdbcSessionRepository(JdbcClient jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    @Override
    public void create(StoredSession s) {
        jdbc.sql("""
                        insert into sessions (id, token_hash, account_id, client, created_at, last_seen_at,
                                              expires_at, ip, user_agent)
                        values (:id, :hash, :account, :client, :created, :seen, :expires, cast(:ip as inet), :agent)""")
                .param("id", s.id())
                .param("hash", s.tokenHash())
                .param("account", s.accountId())
                .param("client", s.client().dbValue())
                .param("created", Timestamps.of(s.createdAt()))
                .param("seen", Timestamps.of(s.lastSeenAt()))
                .param("expires", Timestamps.of(s.expiresAt()))
                .param("ip", s.ip())
                .param("agent", s.userAgent())
                .update();
    }

    @Override
    public Optional<StoredSession> findByTokenHash(byte[] tokenHash) {
        return jdbc.sql("""
                        select id, token_hash, account_id, client, created_at, last_seen_at, expires_at,
                               host(ip) as ip, user_agent
                        from sessions where token_hash = :hash""")
                .param("hash", tokenHash)
                .query((rs, n) -> new StoredSession(
                        rs.getObject("id", UUID.class),
                        rs.getBytes("token_hash"),
                        rs.getObject("account_id", UUID.class),
                        ClientType.fromDbValue(rs.getString("client")),
                        Timestamps.read(rs, "created_at"),
                        Timestamps.read(rs, "last_seen_at"),
                        Timestamps.read(rs, "expires_at"),
                        rs.getString("ip"),
                        rs.getString("user_agent")))
                .optional();
    }

    @Override
    public void touch(UUID id, Instant lastSeenAt) {
        jdbc.sql("update sessions set last_seen_at = greatest(last_seen_at, :seen) where id = :id")
                .param("seen", Timestamps.of(lastSeenAt))
                .param("id", id)
                .update();
    }

    @Override
    public boolean delete(UUID id) {
        return jdbc.sql("delete from sessions where id = :id").param("id", id).update() == 1;
    }

    @Override
    public int revokeAllForAccount(UUID accountId, Revocation reason, Instant at) {
        return revoke("account_id = :account", accountId, null, reason, at);
    }

    @Override
    public int revokeOthersForAccount(UUID accountId, UUID keep, Revocation reason, Instant at) {
        return revoke("account_id = :account and id <> :keep", accountId, keep, reason, at);
    }

    /** Deletes the sessions and records their hashes with the reason, in one statement. */
    private int revoke(String condition, UUID accountId, UUID keep, Revocation reason, Instant at) {
        JdbcClient.StatementSpec statement = jdbc.sql("""
                        with revoked as (delete from sessions where %s returning token_hash, account_id),
                        noted as (insert into revoked_sessions (token_hash, account_id, reason, revoked_at)
                                  select token_hash, account_id, :reason, :at from revoked
                                  on conflict (token_hash) do update set reason = excluded.reason,
                                                                         revoked_at = excluded.revoked_at)
                        select count(*) from revoked""".formatted(condition))
                .param("account", accountId)
                .param("reason", reason.code())
                .param("at", Timestamps.of(at));
        if (keep != null) {
            statement = statement.param("keep", keep);
        }
        return statement.query(Integer.class).single();
    }

    @Override
    public Optional<Revocation> findRevocation(byte[] tokenHash) {
        return jdbc.sql("select reason from revoked_sessions where token_hash = :hash")
                .param("hash", tokenHash)
                .query(String.class).optional().map(Revocation::fromCode);
    }

    @Override
    public int pruneRevocations(Instant before) {
        return jdbc.sql("delete from revoked_sessions where revoked_at < :before")
                .param("before", Timestamps.of(before))
                .update();
    }

    @Override
    public int deleteExpired(Instant now, Duration webIdle, Duration desktopIdle) {
        return jdbc.sql("""
                        delete from sessions
                        where expires_at <= :now
                           or (client = 'web' and last_seen_at <= :webIdleBefore)
                           or (client = 'desktop' and last_seen_at <= :desktopIdleBefore)""")
                .param("now", Timestamps.of(now))
                .param("webIdleBefore", Timestamps.of(now.minus(webIdle)))
                .param("desktopIdleBefore", Timestamps.of(now.minus(desktopIdle)))
                .update();
    }

    @Override
    public int countForAccount(UUID accountId) {
        return jdbc.sql("select count(*) from sessions where account_id = :account")
                .param("account", accountId)
                .query(Integer.class).single();
    }
}
