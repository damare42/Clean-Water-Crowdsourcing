package server;

import model.Account;
import model.AccountType;
import model.Validation;
import model.persistence.SecurityLogRepository;
import model.security.PasswordHasher;
import model.security.SecurityEventType;
import model.service.AccountService;
import model.service.LoginResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import server.auth.SessionTokens;
import server.persistence.ServerAccountRepository;
import server.persistence.SessionRepository;
import server.support.ApiClient;
import server.support.ApiClient.Response;
import server.support.SettableClock;
import server.support.TestAddresses;

import java.io.ByteArrayInputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static server.support.ApiClient.json;

/**
 * The P4.1 acceptance scenarios, over real HTTP against the whole server. They run twice:
 * hermetically with in-memory storage ({@code AuthApiTest}, default build) and against
 * PostgreSQL ({@code AuthApiIT}, {@code -Pit}).
 */
@ExtendWith(OutputCaptureExtension.class)
abstract class AuthApiScenarios {

    /** Every client in a test class gets its own address, so per-address limits do not mix. */

    protected static final String PASSWORD = "Secret123";

    @LocalServerPort
    protected int port;
    @Autowired
    protected SettableClock clock;
    @Autowired
    protected AccountService accountService;
    @Autowired
    protected ServerAccountRepository accounts;
    @Autowired
    protected SessionRepository sessions;
    @Autowired
    protected SecurityLogRepository securityLog;
    @Autowired
    protected PasswordHasher hasher;

    /** Passwords and tokens used by the test, which must never appear in the output. */
    protected final List<String> secrets = new ArrayList<>();

    /** Empties all storage. */
    protected abstract void resetStorage();

    /** @return how many server events of this type are in the security log */
    protected abstract int countServerEvents(String type);

    /** Makes the storage fail (or not); false if the implementation cannot. */
    protected abstract boolean failStorage(boolean failing);

    @BeforeEach
    void startClean() {
        resetStorage();
        clock.set(SettableClock.START);
    }

    protected static String nextAddress() {
        return TestAddresses.next();
    }

    protected ApiClient browser() {
        return ApiClient.browser(port, nextAddress());
    }

    protected ApiClient desktop() {
        return ApiClient.desktop(port, nextAddress());
    }

    protected static String registration(String username, AccountType type, String password) {
        return json("username", username, "accountType", type == null ? null : type.name(), "firstName", "Alice",
                "lastName", "Smith", "email", username.toLowerCase() + "@example.org", "password", password);
    }

    /** Registers on the desktop client and keeps its token. */
    protected Response registerDesktop(ApiClient client, String username) {
        Response r = client.post("/api/v1/auth/register", registration(username, AccountType.User, PASSWORD));
        assertEquals(201, r.status(), r::toString);
        client.useToken(r.json().path("token").asString());
        secrets.add(client.token());
        return r;
    }

    protected Response login(ApiClient client, String username, String password) {
        Response r = client.post("/api/v1/auth/login", json("username", username, "password", password));
        if (r.status() == 200 && r.json().has("token")) {
            secrets.add(r.json().path("token").asString());
        }
        return r;
    }

    protected ApiClient loggedInDesktop(String username) {
        ApiClient client = desktop();
        Response r = login(client, username, PASSWORD);
        assertEquals(200, r.status(), r::toString);
        return client.useToken(r.json().path("token").asString());
    }

    protected static Account admin() {
        return Account.create(AccountType.Admin, "root", "Root", "Admin", "root@example.org");
    }

    // 1. Register, login, logout

    @Test
    void usernamesWithInvisibleCharactersAreRefusedButOldOnesStillSignIn() {
        for (String name : List.of("ro‮ot", "bo​b", "﻿eve", "jo‍hn")) {
            Response r = desktop().post("/api/v1/auth/register", json("username", name, "accountType", "User",
                    "firstName", "Alice", "lastName", "Smith", "email", "spoof@example.org", "password", PASSWORD));
            assertEquals(400, r.status(), r::toString);
            assertEquals(Validation.MSG_INVISIBLE_ID, r.detail());
            assertTrue(accounts.findUuid(name).isEmpty(), "nothing stored");
        }
        // An account created before the rule (e.g. imported) can still sign in.
        String old = "ma​x";
        accounts.add(Account.create(AccountType.User, old, "Old", "Name", "old@example.org"),
                hasher.hash(PASSWORD.toCharArray()));
        Response login = login(desktop(), old, PASSWORD);
        assertEquals(200, login.status(), login::toString);
        assertEquals(old, login.json().path("account").path("username").asString());
    }

