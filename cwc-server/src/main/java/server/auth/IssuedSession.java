package server.auth;

import java.time.Instant;
import java.util.Objects;

/**
 * A session that was just opened: the token goes to the client once and is not kept.
 *
 * @param session   the session as a request would see it
 * @param token     the token (only its hash is stored)
 * @param expiresAt the absolute end of the session
 */
public record IssuedSession(CurrentSession session, String token, Instant expiresAt) {

    public IssuedSession {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(expiresAt, "expiresAt");
    }

    /** Never shows the token. */
    @Override
    public String toString() {
        return "IssuedSession[" + session.sessionId() + ", " + session.client() + ", until " + expiresAt + "]";
    }
}
