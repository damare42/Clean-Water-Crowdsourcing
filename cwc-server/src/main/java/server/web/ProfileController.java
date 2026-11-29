package server.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import model.Account;
import model.service.AccountService;
import io.swagger.v3.oas.annotations.Parameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import server.auth.CurrentSession;
import server.web.dto.AccountResponse;
import server.web.dto.ProfileUpdateRequest;

/**
 * The signed-in account's own profile ({@code /api/v1/me}).
 */
@RestController
@RequestMapping(path = "/api/v1/me", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Profile", description = "The signed-in account's profile")
public class ProfileController {

    private final AccountService accounts;

    public ProfileController(AccountService accounts) {
        this.accounts = accounts;
    }

    @PatchMapping
    @Operation(summary = "Change profile fields", description = "Fields left out keep their value.")
    @ApiResponse(responseCode = "200", description = "The updated account")
    @ApiResponse(responseCode = "400", description = "Invalid field")
    AccountResponse update(@Parameter(hidden = true) @AuthenticationPrincipal CurrentSession session,
                           @RequestBody ProfileUpdateRequest form) {
        InputRules.text("firstName", form.firstName());
        InputRules.text("lastName", form.lastName());
        InputRules.text("email", form.email());
        InputRules.text("phone", form.phone());
        InputRules.text("address", form.address());
        Account account = session.account();
        try {
            accounts.updateProfile(account, account,
                    orElse(form.firstName(), account.getFname()),
                    orElse(form.lastName(), account.getLname()),
                    orElse(form.email(), account.getEmail()),
                    orElse(form.phone(), account.getPhone()),
                    orElse(form.address(), account.getAddress()));
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        return AccountResponse.of(session.accountId(), account);
    }

    private static String orElse(String value, String current) {
        return value == null ? current : value;
    }
}