    @Test
    void usernamesWithInvisibleLettersAndSymbolsAreRefusedButOldOnesStillWork() {
        // Hangul fillers, braille blank, grapheme joiner, variation selectors (also outside the BMP).
        for (String name : List.of("ab\u3164cd", "\u115F\u1160bob", "ab\uFFA0", "ab\u2800cd", "a\u034Fb",
                "ab\uFE0F", "ab\uDB40\uDD00", "ab\u180F")) {
            Response r = desktop().post("/api/v1/auth/register", json("username", name, "accountType", "User",
                    "firstName", "Alice", "lastName", "Smith", "email", "spoof@example.org", "password", PASSWORD));
            assertEquals(400, r.status(), r::toString);
            assertEquals(Validation.MSG_INVISIBLE_ID, r.detail());
            assertTrue(accounts.findUuid(name).isEmpty(), "nothing stored");
        }
        // An account created before the rule was widened signs in and edits its profile as before.
        String old = "ha\u3164na";
        accounts.add(Account.create(AccountType.User, old, "Old", "Name", "old@example.org"),
                hasher.hash(PASSWORD.toCharArray()));
        ApiClient client = loggedInDesktop(old);
        assertEquals(old, client.get("/api/v1/auth/me").json().path("username").asString());
        Response profile = client.patch("/api/v1/me", json("lastName", "Newer"));
        assertEquals(200, profile.status(), profile::toString);
        assertEquals(old, profile.json().path("username").asString());
    }

    @Test
    void desktopRegisterLoginLogout() {
        ApiClient first = desktop();
        Response registered = registerDesktop(first, "Alice");
        assertEquals("/api/v1/auth/me", registered.header("Location").orElseThrow());
        assertEquals("Alice", registered.json().path("account").path("username").asString());
        assertEquals("User", registered.json().path("account").path("accountType").asString());
        assertTrue(registered.setCookies().isEmpty(), "no cookies for the desktop app");
        assertTrue(SessionTokens.isWellFormed(first.token()));

        Response me = first.get("/api/v1/auth/me");
        assertEquals(200, me.status(), me::toString);
        assertEquals("alice@example.org", me.json().path("email").asString());
        assertEquals(registered.json().path("account").path("id").asString(), me.json().path("id").asString());
        assertEquals("[\"SUBMIT_SOURCE_REPORT\",\"VIEW_SOURCE_REPORTS\"]", me.json().path("permissions").toString());

        ApiClient second = loggedInDesktop("ALICE");
        assertNotEquals(first.token(), second.token());

        assertEquals(204, second.post("/api/v1/auth/logout", null).status());
        Response loggedOut = second.get("/api/v1/auth/me");
        assertEquals(401, loggedOut.status(), "logged-out token");
        assertEquals("You need to log in", loggedOut.detail());
        assertTrue(loggedOut.json().path("reason").isMissingNode(), "no reason for an ordinary logout");
        assertEquals(401, second.post("/api/v1/auth/logout", null).status());
        assertEquals(200, first.get("/api/v1/auth/me").status(), "other sessions stay");
    }

    @Test
    void webRegisterLoginLogoutWithCookieAndCsrf() {
        ApiClient browser = browser();
        browser.fetchCsrf();
        Response registered = browser.post("/api/v1/auth/register",
                registration("bob", AccountType.Worker, PASSWORD));
        assertEquals(201, registered.status(), registered::toString);
        assertFalse(registered.json().has("token"), "web clients never see the token");
        String sessionCookie = registered.setCookies().stream()
                .filter(c -> c.startsWith("__Host-cwc_session=")).findFirst().orElseThrow();
        assertTrue(sessionCookie.contains("HttpOnly"), sessionCookie);
        assertTrue(sessionCookie.contains("Secure"), sessionCookie);
        assertTrue(sessionCookie.contains("SameSite=Lax"), sessionCookie);
        assertTrue(sessionCookie.contains("Path=/"), sessionCookie);
        assertFalse(sessionCookie.toLowerCase().contains("domain="), sessionCookie);
        secrets.add(browser.cookies().get("__Host-cwc_session"));

        assertEquals(200, browser.get("/api/v1/auth/me").status());

        // The CSRF token was replaced at sign-in: the old one no longer works.
        Response staleCsrf = browser.post("/api/v1/auth/logout", null);
        assertEquals(403, staleCsrf.status(), staleCsrf::toString);
        browser.fetchCsrf();
        assertEquals(204, browser.post("/api/v1/auth/logout", null).status());
        assertFalse(browser.cookies().containsKey("__Host-cwc_session"), "the cookie is cleared");
        assertEquals(401, browser.get("/api/v1/auth/me").status());

        browser.fetchCsrf();
        Response again = login(browser, "BOB", PASSWORD);
        assertEquals(200, again.status(), again::toString);
        assertEquals("Worker", again.json().path("account").path("accountType").asString());
        assertEquals(200, browser.get("/api/v1/auth/me").status());
    }

    // 2. Wrong password: the generic message

