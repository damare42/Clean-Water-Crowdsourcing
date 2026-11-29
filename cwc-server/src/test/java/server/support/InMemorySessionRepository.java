package server.support;

import server.persistence.ClientType;
import server.persistence.SessionRepository;
import server.persistence.StoredSession;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Sessions in memory, for hermetic tests. Thread-safe.
 */
public final class InMemorySessionRepository implements SessionRepository {

    private final Map<UUID, StoredSession> sessions = new LinkedHashMap<>();
    private volatile boolean failing;

    /** Makes every call fail, to test error handling. */
    public void setFailing(boolean failing) {
        this.failing = failing;
    }

    public synchronized void clear() {
        sessions.clear();
        failing = false;
    }

    /**
     * @return every stored session
     */
    public synchronized List<StoredSession> all() {
        return new ArrayList<>(sessions.values());
    }

    private void check() {
        if (failing) {
            throw new IllegalStateException("simulated storage failure: secret internals");
        }
    }

    @Override
    public synchronized void create(StoredSession session) {
        check();
        String hash = HexFormat.of().formatHex(session.tokenHash());
        if (sessions.values().stream().anyMatch(s -> HexFormat.of().formatHex(s.tokenHash()).equals(hash))) {
            throw new IllegalStateException("duplicate token hash");
        }
        sessions.put(session.id(), session);
    }

    @Override
    public synchronized Optional<StoredSession> findByTokenHash(byte[] tokenHash) {
        check();
        String hash = HexFormat.of().formatHex(tokenHash);
        return sessions.values().stream()
                .filter(s -> HexFormat.of().formatHex(s.tokenHash()).equals(hash))
                .findFirst();
    }

    @Override
    public synchronized void touch(UUID id, Instant lastSeenAt) {
        check();
        StoredSession s = sessions.get(id);
        if (s != null && lastSeenAt.isAfter(s.lastSeenAt())) {
            sessions.put(id, new StoredSession(s.id(), s.tokenHash(), s.accountId(), s.client(), s.createdAt(),
                    lastSeenAt, s.expiresAt(), s.ip(), s.userAgent()));
        }
    }

    @Override
    public synchronized boolean delete(UUID id) {
        check();
        return sessions.remove(id) != null;
    }

    @Override
    public synchronized int deleteAllForAccount(UUID accountId) {
        check();
        return removeIf(s -> s.accountId().equals(accountId));
    }

    @Override
    public synchronized int deleteOthersForAccount(UUID accountId, UUID keep) {
        check();
        return removeIf(s -> s.accountId().equals(accountId) && !s.id().equals(keep));
    }

    @Override
    public synchronized int deleteExpired(Instant now, Duration webIdle, Duration desktopIdle) {
        check();
        return removeIf(s -> !s.expiresAt().isAfter(now)
                || !s.lastSeenAt().plus(s.client() == ClientType.WEB ? webIdle : desktopIdle).isAfter(now));
    }

    @Override
    public synchronized int countForAccount(UUID accountId) {
        check();
        return (int) sessions.values().stream().filter(s -> s.accountId().equals(accountId)).count();
    }

    private int removeIf(java.util.function.Predicate<StoredSession> condition) {
        int before = sessions.size();
        sessions.values().removeIf(condition);
        return before - sessions.size();
    }
}
