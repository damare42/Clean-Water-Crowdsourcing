package model.client;

import model.Account;

/**
 * The signed-in account's profile and password.
 */
public interface ProfileClient {

    /**
     * Saves the profile fields and applies them to {@code self}.
     *
     * @throws IllegalArgumentException with a message for the user if a field is invalid
     * @throws model.service.PermissionDeniedException if not allowed
     * @throws model.persistence.DataAccessException if it cannot be saved
     */
    void updateProfile(Account self, String fname, String lname, String email, String phone, String address);

    /**
     * @return true if {@link #changePassword} is available (on a server)
     */
    boolean canChangePassword();

    /**
     * Changes the password; the account's other sessions are signed out.
     *
     * @throws IllegalArgumentException with a message for the user (e.g. wrong current password)
     * @throws UnsupportedOperationException if {@link #canChangePassword()} is false
     */
    void changePassword(char[] current, char[] replacement);
}
