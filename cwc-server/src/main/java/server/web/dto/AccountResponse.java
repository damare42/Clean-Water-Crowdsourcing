package server.web.dto;

import model.Account;
import model.AccountType;
import model.Permission;

import java.util.List;
import java.util.UUID;

/**
 * The signed-in account.
 *
 * @param id          the stable account id
 * @param username    the username as registered
 * @param accountType the account type
 * @param permissions what the account type allows
 * @param firstName   first name
 * @param lastName    last name
 * @param email       e-mail address
 * @param phone       phone number (may be empty)
 * @param address     address (may be empty)
 */
public record AccountResponse(UUID id, String username, AccountType accountType, List<Permission> permissions,
                              String firstName, String lastName, String email, String phone, String address) {

    /**
     * @param id the stable account id
     * @param account the account
     * @return its description
     */
    public static AccountResponse of(UUID id, Account account) {
        List<Permission> permissions = java.util.Arrays.stream(Permission.values())
                .filter(account::hasPermission).toList();
        return new AccountResponse(id, account.getId(), account.getType(), permissions, account.getFname(),
                account.getLname(), account.getEmail(), account.getPhone(), account.getAddress());
    }
}
