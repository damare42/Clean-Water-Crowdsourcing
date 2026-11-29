package server.web.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import model.AccountType;

/**
 * Registration form. The rules are the core's ({@code model.Validation}); Admin is never
 * accepted.
 *
 * @param username    at least 2 characters, no spaces; unique ignoring case
 * @param accountType User, Worker or Manager (exact constant name)
 * @param firstName   letters only
 * @param lastName    letters only
 * @param email       an e-mail address
 * @param password    at least 6 letters or digits
 */
public record RegisterRequest(String username,
                              @Schema(allowableValues = {"User", "Worker", "Manager"}) AccountType accountType,
                              String firstName, String lastName, String email,
                              @Schema(type = "string", format = "password") char[] password) {

    /** Never shows the password. */
    @Override
    public String toString() {
        return "RegisterRequest[" + username + ", " + accountType + "]";
    }
}
