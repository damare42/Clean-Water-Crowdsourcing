package server.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import model.Account;
import model.Validation;
import io.swagger.v3.oas.annotations.Parameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import server.auth.CurrentSession;
import server.persistence.ServerAccountRepository;
import server.web.dto.AccountResponse;
import server.web.dto.ProfileUpdateRequest;

import java.util.Optional;

/**
 * The signed-in account's own profile ({@code /api/v1/me}), validated with the core's rules
 * ({@link Validation#validateProfile}).
 */
@RestController
@RequestMapping(path = "/api/v1/me", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Profile", description = "The signed-in account's profile")
public class ProfileController {

    private final ServerAccountRepository accounts;

    public ProfileController(ServerAccountRepository accounts) {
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
        String first = orElse(form.firstName(), account.getFname());
        String last = orElse(form.lastName(), account.getLname());
        String email = orElse(form.email(), account.getEmail());
        String phone = orElse(form.phone(), account.getPhone());
        String address = orElse(form.address(), account.getAddress());
        Optional<String> error = Validation.validateProfile(first, last, email);
        if (error.isPresent()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, error.get());
        }
        Account updated = Account.create(account.getType(), account.getId(), first, last, email, phone, address);
        // By the session's account id, never by username.
        if (!accounts.updateProfile(session.accountId(), updated)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "You need to log in");
        }
        return AccountResponse.of(session.accountId(), updated);
    }

    private static String orElse(String value, String current) {
        return value == null ? current : value;
    }
}
