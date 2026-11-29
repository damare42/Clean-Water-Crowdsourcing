package server.web.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

/**
 * A new session. Web clients get the token as an HttpOnly cookie, so {@code token} is
 * omitted for them; desktop clients ({@code X-CWC-Client: desktop}) get it here and send it
 * as {@code Authorization: Bearer <token>}.
 *
 * @param account   the signed-in account
 * @param token     the session token (desktop only)
 * @param expiresAt the latest time the session can last (it ends earlier if unused)
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SessionResponse(AccountResponse account, String token, Instant expiresAt) {

    /** Never shows the token. */
    @Override
    public String toString() {
        return "SessionResponse[" + account.username() + ", until " + expiresAt + "]";
    }
}
