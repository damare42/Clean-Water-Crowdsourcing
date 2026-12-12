package server.persistence;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Stores sessions, looked up by the hash of their token.
 */
public interface SessionRepository {

    /**
     * Stores a new session.
     *
     * @param session the session; its token hash must be unique
     */
    void create(StoredSession session);

    /**
     * @param tokenHash SHA-256 of a token
     * @return the session with this token hash, if any (expired ones included)
     */
    Optional<StoredSession> findByTokenHash(byte[] tokenHash);

    /**
     * Records that a session was used.
     *
     * @param id the session id
     * @param lastSeenAt when it was used
     */
    void touch(UUID id, Instant lastSeenAt);

    /**
     * @param id the session id
     * @return true if a session was deleted
     */
    boolean delete(UUID id);

    /**
     * Ends all sessions of an account and remembers why (by token hash only).
     *
     * @param accountId an account
     * @param reason why
     * @param at when
     * @return how many sessions of the account were ended
     */
    int revokeAllForAccount(UUID accountId, Revocation reason, Instant at);

    /**
     * Ends the other sessions of an account and remembers why (by token hash only).
     *
     * @param accountId an account
     * @param keep the session to keep (e.g. the one changing the password)
     * @param reason why
     * @param at when
     * @return how many other sessions of the account were ended
     */
    int revokeOthersForAccount(UUID accountId, UUID keep, Revocation reason, Instant at);

    /**
     * @param tokenHash SHA-256 of a token
     * @return why the session with this token was ended by the server, if it was
     */
    Optional<Revocation> findRevocation(byte[] tokenHash);

    /**
     * Forgets revocations from before the given time (no session lives longer than 30 days).
     *
     * @return how many were forgotten
     */
    int pruneRevocations(Instant before);

    /**
     * Deletes sessions that can no longer be used: past their absolute end, or unused for
     * longer than their client type's idle limit.
     *
     * @return how many sessions were deleted
     */
    int deleteExpired(Instant now, Duration webIdle, Duration desktopIdle);

    /**
     * @param accountId an account
     * @return how many sessions the account has
     */
    int countForAccount(UUID accountId);
}
