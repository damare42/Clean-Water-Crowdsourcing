package model.client;

import model.Account;

import java.util.Optional;

/**
 * The outcome of a sign-in: the account, or the message saying why it was refused (wrong
 * id or password, banned, locked, too many attempts).
 *
 * @param account the signed-in account, or null if refused
 * @param message the reason for the user, or "" on success
 */
public record SignInResult(Account account, String message) {

    public static SignInResult success(Account account) {
        return new SignInResult(account, "");
    }

    public static SignInResult refused(String message) {
        return new SignInResult(null, message);
    }

    public Optional<Account> getAccount() {
        return Optional.ofNullable(account);
    }
}
