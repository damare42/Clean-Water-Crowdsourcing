package server.web.dto;

import model.AccountType;
import server.persistence.StoredAccount;

import java.util.UUID;

/**
 * An account in the administrators' list.
 *
 * @param id          the stable account id (used in the admin URLs)
 * @param username    the username as registered
 * @param accountType the account type
 * @param firstName   first name
 * @param lastName    last name
 * @param email       e-mail address
 * @param banned      true if the account may not sign in
 */
public record AdminAccountResponse(UUID id, String username, AccountType accountType, String firstName,
                                   String lastName, String email, boolean banned) {

    /**
     * @param stored the account
     * @return its description
     */
    public static AdminAccountResponse of(StoredAccount stored) {
        return new AdminAccountResponse(stored.id(), stored.account().getId(), stored.account().getType(),
                stored.account().getFname(), stored.account().getLname(), stored.account().getEmail(),
                stored.banned());
    }
}
