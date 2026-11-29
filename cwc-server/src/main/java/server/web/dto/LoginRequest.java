package server.web.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Login form.
 *
 * @param username the username, in any case
 * @param password the password
 */
public record LoginRequest(String username, @Schema(type = "string", format = "password") char[] password) {

    /** Never shows the password. */
    @Override
    public String toString() {
        return "LoginRequest[" + username + "]";
    }
}
