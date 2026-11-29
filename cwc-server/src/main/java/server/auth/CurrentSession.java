package server.auth;

import model.Account;
import server.persistence.ClientType;

import java.util.Objects;
import java.util.UUID;

/**
 * The signed-in account of a request, as read from the database for this request.
 *
 * @param sessionId the session the request used
 * @param accountId the stable account id
 * @param client    how the session travels (cookie or Bearer)
 * @param account   the account (never banned or deleted)
 */
public record CurrentSession(UUID sessionId, UUID accountId, ClientType client, Account account) {

    public CurrentSession {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(account, "account");
    }
}