    @Test
    void wrongPasswordAndUnknownUserGiveTheSameGenericMessage() {
        registerDesktop(desktop(), "alice");
        Response wrong = login(desktop(), "alice", "Wrong999");
        Response unknown = login(desktop(), "nobody", "Wrong999");
        assertEquals(401, wrong.status());
        assertEquals(401, unknown.status());
        assertEquals(LoginResult.MSG_INVALID, wrong.detail());
        assertEquals(wrong.body(), unknown.body(), "no difference between unknown ids and wrong passwords");
        assertEquals("application/problem+json", wrong.header("Content-Type").orElseThrow());
    }

    // 3. The 6th attempt after 5 failures is locked for 15 minutes

    @Test
    void fiveFailuresLockTheUsernameForFifteenMinutes() {
        registerDesktop(desktop(), "alice");
        ApiClient attacker = desktop();
        for (int i = 1; i <= 4; i++) {
            assertEquals(LoginResult.MSG_INVALID, login(attacker, "alice", "Wrong" + i + "xx").detail());
        }
        Response fifth = login(attacker, "alice", "Wrong5xx");
        assertEquals(401, fifth.status());
        assertEquals("Too many failed log-ins. Please try again in 15 minutes.", fifth.detail());

        // The 6th attempt, even with the right password and from another address, is refused.
        Response sixth = login(desktop(), "Alice", PASSWORD);
        assertEquals(401, sixth.status());
        assertEquals("Too many failed log-ins. Please try again in 15 minutes.", sixth.detail());

        clock.advance(Duration.ofMinutes(14));
        assertEquals("Too many failed log-ins. Please try again in 1 minute.",
                login(desktop(), "alice", PASSWORD).detail());
        clock.advance(Duration.ofMinutes(1));
        assertEquals(200, login(desktop(), "alice", PASSWORD).status(), "unlocked after 15 minutes");
    }

    // 4. The 11th login per minute from one address: 429 with Retry-After

    @Test
    void eleventhLoginPerMinuteFromOneAddressIsRateLimited() {
        ApiClient client = desktop();
        for (int i = 1; i <= 10; i++) {
            // Different (unknown) usernames, so the per-username lockout does not interfere.
            assertEquals(401, login(client, "ghost" + i, "Wrong999").status());
        }
        Response limited = login(client, "ghost11", "Wrong999");
        assertEquals(429, limited.status(), limited::toString);
        long retryAfter = Long.parseLong(limited.header("Retry-After").orElseThrow());
        assertTrue(retryAfter >= 1 && retryAfter <= 60, "Retry-After " + retryAfter);
        assertEquals("application/problem+json", limited.header("Content-Type").orElseThrow());
        assertEquals(429, login(client, "ghost12", "Wrong999").status());
        assertEquals(1, countServerEvents("RATE_LIMITED"), "one security log entry per episode");

        assertEquals(401, login(desktop(), "ghost13", "Wrong999").status(), "other addresses are not affected");

        clock.advance(Duration.ofSeconds(retryAfter));
        assertEquals(401, login(client, "ghost14", "Wrong999").status(), "allowed again after Retry-After");
    }

    @Test
    void sixthRegistrationPerHourFromOneAddressIsRateLimited() {
        ApiClient client = desktop();
        for (int i = 1; i <= 5; i++) {
            assertEquals(201, client.post("/api/v1/auth/register",
                    registration("user" + i, AccountType.User, PASSWORD)).status());
        }
        Response limited = client.post("/api/v1/auth/register", registration("user6", AccountType.User, PASSWORD));
        assertEquals(429, limited.status());
        assertTrue(Long.parseLong(limited.header("Retry-After").orElseThrow()) > 60);
        clock.advance(Duration.ofHours(1));
        assertEquals(201, client.post("/api/v1/auth/register",
                registration("user6", AccountType.User, PASSWORD)).status());
    }

    // 6. A password change revokes the other sessions

    @Test
    void passwordChangeSignsOutOtherSessions() {
        ApiClient a = desktop();
        registerDesktop(a, "alice");
        ApiClient b = loggedInDesktop("alice");
        ApiClient web = browser();
        web.fetchCsrf();
        assertEquals(200, login(web, "alice", PASSWORD).status());
        web.fetchCsrf();
        assertEquals(200, web.get("/api/v1/auth/me").status());

        Response wrong = a.post("/api/v1/auth/password", json("currentPassword", "Nope1234", "newPassword", "Better456"));
        assertEquals(400, wrong.status());
        assertEquals("The current password is not correct", wrong.detail());
        Response invalid = a.post("/api/v1/auth/password", json("currentPassword", PASSWORD, "newPassword", "x"));
        assertEquals(400, invalid.status());
        assertEquals(Validation.MSG_INVALID_PASSWORD, invalid.detail());
        assertEquals(200, b.get("/api/v1/auth/me").status(), "failed changes revoke nothing");

        int logins = securityLog.countAfter(SecurityEventType.LOGIN_SUCCESS, "alice", Instant.EPOCH);
        Response changed = a.post("/api/v1/auth/password",
                json("currentPassword", PASSWORD, "newPassword", "Better456"));
        assertEquals(204, changed.status(), changed::toString);
        assertEquals(200, a.get("/api/v1/auth/me").status(), "this session stays");
        Response revoked = b.get("/api/v1/auth/me");
        assertEquals(401, revoked.status(), "other desktop session revoked");
        assertEquals("The password was changed. Please sign in again with the new password.", revoked.detail());
        assertEquals("password_changed", revoked.json().path("reason").asString());
        assertEquals(401, web.get("/api/v1/auth/me").status(), "web session revoked");
        UUID id = accounts.findUuid("alice").orElseThrow();
        assertEquals(1, sessions.countForAccount(id));
        assertEquals(1, countServerEvents("PASSWORD_CHANGED"));
        assertEquals(logins, securityLog.countAfter(SecurityEventType.LOGIN_SUCCESS, "alice", Instant.EPOCH),
                "checking the current password is not a login");

        assertEquals(401, login(desktop(), "alice", PASSWORD).status(), "old password");
        assertEquals(200, login(desktop(), "alice", "Better456").status(), "new password");
    }

