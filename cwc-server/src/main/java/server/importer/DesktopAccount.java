package server.importer;

import model.AccountType;
import model.Validation;

/**
 * One valid account row of a desktop database, checked by {@link DesktopDatabase}.
 * {@link #toString()} leaves out the password hash and the personal fields.
 *
 * @param username     the username as stored (without surrounding whitespace)
 * @param type         the role
 * @param passwordHash the desktop's PBKDF2 hash, copied as it is
 * @param banned       whether the account was banned on the desktop (schema 1 has no bans)
 */
public record DesktopAccount(String username, AccountType type, String passwordHash, String firstName,
                             String lastName, String email, String phone, String address, boolean banned) {

    /**
     * @return the case-insensitive key of the username ({@link Validation#idKey})
     */
    public String key() {
        return Validation.idKey(username);
    }

    @Override
    public String toString() {
        return "DesktopAccount[" + username + ", " + type + (banned ? ", banned" : "") + "]";
    }
}
