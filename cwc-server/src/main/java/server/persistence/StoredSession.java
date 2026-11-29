package server.persistence;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A server-side session. Only the SHA-256 hash of its token is stored; the token itself is
 * given to the client once and never kept.
 *
 * @param id         the session id
 * @param tokenHash  SHA-256 of the token (32 bytes)
 * @param accountId  the account it belongs to
 * @param client     web (cookie) or desktop (Bearer)
 * @param createdAt  when it was opened
 * @param lastSeenAt when it was last used (updated at most once a minute)
 * @param expiresAt  the absolute end, whatever the use
 * @param ip         the client address when it was opened, or null
 * @param userAgent  the client's User-Agent when it was opened (shortened), or ""
 */
public record StoredSession(UUID id, byte[] tokenHash, UUID accountId, ClientType client,
                            Instant createdAt, Instant lastSeenAt, Instant expiresAt,
                            String ip, String userAgent) {

    public StoredSession {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tokenHash, "tokenHash");
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(lastSeenAt, "lastSeenAt");
        Objects.requireNonNull(expiresAt, "expiresAt");
        tokenHash = tokenHash.clone();
        userAgent = userAgent == null ? "" : userAgent;
    }

    @Override
    public byte[] tokenHash() {
        return tokenHash.clone();
    }
}
