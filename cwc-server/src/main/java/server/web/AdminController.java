package server.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import server.admin.AdminRefusal;
import server.admin.AdminService;
import server.auth.CurrentSession;
import server.web.dto.AdminAccountPage;
import server.web.dto.AdminAccountResponse;
import server.web.dto.SecurityLogEntry;
import server.web.dto.SecurityLogPage;
import server.web.dto.SessionsRevokedResponse;

import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * The administrators' API ({@code /api/v1/admin}, {@code MANAGE_USERS}): accounts, ban,
 * unban, delete, "sign out everywhere" and the security log. Other account types get 403
 * (recorded in the security log), whatever their parameters: the permission is checked
 * before anything else. For administrators, an unknown, deleted or malformed id is 404; acting on oneself,
 * banning a banned account or unbanning one that is not banned is 409. Every action is
 * recorded in the security log with the administrator's and the account's ids and the
 * client address.
 */
@RestController
@RequestMapping(path = "/api/v1/admin", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Admin", description = "Accounts and the security log (Admin accounts only)")
public class AdminController {

    /** Rows per page unless {@code limit} says otherwise. */
    static final int DEFAULT_PAGE = 50;
    private static final Pattern DIGITS = Pattern.compile("[0-9]{1,20}");
    private static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final String MSG_LIMIT = "limit must be a whole number from 1 to " + AdminService.MAX_PAGE;
    private static final String MSG_BEFORE = "before must be an event id from 1 to " + Long.MAX_VALUE;
    private static final String MSG_AFTER = "after must be a username (at most 200 characters)";

    private final AdminService admin;

    public AdminController(AdminService admin) {
        this.admin = admin;
    }

    @GetMapping("/accounts")
    @Operation(summary = "List accounts",
            description = "In username order (byte-wise, ignoring case), keyset paged: pass the page's nextAfter as "
                    + "after for the next one. Deleted accounts are not listed.")
    @ApiResponse(responseCode = "200", description = "One page")
    @ApiResponse(responseCode = "400", description = "Invalid after or limit")
    @ApiResponse(responseCode = "403", description = "Only Admin accounts may manage users")
    AdminAccountPage accounts(@Parameter(hidden = true) @AuthenticationPrincipal CurrentSession session,
                              @Parameter(description = "Only accounts whose username comes after this one")
                              @RequestParam(required = false) String after,
                              @Parameter(description = "Page size, 1 to 200 (default 50)")
                              @RequestParam(required = false) String limit) {
        admin.requireAdministrator(session);
        if (after != null && (!InputRules.isPlainText(after) || after.isEmpty() || after.length() > InputRules.MAX_TEXT)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, MSG_AFTER);
        }
        AdminService.AccountPage page = admin.accounts(session, after, limit(limit));
        return new AdminAccountPage(page.items().stream().map(AdminAccountResponse::of).toList(), page.nextAfter());
    }

    @PostMapping("/accounts/{id}/ban")
    @Operation(summary = "Ban an account", description = "Its sessions end at once; their next request gets 401 "
            + "with reason banned. Recorded as ACCOUNT_BANNED.")
    @ApiResponse(responseCode = "200", description = "The banned account")
    @ApiResponse(responseCode = "403", description = "Only Admin accounts may manage users")
    @ApiResponse(responseCode = "404", description = "No such account")
    @ApiResponse(responseCode = "409", description = "Your own account, or banned already")
    AdminAccountResponse ban(@Parameter(hidden = true) @AuthenticationPrincipal CurrentSession session,
                             @PathVariable String id) {
        admin.requireAdministrator(session);
        return AdminAccountResponse.of(refusals(() -> admin.ban(session, accountId(id))));
    }

    @PostMapping("/accounts/{id}/unban")
    @Operation(summary = "Lift a ban", description = "Recorded as ACCOUNT_UNBANNED.")
    @ApiResponse(responseCode = "200", description = "The account, no longer banned")
    @ApiResponse(responseCode = "403", description = "Only Admin accounts may manage users")
    @ApiResponse(responseCode = "404", description = "No such account")
    @ApiResponse(responseCode = "409", description = "Your own account, or not banned")
    AdminAccountResponse unban(@Parameter(hidden = true) @AuthenticationPrincipal CurrentSession session,
                               @PathVariable String id) {
        admin.requireAdministrator(session);
        return AdminAccountResponse.of(refusals(() -> admin.unban(session, accountId(id))));
    }

    @DeleteMapping("/accounts/{id}")
    @Operation(summary = "Delete an account",
            description = "A soft delete: the personal fields and password are cleared, the username becomes free, "
                    + "and its reports keep their link (reporterId). Its sessions end at once; their next request gets "
                    + "401 with reason deleted. Recorded as ACCOUNT_DELETED.")
    @ApiResponse(responseCode = "204", description = "Deleted")
    @ApiResponse(responseCode = "403", description = "Only Admin accounts may manage users")
    @ApiResponse(responseCode = "404", description = "No such account")
    @ApiResponse(responseCode = "409", description = "Your own account")
    ResponseEntity<Void> delete(@Parameter(hidden = true) @AuthenticationPrincipal CurrentSession session,
                                @PathVariable String id) {
        admin.requireAdministrator(session);
        refusals(() -> {
            admin.delete(session, accountId(id));
            return Boolean.TRUE;
        });
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/accounts/{id}/sessions/revoke")
    @Operation(summary = "Sign an account out everywhere",
            description = "Ends all its sessions; their next request gets 401 with reason signed_out. Recorded as "
                    + "SESSION_REVOKED.")
    @ApiResponse(responseCode = "200", description = "How many sessions were ended")
    @ApiResponse(responseCode = "403", description = "Only Admin accounts may manage users")
    @ApiResponse(responseCode = "404", description = "No such account")
    @ApiResponse(responseCode = "409", description = "Your own account")
    SessionsRevokedResponse revokeSessions(@Parameter(hidden = true) @AuthenticationPrincipal CurrentSession session,
                                           @PathVariable String id) {
        admin.requireAdministrator(session);
        return new SessionsRevokedResponse(refusals(() -> admin.revokeSessions(session, accountId(id))));
    }

    @GetMapping("/security-log")
    @Operation(summary = "Read the security log",
            description = "Newest first, keyset paged: pass the page's nextBefore as before for the next (older) "
                    + "page. Events become visible in id order, so paging never skips one.")
    @ApiResponse(responseCode = "200", description = "One page")
    @ApiResponse(responseCode = "400", description = "Invalid before or limit")
    @ApiResponse(responseCode = "403", description = "Only Admin accounts may read the security log")
    SecurityLogPage securityLog(@Parameter(hidden = true) @AuthenticationPrincipal CurrentSession session,
                                @Parameter(description = "Only events with a lower id (default: the newest)")
                                @RequestParam(required = false) String before,
                                @Parameter(description = "Page size, 1 to 200 (default 50)")
                                @RequestParam(required = false) String limit) {
        admin.requireAdministrator(session);
        AdminService.LogPage page = admin.securityLog(session, before(before), limit(limit));
        return new SecurityLogPage(page.items().stream().map(SecurityLogEntry::of).toList(), page.nextBefore());
    }

    private static int limit(String limit) {
        if (limit == null) {
            return DEFAULT_PAGE;
        }
        if (!DIGITS.matcher(limit).matches() || limit.length() > 3) {
            throw new ApiException(HttpStatus.BAD_REQUEST, MSG_LIMIT);
        }
        int value = Integer.parseInt(limit);
        if (value < 1 || value > AdminService.MAX_PAGE) {
            throw new ApiException(HttpStatus.BAD_REQUEST, MSG_LIMIT);
        }
        return value;
    }

    private static long before(String before) {
        if (before == null) {
            return Long.MAX_VALUE;
        }
        if (!DIGITS.matcher(before).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, MSG_BEFORE);
        }
        try {
            long value = Long.parseLong(before);
            if (value < 1) {
                throw new ApiException(HttpStatus.BAD_REQUEST, MSG_BEFORE);
            }
            return value;
        } catch (NumberFormatException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, MSG_BEFORE);
        }
    }

    /** A malformed id names no account: 404, like an unknown one. */
    private static UUID accountId(String id) {
        if (!UUID_TEXT.matcher(id).matches()) {
            throw new ApiException(HttpStatus.NOT_FOUND, model.service.AccountService.MSG_NO_SUCH_ACCOUNT);
        }
        return UUID.fromString(id);
    }

    private static <T> T refusals(Supplier<T> call) {
        try {
            return call.get();
        } catch (AdminRefusal e) {
            throw new ApiException(e.kind() == AdminRefusal.Kind.NOT_FOUND ? HttpStatus.NOT_FOUND : HttpStatus.CONFLICT,
                    e.getMessage());
        }
    }
}
