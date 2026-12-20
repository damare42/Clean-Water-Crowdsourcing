package server.web.pages;

import server.persistence.Revocation;
import server.web.WebPages;

/**
 * The message the sign-in page shows for its {@code reason} parameter: why the previous
 * session ended. Only known reasons give a message; the page never shows text from the URL.
 *
 * @param message the message
 * @param alert   whether it is a refusal (banned, deleted) rather than information
 */
public record SignInNotice(String message, boolean alert) {

    /**
     * @param reason the {@code reason} parameter, or null
     * @return the notice, or null for no or an unknown reason
     */
    public static SignInNotice of(String reason) {
        if (reason == null || reason.length() > 32) {
            return null;
        }
        return switch (reason) {
            case WebPages.REASON_EXPIRED -> new SignInNotice("Your session has ended. Please sign in again.", false);
            case WebPages.REASON_LOGGED_OUT -> new SignInNotice("You have signed out.", false);
            default -> {
                for (Revocation revocation : Revocation.values()) {
                    if (revocation.code().equals(reason)) {
                        boolean alert = revocation == Revocation.BANNED || revocation == Revocation.DELETED;
                        yield new SignInNotice(revocation.message(), alert);
                    }
                }
                yield null;
            }
        };
    }
}
