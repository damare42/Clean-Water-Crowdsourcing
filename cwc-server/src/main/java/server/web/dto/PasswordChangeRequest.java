package server.web.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Password change of the signed-in account; its other sessions are signed out.
 *
 * @param currentPassword the current password
 * @param newPassword     the new password: at least 6 letters or digits
 */
public record PasswordChangeRequest(@Schema(type = "string", format = "password") char[] currentPassword,
                                    @Schema(type = "string", format = "password") char[] newPassword) {

    /** Never shows the passwords. */
    @Override
    public String toString() {
        return "PasswordChangeRequest[]";
    }
}