    // 7. Ban and delete revoke the sessions

    @Test
    void banRevokesSessionsAtOnce() {
        ApiClient alice = desktop();
        registerDesktop(alice, "alice");
        ApiClient again = loggedInDesktop("alice");
        UUID id = accounts.findUuid("alice").orElseThrow();
        assertEquals(2, sessions.countForAccount(id));

        accountService.setBanned(admin(), "alice", true);

        assertEquals(0, sessions.countForAccount(id), "ban deletes the sessions");
        Response refused = alice.get("/api/v1/auth/me");
        assertEquals(401, refused.status());
        assertEquals(LoginResult.MSG_BANNED, refused.detail(), "the revoked token is told why");
        assertEquals("banned", refused.json().path("reason").asString());
        assertEquals(401, again.get("/api/v1/auth/me").status());
        assertEquals(LoginResult.MSG_BANNED, login(desktop(), "alice", PASSWORD).detail());

        accountService.setBanned(admin(), "alice", false);
        Response afterUnban = alice.get("/api/v1/auth/me");
        assertEquals(401, afterUnban.status(), "an old token stays invalid after the ban is lifted");
        assertEquals("You need to log in", afterUnban.detail(), "but is no longer told it is banned");
        assertEquals(200, login(desktop(), "alice", PASSWORD).status());
    }

    @Test
    void deleteRevokesSessionsAndFreesTheUsername() {
        ApiClient alice = desktop();
        Response registered = registerDesktop(alice, "alice");
        UUID id = accounts.findUuid("alice").orElseThrow();

        accountService.deleteAccount(admin(), "alice");

        assertEquals(0, sessions.countForAccount(id));
        Response refused = alice.get("/api/v1/auth/me");
        assertEquals(401, refused.status());
        assertEquals("This account was deleted.", refused.detail());
        assertEquals("deleted", refused.json().path("reason").asString());
        assertEquals(LoginResult.MSG_INVALID, login(desktop(), "alice", PASSWORD).detail());

        ApiClient newcomer = desktop();
        Response reused = registerDesktop(newcomer, "Alice");
        assertNotEquals(registered.json().path("account").path("id").asString(),
                reused.json().path("account").path("id").asString(), "a new account gets a new id");
        assertEquals(401, alice.get("/api/v1/auth/me").status());
        assertEquals(200, newcomer.get("/api/v1/auth/me").status());
    }

    // 8. Tokens: only the hash is stored; each kind only works its own way

    @Test
    void onlyTheTokenHashIsStored() {
        ApiClient alice = desktop();
        registerDesktop(alice, "alice");
        assertTrue(sessions.findByTokenHash(SessionTokens.hash(alice.token())).isPresent());
        assertRawTokenNotStored(alice.token());
    }

    /** Checks that the raw token is nowhere in storage. */
    protected abstract void assertRawTokenNotStored(String token);

    @Test
    void webTokensOnlyWorkAsCookiesAndDesktopTokensOnlyAsBearer() {
        ApiClient web = browser();
        web.fetchCsrf();
        web.post("/api/v1/auth/register", registration("webby", AccountType.User, PASSWORD));
        String webToken = web.cookies().get("__Host-cwc_session");
        secrets.add(webToken);
        ApiClient desk = desktop();
        registerDesktop(desk, "desky");

        assertEquals(401, desktop().useToken(webToken).get("/api/v1/auth/me").status(), "web token as Bearer");
        assertEquals(401, browser().get("/api/v1/auth/me", "Cookie", "__Host-cwc_session=" + desk.token()).status(),
                "desktop token as cookie");
        // A cookie never authenticates a request marked as desktop (which needs no CSRF token).
        assertEquals(401, desktop().get("/api/v1/auth/me", "Cookie", "__Host-cwc_session=" + webToken).status());
        assertEquals(401, desktop().useToken("not-a-token").get("/api/v1/auth/me").status());
        assertEquals(401, desktop().get("/api/v1/auth/me", "Authorization", "Basic YWxpY2U6U2VjcmV0MTIz").status());
    }

