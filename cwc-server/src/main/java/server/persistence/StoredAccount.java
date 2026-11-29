package server.persistence;

import model.Account;

import java.util.Objects;
import java.util.UUID;

/**
 * An account as the server stores it: the core {@link Account} plus its stable id and ban
 * flag. Usernames can be reused after an account is deleted; the id cannot.
 *
 * @param id      the stable account id ({@code accounts.id})
 * @param account the account's username, type and profile
 * @param banned  true if the account may not log in or use its sessions
 */
public record StoredAccount(UUID id, Account account, boolean banned) {

    public StoredAccount {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(account, "account");
    }
}
