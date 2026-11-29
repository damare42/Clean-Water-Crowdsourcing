package server.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import model.Account;
import model.Validation;
import model.service.AuthService;
import model.service.LoginResult;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import server.auth.CurrentSession;
import server.auth.IssuedSession;
import server.auth.PasswordChangeService;
import server.auth.SessionService;
import server.config.CwcProperties;
import server.persistence.ClientType;
import server.persistence.ServerAccountRepository;
import server.persistence.StoredAccount;
import server.web.dto.AccountResponse;
import server.web.dto.CsrfResponse;
import server.web.dto.LoginRequest;
import server.web.dto.PasswordChangeRequest;
import server.web.dto.RegisterRequest;
import server.web.dto.SessionResponse;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Registration, login, logout, the signed-in account and password changes
 * ({@code /api/v1/auth}). Registration and login are limited per client address; logins
 * also go through the core's per-username lockout.
 */
@RestController
@RequestMapping(path = "/api/v1/auth", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Auth", description = "Accounts and sessions")
public class AuthController {

    private final AuthService auth;
    private final SessionService sessions;
    private final PasswordChangeService passwords;
    private final ServerAccountRepository accounts;
    private final RateLimiter loginLimiter;
    private final RateLimiter registerLimiter;
    private final CookieCsrfTokenRepository csrfTokens;
    private final CwcProperties.Web web;
    private final Clock clock;

    public AuthController(AuthService auth, SessionService sessions, PasswordChangeService passwords,
                          ServerAccountRepository accounts, @Qualifier("loginRateLimiter") RateLimiter loginRateLimiter,
                          @Qualifier("registerRateLimiter") RateLimiter registerRateLimiter,
                          CookieCsrfTokenRepository csrfTokens,
                          CwcProperties properties, Clock clock) {
        this.auth = auth;
        this.sessions = sessions;
        this.passwords = passwords;
        this.accounts = accounts;
        this.loginLimiter = loginRateLimiter;
        this.registerLimiter = registerRateLimiter;
        this.csrfTokens = csrfTokens;
        this.web = properties.getWeb();
        this.clock = clock;
    }

    @PostMapping("/register")
    @Operation(summary = "Register an account and sign in",
            description = "Admin accounts cannot be registered. Limited to 5 per hour per client address.",
            parameters = @Parameter(name = RequestClient.CLIENT_HEADER, in = ParameterIn.HEADER,
                    description = "\"desktop\" to get the token in the body instead of a cookie"))
    @ApiResponse(responseCode = "201", description = "Registered and signed in")
    @ApiResponse(responseCode = "400", description = "Invalid form")
    @ApiResponse(responseCode = "409", description = "The username is taken")
    @ApiResponse(responseCode = "429", description = "Too many registrations from this address")
    ResponseEntity<SessionResponse> register(@RequestBody RegisterRequest form, HttpServletRequest request,
                                             HttpServletResponse response) {
        try {
            registerLimiter.acquire(ClientAddressFilter.clientIp(request));
            InputRules.text("username", form.username());
            InputRules.text("firstName", form.firstName());
            InputRules.text("lastName", form.lastName());
            InputRules.text("email", form.email());
            Account account = userError(() -> auth.register(form.username(), form.accountType(), form.firstName(),
                    form.lastName(), form.email(), form.email(), form.password(), form.password()));
            StoredAccount stored = stored(account.getId())
                    .orElseThrow(() -> new IllegalStateException("A registered account was not found"));
            SessionResponse body = signIn(stored, request, response);
            return ResponseEntity.created(URI.create("/api/v1/auth/me")).body(body);
        } finally {
            clear(form.password());
        }
    }

    @PostMapping("/login")
    @Operation(summary = "Log in",
            description = "Wrong usernames and passwords give the same message. Five failures for a username "
                    + "within 15 minutes lock it for 15 minutes. Limited to 10 per minute per client address.",
            parameters = @Parameter(name = RequestClient.CLIENT_HEADER, in = ParameterIn.HEADER,
                    description = "\"desktop\" to get the token in the body instead of a cookie"))
    @ApiResponse(responseCode = "200", description = "Signed in")
    @ApiResponse(responseCode = "401", description = "Login refused (the message says why)")
    @ApiResponse(responseCode = "429", description = "Too many logins from this address")
    SessionResponse login(@RequestBody LoginRequest form, HttpServletRequest request, HttpServletResponse response) {
        try {
            loginLimiter.acquire(ClientAddressFilter.clientIp(request));
            if (!InputRules.isPlainText(form.username())) {
                // No account can have such a username (registration refuses it), and it must
                // not reach the logs: the same answer as for any unknown username.
                throw new ApiException(HttpStatus.UNAUTHORIZED, LoginResult.MSG_INVALID);
            }
            LoginResult result = auth.authenticate(form.username(), form.password());
            Optional<StoredAccount> stored = result.getAccount().flatMap(a -> stored(a.getId()));
            if (stored.isEmpty()) {
                throw new ApiException(HttpStatus.UNAUTHORIZED,
                        result.isSuccess() ? LoginResult.MSG_INVALID : result.message(clock.instant()));
            }
            return signIn(stored.get(), request, response);
        } finally {
            clear(form.password());
        }
    }

    @PostMapping("/logout")
    @Operation(summary = "Log out", description = "Ends this session.")
    @ApiResponse(responseCode = "204", description = "Logged out")
    ResponseEntity<Void> logout(@Parameter(hidden = true) @AuthenticationPrincipal CurrentSession session, HttpServletRequest request,
                                HttpServletResponse response) {
        sessions.close(session.sessionId());
        if (session.client() == ClientType.WEB) {
            response.addHeader(HttpHeaders.SET_COOKIE, sessionCookie("", Duration.ZERO).toString());
            csrfTokens.saveToken(null, request, response);
        }
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me")
    @Operation(summary = "The signed-in account")
    AccountResponse me(@Parameter(hidden = true) @AuthenticationPrincipal CurrentSession session) {
        return AccountResponse.of(session.accountId(), session.account());
    }

    @PostMapping("/password")
    @Operation(summary = "Change the password",
            description = "Signs out every other session of the account; this one stays signed in.")
    @ApiResponse(responseCode = "204", description = "Changed")
    @ApiResponse(responseCode = "400", description = "Wrong current password or invalid new password")
    ResponseEntity<Void> changePassword(@Parameter(hidden = true) @AuthenticationPrincipal CurrentSession session,
                                        @RequestBody PasswordChangeRequest form, HttpServletRequest request) {
        try {
            loginLimiter.acquire(ClientAddressFilter.clientIp(request));
            userError(() -> passwords.change(session, form.currentPassword(), form.newPassword()));
            return ResponseEntity.noContent().build();
        } finally {
            clear(form.currentPassword());
            clear(form.newPassword());
        }
    }

    @GetMapping("/csrf")
    @Operation(summary = "CSRF token for web clients",
            description = "Web (cookie) clients send it in X-CSRF-TOKEN with every state-changing request.")
    CsrfResponse csrf(@Parameter(hidden = true) CsrfToken token) {
        return new CsrfResponse(token.getHeaderName(), token.getToken());
    }

    private SessionResponse signIn(StoredAccount account, HttpServletRequest request, HttpServletResponse response) {
        ClientType client = RequestClient.of(request);
        IssuedSession issued = sessions.open(account, client, ClientAddressFilter.clientIp(request),
                request.getHeader(HttpHeaders.USER_AGENT));
        AccountResponse body = AccountResponse.of(account.id(), account.account());
        if (client == ClientType.DESKTOP) {
            return new SessionResponse(body, issued.token(), issued.expiresAt());
        }
        response.addHeader(HttpHeaders.SET_COOKIE,
                sessionCookie(issued.token(), sessions.absolute(ClientType.WEB)).toString());
        // A new CSRF token after signing in: the client fetches it from /csrf.
        csrfTokens.saveToken(null, request, response);
        return new SessionResponse(body, null, issued.expiresAt());
    }

    private ResponseCookie sessionCookie(String value, Duration maxAge) {
        return ResponseCookie.from(web.sessionCookieName(), value)
                .httpOnly(true)
                .secure(web.isSecureCookies())
                .sameSite("Lax")
                .path("/")
                .maxAge(maxAge)
                .build();
    }

    private Optional<StoredAccount> stored(String username) {
        return accounts.findUuid(username).flatMap(accounts::findActive);
    }

    /**
     * Runs a core call whose IllegalArgumentExceptions carry messages for the user.
     */
    private static <T> T userError(Supplier<T> call) {
        try {
            return call.get();
        } catch (IllegalArgumentException e) {
            HttpStatus status = Validation.MSG_ID_TAKEN.equals(e.getMessage())
                    ? HttpStatus.CONFLICT : HttpStatus.BAD_REQUEST;
            throw new ApiException(status, e.getMessage());
        }
    }

    private static void clear(char[] secret) {
        if (secret != null) {
            Arrays.fill(secret, '\0');
        }
    }
}