    @Test
    void sessionsExpireWhenIdleAndAtTheirAbsoluteEnd() {
        ApiClient web = browser();
        web.fetchCsrf();
        web.post("/api/v1/auth/register", registration("webby", AccountType.User, PASSWORD));
        clock.advance(Duration.ofMinutes(29));
        assertEquals(200, web.get("/api/v1/auth/me").status());
        clock.advance(Duration.ofMinutes(29));
        assertEquals(200, web.get("/api/v1/auth/me").status(), "use extends the idle limit");
        clock.advance(Duration.ofMinutes(31));
        assertEquals(401, web.get("/api/v1/auth/me").status(), "30 minutes idle");

        ApiClient desk = desktop();
        registerDesktop(desk, "desky");
        for (int i = 0; i < 2; i++) {
            clock.advance(Duration.ofDays(13));
            assertEquals(200, desk.get("/api/v1/auth/me").status());
        }
        clock.advance(Duration.ofDays(4));
        assertEquals(401, desk.get("/api/v1/auth/me").status(), "30 days absolute");
    }

    // 10. Security headers and CSRF

    @Test
    void securityHeadersAreOnEveryResponse() {
        ApiClient desk = desktop();
        List<Response> responses = new ArrayList<>();
        responses.add(registerDesktop(desk, "alice"));                                     // 201
        responses.add(desk.get("/api/v1/auth/me"));                                        // 200
        responses.add(desktop().get("/api/v1/auth/me"));                                   // 401
        responses.add(browser().post("/api/v1/auth/login", json("username", "a", "password", "b"))); // 403 CSRF
        responses.add(desk.get("/api/v1/nothing-here"));                                   // 404
        responses.add(desk.send("DELETE", "/api/v1/auth/me", null));                       // 405
        responses.add(desk.post("/api/v1/auth/password", "{not json"));                    // 400
        responses.add(desk.post("/api/v1/auth/password", "{\"x\":\"" + "a".repeat(20_000) + "\"}")); // 413
        responses.add(desktop().get("/actuator/health/liveness"));                         // 200
        responses.add(desktop().get("/"));                                                 // 401
        ApiClient limited = desktop();
        for (int i = 0; i < 11; i++) {
            responses.add(login(limited, "ghost" + i, "Wrong999"));                         // 401 ... 429
        }
        assertEquals(429, responses.get(responses.size() - 1).status());
        responses.add(desk.post("/api/v1/auth/logout", null));                             // 204
        // Rejected by the request firewall before the security filters run: still the headers.
        for (String path : List.of("/api/v1/auth//me", "/api/v1/auth/me;x=1", "/api/v1/./auth/me")) {
            Response rejected = desktop().get(path);
            assertEquals(400, rejected.status(), path + " " + rejected);
            assertEquals("application/problem+json", rejected.header("Content-Type").orElse(""), path);
            responses.add(rejected);
        }
        // Refused by the body size limit, the very first filter: still the headers.
        responses.add(desktop().sendChunked("POST", "/api/v1/auth/login", () -> new ByteArrayInputStream(
                ("u=" + "a".repeat(40_000)).getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                "Content-Type", "application/x-www-form-urlencoded"));                        // 413

        for (Response r : responses) {
            String where = r.status() + " " + r.body();
            String csp = r.header("Content-Security-Policy").orElse("");
            assertTrue(csp.contains("default-src 'none'") && csp.contains("frame-ancestors 'none'")
                    && csp.contains("object-src 'none'") && csp.contains("base-uri 'none'"), where + " CSP " + csp);
            assertEquals("nosniff", r.header("X-Content-Type-Options").orElse(""), where);
            assertEquals("same-origin", r.header("Referrer-Policy").orElse(""), where);
            assertEquals("DENY", r.header("X-Frame-Options").orElse(""), where);
            assertEquals("geolocation=(self), camera=(), microphone=()", r.header("Permissions-Policy").orElse(""),
                    where);
            assertTrue(r.header("Strict-Transport-Security").orElse("").startsWith("max-age=31536000"), where);
            assertTrue(r.header("Cache-Control").orElse("").contains("no-store"), where);
        }
        assertEquals(List.of(201, 200, 401, 403, 404, 405, 400, 413, 200, 401),
                responses.subList(0, 10).stream().map(Response::status).toList());
    }

    @Test
    void csrfIsEnforcedForCookieSessionsOnly() {
        ApiClient web = browser();
        assertEquals(403, web.post("/api/v1/auth/register", registration("webby", AccountType.User, PASSWORD))
                .status(), "even registration needs the token on the web");
        web.fetchCsrf();
        assertEquals(201, web.post("/api/v1/auth/register", registration("webby", AccountType.User, PASSWORD))
                .status());
        String profile = json("phone", "555-0100");

        web.forgetCsrf();
        Response missing = web.patch("/api/v1/me", profile);
        assertEquals(403, missing.status());
        assertEquals("The CSRF token is missing or not valid", missing.detail());
        Response forged = web.patch("/api/v1/me", profile, "X-CSRF-TOKEN", "forged");
        assertEquals(403, forged.status());
        String token = web.fetchCsrf();
        web.forgetCsrf();
        Response inQuery = web.patch("/api/v1/me?_csrf=" + java.net.URLEncoder.encode(token,
                java.nio.charset.StandardCharsets.UTF_8), profile);
        assertEquals(403, inQuery.status(), "the CSRF token is only accepted from the header");
        web.fetchCsrf();
        Response ok = web.patch("/api/v1/me", profile);
        assertEquals(200, ok.status(), ok::toString);
        assertEquals("555-0100", ok.json().path("phone").asString());

        ApiClient desk = desktop();
        registerDesktop(desk, "desky");
        assertEquals(200, desk.patch("/api/v1/me", profile).status(), "Bearer requests need no CSRF token");
    }

    @Test
    void aCsrfTokenThatDoesNotDecodeIsAnOrdinaryRefusal(CapturedOutput output) {
        ApiClient web = browser();
        String real = web.fetchCsrf();
        web.forgetCsrf();
        // A masked token is base64url(key || (token XOR key)) with a 36-byte token. Both values
        // have the right length, but un-masking gives bytes that are not UTF-8 (the first byte
        // gets its high bit set), which Spring reports with an IllegalArgumentException.
        byte[] masked = new byte[72];
        new java.util.Random(47).nextBytes(masked);
        masked[0] = 0;
        masked[36] = (byte) 0xFF;
        String random = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(masked);
        // Changing the first character flips the high bit of the first key byte: 'A' (0) for
        // a character of value 32 or more, '_' (63) otherwise.
        int first = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".indexOf(real.charAt(0));
        String altered = (first >= 32 ? "A" : "_") + real.substring(1);
        for (String token : List.of(random, altered)) {
            Response r = web.post("/api/v1/auth/login", json("username", "nobody", "password", PASSWORD),
                    "X-CSRF-TOKEN", token);
            assertEquals(403, r.status(), r::toString);
            assertEquals("application/problem+json", r.header("Content-Type").orElse(""), r::toString);
            assertEquals("The CSRF token is missing or not valid", r.detail());
        }
        assertFalse(output.getAll().contains("Decoding failed"), output::getAll);
        assertFalse(output.getAll().lines().anyMatch(line -> line.contains(" ERROR ")), output::getAll);
        web.fetchCsrf();
        assertEquals(401, web.post("/api/v1/auth/login", json("username", "nobody", "password", PASSWORD))
                .status(), "the real token still works");
    }

    @Test
    void aCsrfTokenStaysValidWhileTheBrowserMakesOtherRequests() {
        ApiClient web = browser();
        web.fetchCsrf();
        assertEquals(201, web.post("/api/v1/auth/register", registration("pagey", AccountType.User, PASSWORD))
                .status());
        web.fetchCsrf();
        // A web page reads data (and loads its files) between getting the token and using it.
        for (String path : List.of("/api/v1/auth/me", "/api/v1/source-reports?limit=5", "/api/v1/auth/me")) {
            Response read = web.get(path);
            assertEquals(200, read.status(), read::toString);
            assertTrue(read.setCookies().stream().noneMatch(c -> c.startsWith("__Host-cwc_csrf=")),
                    path + " leaves the CSRF cookie alone: " + read.setCookies());
        }
        Response changed = web.patch("/api/v1/me", json("phone", "555-0101"));
        assertEquals(200, changed.status(), changed::toString);
        assertEquals(204, web.post("/api/v1/auth/logout", null).status(), "the same token still works");
    }

    // Errors and validation

    @Test
    void errorsAreProblemDetailsWithoutInternals() {
        ApiClient desk = desktop();
        registerDesktop(desk, "alice");
        List<Response> errors = List.of(
                desk.post("/api/v1/auth/password", "{not json"),
                desk.post("/api/v1/auth/password", json("currentPassword", PASSWORD, "newPassword", "Better456",
                        "extra", "field")),
                desk.post("/api/v1/auth/register", "{\"username\":\"bob\",\"accountType\":\"user\"}"),
                desk.post("/api/v1/auth/register", "{\"username\":\"bob\",\"accountType\":0}"),
                desk.post("/api/v1/auth/register", "{\"username\":[1,2]}"),
                desk.post("/api/v1/auth/login", "{\"username\":\"a\"} trailing"),
                desk.patch("/api/v1/me", "{\"phone\":5}"),
                desk.patch("/api/v1/me", "{\"phone\":true}"),
                desk.patch("/api/v1/me", "{\"phone\":\"1\",\"phone\":\"2\"}"),
                desk.get("/api/v1/nothing"),
                desk.send("PUT", "/api/v1/auth/login", "{}"));
        for (Response r : errors) {
            assertTrue(r.status() >= 400 && r.status() < 500, r::toString);
            assertEquals("application/problem+json", r.header("Content-Type").orElseThrow(), r::toString);
            assertEquals(r.status(), r.json().path("status").asInt(), r::toString);
            assertNoInternals(r);
        }
        assertEquals(List.of(400, 400, 400, 400, 400, 400, 400, 400, 400, 404, 405),
                errors.stream().map(Response::status).toList());
        assertEquals(server.web.ApiExceptionHandler.MSG_NOT_FOUND, errors.get(9).detail(), "the path is not echoed");
        assertEquals("", desk.get("/api/v1/auth/me").json().path("phone").asString(), "nothing was changed");

        if (failStorage(true)) {
            try {
                Response broken = desk.get("/api/v1/auth/me");
                assertEquals(500, broken.status());
                assertEquals("An unexpected error occurred", broken.detail());
                assertNoInternals(broken);
                assertFalse(broken.body().contains("simulated"), broken::toString);
            } finally {
                failStorage(false);
            }
        }
    }

    private static void assertNoInternals(Response r) {
        String body = r.body();
        for (String internal : List.of("Exception", "\tat ", "at server.", "at org.", "tools.jackson", "trace",
                "java.")) {
            assertFalse(body.contains(internal), () -> "'" + internal + "' in " + body);
        }
    }

    @Test
    void registrationUsesTheCoreValidationRules() {
        assertEquals(Validation.MSG_INVALID_ID, register(registration("a", AccountType.User, PASSWORD)).detail());
        assertEquals(Validation.MSG_INVALID_ID, register(registration("has space", AccountType.User, PASSWORD)).detail());
        assertEquals(Validation.MSG_INVALID_PASSWORD, register(registration("alice", AccountType.User, "short")).detail());
        assertEquals(Validation.MSG_INVALID_PASSWORD,
                register(registration("alice", AccountType.User, "not alphanumeric!")).detail());
        assertEquals(Validation.MSG_ACCOUNT_TYPE_REQUIRED, register(registration("alice", null, PASSWORD)).detail());
        assertEquals(model.service.AuthService.MSG_ACCOUNT_TYPE_NOT_ALLOWED,
                register(registration("alice", AccountType.Admin, PASSWORD)).detail(), "never Admin");
        assertEquals(Validation.MSG_INVALID_EMAIL, register(json("username", "alice", "accountType", "User",
                "firstName", "Alice", "lastName", "Smith", "email", "not-an-email", "password", PASSWORD)).detail());
        assertEquals(Validation.MSG_INVALID_NAME, register(json("username", "alice", "accountType", "User",
                "firstName", "Al1ce", "lastName", "Smith", "email", "a@example.org", "password", PASSWORD)).detail());
        assertEquals("username must be at most 200 characters",
                register(registration("a".repeat(201), AccountType.User, PASSWORD)).detail());
        assertEquals("username must not contain control characters",
                register(registration("al\u0000ice", AccountType.User, PASSWORD)).detail());

        assertEquals(201, register(registration("Alice", AccountType.Manager, PASSWORD)).status());
        Response taken = register(json("username", " alice ", "accountType", "User", "firstName", "Al",
                "lastName", "Ice", "email", "other@example.org", "password", PASSWORD));
        assertEquals(409, taken.status());
        assertEquals(Validation.MSG_ID_TAKEN, taken.detail());
        assertFalse(accounts.existsByType(AccountType.Admin));
        assertEquals("Alice", accounts.findById("ALICE").orElseThrow().getId());
    }

    /** Registers from a new address each time (registrations are limited per address). */
    private Response register(String body) {
        return desktop().post("/api/v1/auth/register", body);
    }

    @Test
    void profileUpdateUsesTheCoreRules() {
        ApiClient desk = desktop();
        registerDesktop(desk, "alice");
        Response bad = desk.patch("/api/v1/me", json("email", "nope"));
        assertEquals(400, bad.status());
        assertEquals(Validation.MSG_INVALID_EMAIL, bad.detail());
        Response ok = desk.patch("/api/v1/me", json("firstName", "Alicia", "address", "1 Main St"));
        assertEquals(200, ok.status(), ok::toString);
        assertEquals("Alicia", desk.get("/api/v1/auth/me").json().path("firstName").asString());
        assertEquals("Smith", ok.json().path("lastName").asString(), "missing fields keep their value");
        assertEquals("1 Main St", ok.json().path("address").asString());
    }

    @Test
    void bodiesOverSixteenKilobytesAreRefused() {
        ApiClient desk = desktop();
        registerDesktop(desk, "alice");
        String big = json("firstName", "a".repeat(17 * 1024));
        Response declared = desk.patch("/api/v1/me", big);
        assertEquals(413, declared.status());
        Response chunked = desk.sendChunked("PATCH", "/api/v1/me",
                () -> new ByteArrayInputStream(big.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                "Content-Type", "application/json");
        assertEquals(413, chunked.status(), chunked::toString);
        assertEquals("Smith", desk.get("/api/v1/auth/me").json().path("lastName").asString());
    }

    @Test
    void healthIsOpen() {
        Response live = desktop().get("/actuator/health/liveness");
        assertEquals(200, live.status());
        assertEquals("{\"status\":\"UP\"}", live.body());
        assertEquals(200, desktop().get("/actuator/health/readiness").status());
        assertEquals(401, desktop().get("/actuator/env").status(), "nothing else of actuator");
    }

    @Test
    void formAndChunkedBodiesOverTheLimitAreRefusedBeforeAnythingReadsThem() {
        ApiClient desk = desktop();
        registerDesktop(desk, "alice");
        String form = "phone=" + "1".repeat(40_000);
        for (String method : List.of("PATCH", "DELETE", "POST", "PUT")) {
            for (String path : List.of("/api/v1/me", "/api/v1/auth/login")) {
                Response r = desk.sendChunked(method, path, () -> new ByteArrayInputStream(
                        form.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                        "Content-Type", "application/x-www-form-urlencoded");
                assertEquals(413, r.status(), method + " " + path + " " + r);
                assertEquals("application/problem+json", r.header("Content-Type").orElse(""));
            }
        }
        Response browserLogin = browser().sendChunked("POST", "/api/v1/auth/login", () -> new ByteArrayInputStream(
                form.getBytes(java.nio.charset.StandardCharsets.UTF_8)), "Content-Type",
                "application/x-www-form-urlencoded");
        assertEquals(413, browserLogin.status(), "not a 500 from parsing the form for a CSRF parameter");
        assertEquals("", desk.get("/api/v1/auth/me").json().path("phone").asString());
    }

    @Test
    void usernamesThatCannotExistGetTheGenericAnswerAndStayOutOfTheLog(CapturedOutput output) {
        registerDesktop(desktop(), "alice");
        Response injected = login(desktop(), "alice\n2026-03-01T10:00:00Z  INFO FORGED Logged in admin", "Wrong999");
        assertEquals(401, injected.status());
        assertEquals(LoginResult.MSG_INVALID, injected.detail());
        Response tooLong = login(desktop(), "a".repeat(201), "Wrong999");
        assertEquals(LoginResult.MSG_INVALID, tooLong.detail());
        assertFalse(output.getAll().contains("FORGED"), "the username reached the log");
        assertEquals(200, login(desktop(), "alice", PASSWORD).status(), "no lockout for alice either");
    }

    @Test
    void wrongCurrentPasswordsCountTowardsTheLockout() {
        ApiClient alice = desktop();
        registerDesktop(alice, "alice");
        for (int i = 1; i <= 4; i++) {
            assertEquals("The current password is not correct", alice.post("/api/v1/auth/password",
                    json("currentPassword", "Guess" + i + "xx", "newPassword", "Better456")).detail());
        }
        Response fifth = alice.post("/api/v1/auth/password", json("currentPassword", "Guess5xx", "newPassword",
                "Better456"));
        assertEquals(400, fifth.status());
        assertEquals("Too many failed log-ins. Please try again in 15 minutes.", fifth.detail());
        assertEquals("Too many failed log-ins. Please try again in 15 minutes.",
                login(desktop(), "alice", PASSWORD).detail(), "the account is locked for logins too");
        assertEquals(200, alice.get("/api/v1/auth/me").status(), "the session itself stays");
    }

    // 9 (second half). Logs never contain passwords or tokens

    @Test
    void logsNeverContainPasswordsOrTokens(CapturedOutput output) {
        ApiClient desk = desktop();
        registerDesktop(desk, "alice");
        secrets.add(PASSWORD);
        login(desktop(), "alice", "Wrong4321");
        secrets.add("Wrong4321");
        loggedInDesktop("alice");
        desk.post("/api/v1/auth/password", json("currentPassword", "Bad00000", "newPassword", "Better456"));
        secrets.add("Bad00000");
        desk.post("/api/v1/auth/password", json("currentPassword", PASSWORD, "newPassword", "Better456"));
        secrets.add("Better456");
        ApiClient web = browser();
        web.fetchCsrf();
        login(web, "alice", "Better456");
        secrets.add(web.cookies().get("__Host-cwc_session"));
        web.fetchCsrf();
        web.post("/api/v1/auth/logout", null);
        desk.post("/api/v1/auth/logout", null);

        assertTrue(output.getAll().contains("Opened desktop session"), "the server log was captured");
        for (String secret : secrets) {
            assertFalse(secret == null || secret.isEmpty());
            assertFalse(output.getAll().contains(secret), "a secret is in the log");
        }
    }
}
