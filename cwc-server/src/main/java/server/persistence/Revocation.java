package server.persistence;

import model.service.LoginResult;

import java.util.Locale;

/**
 * Why a session was ended by the server rather than by its own client. Only the token hash
 * is kept with the reason ({@code revoked_sessions}), so that the next request with the
 * revoked token can be told why it is refused (e.g. the desktop app shows the ban message)
 * instead of a bare "log in".
 */
public enum Revocation {
    /** The account was banned. */
    BANNED(LoginResult.MSG_BANNED),
    /** The account was deleted. */
    DELETED("This account was deleted."),
    /** The password was changed in another session. */
    PASSWORD_CHANGED("The password was changed. Please sign in again with the new password."),
    /** An administrator signed the account out everywhere (P4.4). */
    SIGNED_OUT("You were signed out. Please sign in again.");

    private final String message;

    Revocation(String message) {
        this.message = message;
    }

    /**
     * @return the message for the client
     */
    public String message() {
        return message;
    }

    /**
     * @return the value stored in {@code revoked_sessions.reason} and sent as the problem's
     *         {@code reason}: e.g. "banned"
     */
    public String code() {
        return name().toLowerCase(Locale.ROOT);
    }

    /**
     * @return the reason with this code
     * @throws IllegalArgumentException if the code is unknown
     */
    public static Revocation fromCode(String code) {
        return valueOf(code.toUpperCase(Locale.ROOT));
    }
}
