package server.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import server.config.CwcProperties;
import server.persistence.ClientType;
import server.persistence.Revocation;
import server.persistence.ServerAccountRepository;
import server.persistence.SessionRepository;
import server.persistence.StoredAccount;
import server.persistence.StoredSession;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Opens, checks and closes server-side sessions. A session is valid while it is before its
 * absolute end, has been used within its idle limit, and its account exists and is not
 * banned; the account is read from the database on every request, so a ban or delete takes
 * effect at once. Tokens are never logged.
 */
public class SessionService {

    private static final Logger LOGGER = LoggerFactory.getLogger(SessionService.class);
    /** Use is written to the database at most this often per session. */
    static final Duration TOUCH_INTERVAL = Duration.ofMinutes(1);
    private static final int MAX_USER_AGENT = 256;

    private final SessionRepository sessions;
    private final ServerAccountRepository accounts;
    private final CwcProperties.Sessions limits;
    private final Clock clock;
    private final SessionTokens tokens = new SessionTokens();

    public SessionService(SessionRepository sessions, ServerAccountRepository accounts, CwcProperties properties,
                          Clock clock) {
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.accounts = Objects.requireNonNull(accounts, "accounts");
        this.limits = properties.getSessions();
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Opens a session for an account.
     *
     * @param account the account (just authenticated or registered)
     * @param client the client type, which sets the session's lifetime
     * @param ip the client address, or null
     * @param userAgent the client's User-Agent header, or null
     * @return the session with its token
     */
    public IssuedSession open(StoredAccount account, ClientType client, String ip, String userAgent) {
        Instant now = clock.instant();
        Instant expiresAt = now.plus(absolute(client));
        String token = tokens.newToken();
        UUID id = UUID.randomUUID();
        sessions.create(new StoredSession(id, SessionTokens.hash(token), account.id(), client, now, now,
                expiresAt, ip, cleanUserAgent(userAgent)));
        LOGGER.info("Opened {} session {} for {}", client.dbValue(), id, account.account().getId());
        return new IssuedSession(new CurrentSession(id, account.id(), client, account.account()), token, expiresAt);
    }

    /**
     * Checks a token sent by a client.
     *
     * @param token the token, or null
     * @param client how the token was sent: a web token is only accepted from the cookie and a
     *               desktop token only as a Bearer header
     * @return the signed-in session, or empty if the token is unknown, expired, of the other
     *         client type, or its account is banned or deleted
     */
    public Optional<CurrentSession> resolve(String token, ClientType client) {
        if (!SessionTokens.isWellFormed(token)) {
            return Optional.empty();
        }
        Optional<StoredSession> found = sessions.findByTokenHash(SessionTokens.hash(token));
        if (found.isEmpty()) {
            return Optional.empty();
        }
        StoredSession session = found.get();
        if (session.client() != client) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        if (!now.isBefore(session.expiresAt()) || !now.isBefore(session.lastSeenAt().plus(idle(client)))) {
            sessions.delete(session.id());
            LOGGER.info("Session {} expired", session.id());
            return Optional.empty();
        }
        Optional<StoredAccount> account = accounts.findActive(session.accountId());
        if (account.isEmpty() || account.get().banned()) {
            // Bans and deletes revoke sessions; this is the second line of defence.
            sessions.revokeAllForAccount(session.accountId(),
                    account.isEmpty() ? Revocation.DELETED : Revocation.BANNED, now);
            LOGGER.info("Session {} refused: the account is banned or deleted", session.id());
            return Optional.empty();
        }
        if (!now.isBefore(session.lastSeenAt().plus(TOUCH_INTERVAL))) {
            sessions.touch(session.id(), now);
        }
        return Optional.of(new CurrentSession(session.id(), session.accountId(), client, account.get().account()));
    }

    /**
     * Why the server ended the session of a token that is no longer valid, if it did (ban,
     * delete, password change elsewhere, admin sign-out), so the client can be told.
     *
     * @param token the token, or null
     * @return the reason, or empty if the token is unknown, expired or was logged out
     */
    public Optional<Revocation> revocation(String token) {
        if (!SessionTokens.isWellFormed(token)) {
            return Optional.empty();
        }
        return sessions.findRevocation(SessionTokens.hash(token));
    }

    /**
     * Ends a session (logout).
     *
     * @param sessionId the session
     */
    public void close(UUID sessionId) {
        if (sessions.delete(sessionId)) {
            LOGGER.info("Closed session {}", sessionId);
        }
    }

    /**
     * @return the absolute lifetime of sessions of this client type
     */
    public Duration absolute(ClientType client) {
        return client == ClientType.WEB ? limits.getWebAbsolute() : limits.getDesktopAbsolute();
    }

    /**
     * @return the idle limit of sessions of this client type
     */
    public Duration idle(ClientType client) {
        return client == ClientType.WEB ? limits.getWebIdle() : limits.getDesktopIdle();
    }

    private static String cleanUserAgent(String userAgent) {
        if (userAgent == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(Math.min(userAgent.length(), MAX_USER_AGENT));
        for (int i = 0; i < userAgent.length() && out.length() < MAX_USER_AGENT; i++) {
            char c = userAgent.charAt(i);
            out.append(Character.isISOControl(c) || Character.isSurrogate(c) ? ' ' : c);
        }
        return out.toString();
    }
}
