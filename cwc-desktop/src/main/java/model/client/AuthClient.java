package model.client;

import model.Account;
import model.AccountType;

import java.util.Optional;

/**
 * Signing in and out, and registration. Passwords are taken as {@code char[]}; callers
 * clear them afterwards. Slow (hashing or the network): call off the UI thread.
 */
public interface AuthClient {

    /**
     * @return the account on success, otherwise the reason it was refused
     * @throws model.persistence.DataAccessException if the storage or server cannot be reached
     */
    SignInResult signIn(String id, char[] password);

    /**
     * Registers an account (User, Worker or Manager). On a server this also signs it in.
     *
     * @return the new account
     * @throws IllegalArgumentException with a message for the user if the form is refused
     */
    Account register(String id, AccountType type, String fname, String lname, String email, String emailConfirm,
                     char[] password, char[] passwordConfirm);

    /**
     * @return the account that was just registered (or signed in) under this id, if any
     */
    Optional<Account> registeredAccount(String id);

    /**
     * Ends the session (on a server: logs out and forgets the token). Never throws.
     */
    void signOut();
}
