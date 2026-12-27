package server.web;

import model.Account;
import model.AccountType;
import model.Validation;
import model.WaterSourceType;
import model.service.AccountService;
import model.service.AuthService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import server.auth.PasswordChangeService;
import server.support.ApiClient;
import server.support.ApiClient.Response;
import server.support.HermeticServerTest;
import server.support.InMemoryServerAccountRepository;
import server.support.InMemoryServerEventLog;
import server.support.InMemoryServerPurityReportRepository;
import server.support.InMemoryServerReportRepository;
import server.support.InMemorySessionRepository;
import server.support.InMemoryStorageConfiguration;
import server.support.SettableClock;
import server.support.TestAddresses;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static server.support.ApiClient.json;

/**
 * The web client's pages (P4.7a) over real HTTP with in-memory storage: who is sent to the
 * sign-in page and why, the role matrix, error pages, the security headers and the markup
 * rules the Content-Security-Policy relies on. The browser behaviour itself is tested by
 * web-e2e (Playwright).
 */
@HermeticServerTest
class WebPagesTest {

    private static final String PASSWORD = "Secret123";
    private static final String HTML = "text/html";
    private static final List<String> PAGES = List.of("/map", "/reports/source", "/reports/source/1",
            "/reports/source/new", "/reports/purity", "/reports/purity/1", "/reports/purity/new", "/history",
            "/profile", "/admin/accounts", "/admin/security-log");

    @LocalServerPort
    int port;
    @Autowired
    SettableClock clock;
    @Autowired
    AuthService auth;
    @Autowired
    AccountService accountService;
    @Autowired
    InMemorySessionRepository memorySessions;
    @Autowired
    InMemoryServerAccountRepository memoryAccounts;
    @Autowired
    InMemoryStorageConfiguration.ResettableSecurityLogRepository memoryLog;
    @Autowired
    InMemoryServerEventLog memoryEvents;
    @Autowired
    InMemoryServerReportRepository memorySourceReports;
    @Autowired
    InMemoryServerPurityReportRepository memoryPurityReports;

    /** Empty storage, then report #1 of each kind (filed by a desktop Manager), for PAGES. */
    @BeforeEach
    void startClean() {
        memorySessions.clear();
        memoryAccounts.clear();
        memoryLog.clear();
        memoryEvents.clear();
        memorySourceReports.clear();
        memoryPurityReports.clear();
        clock.set(SettableClock.START);
        ApiClient seeder = ApiClient.desktop(port, TestAddresses.next());
        Response r = seeder.post("/api/v1/auth/register", json("username", "seeder", "accountType", "Manager",
                "firstName", "Sam", "lastName", "Seeder", "email", "seeder@example.org", "password", PASSWORD));
        assertEquals(201, r.status(), r::toString);
        seeder.useToken(r.json().path("token").asString());
        assertEquals(201, seeder.post("/api/v1/source-reports", json("latitude", 33.75, "longitude", -84.39,
                "waterType", "Well", "waterCondition", "Potable")).status());
        assertEquals(201, seeder.post("/api/v1/purity-reports", json("latitude", 33.75, "longitude", -84.39,
                "overallCondition", "Safe", "virusPpm", 1.5, "contaminantPpm", 2.5)).status());
    }

    private ApiClient browser() {
        return ApiClient.browser(port, TestAddresses.next());
    }

    private static Response page(ApiClient client, String path) {
        return client.get(path, "Accept", HTML);
    }

    /** A browser signed in to a new account of this type. */
    private ApiClient signedIn(String username, AccountType type) {
        ApiClient web = browser();
        web.fetchCsrf();
        Response r;
        if (type == AccountType.Admin) {
            auth.createFirstAdministrator(username, "Root", "Admin", "root@example.org", "root@example.org",
                    PASSWORD.toCharArray(), PASSWORD.toCharArray());
            r = web.post("/api/v1/auth/login", json("username", username, "password", PASSWORD));
            assertEquals(200, r.status(), r::toString);
        } else {
            r = web.post("/api/v1/auth/register", json("username", username, "accountType", type.name(),
                    "firstName", "Alice", "lastName", "Smith", "email", username + "@example.org",
                    "password", PASSWORD));
            assertEquals(201, r.status(), r::toString);
        }
        web.fetchCsrf();
        return web;
    }

    private int permissionDenials() {
        return (int) memoryLog.findNewestFirst(100_000).stream()
                .filter(e -> e.type().name().equals("PERMISSION_DENIED")).count();
    }

    @Test
    void signedOutVisitorsAreSentToTheSignInPage() {
        ApiClient web = browser();
        for (String path : PAGES) {
            Response r = page(web, path);
            assertEquals(302, r.status(), path);
            assertEquals("/signin", r.header("Location").orElseThrow(), path);
        }
        Response home = page(web, "/");
        assertEquals(302, home.status());
        assertTrue(home.header("Location").orElseThrow().endsWith("/signin"), home.headers().toString());

        assertEquals(200, page(web, "/signin").status());
        assertEquals(200, page(web, "/register").status());
        // The privacy notice without the operator's settings says what it does not know.
        Response privacy = page(web, "/privacy");
        assertEquals(200, privacy.status());
        String text = privacy.body().replaceAll("\\s+", " ");
        assertTrue(text.contains("The operator of this site has not named themselves here yet"), text);
        assertTrue(text.contains("Backups may exist; the operator has not stated how long they and their copies are kept."),
                text);
        assertTrue(text.contains("may keep an access log of the requests, with your internet address; the operator has "
                + "not stated what it keeps or for how long."), text);
        assertTrue(text.contains("<strong id=\"tile-host\">tile.openstreetmap.org</strong>"), text);
        assertTrue(text.contains("The operator has not stated how long this log is kept."), text);
        // The API still answers with a problem, and the desktop app is never redirected.
        Response api = web.get("/api/v1/source-reports");
        assertEquals(401, api.status());
        assertTrue(api.header("Content-Type").orElseThrow().startsWith("application/problem+json"), api::toString);
        Response desktop = ApiClient.desktop(port, TestAddresses.next()).get("/");
        assertEquals(401, desktop.status(), desktop::toString);
    }

    @Test
    void anEndedSessionIsExplainedOnTheSignInPage() {
        ApiClient web = signedIn("idler", AccountType.User);
        assertEquals(200, page(web, "/map").status());
        clock.advance(Duration.ofMinutes(31));
        Response expired = page(web, "/map");
        assertEquals(302, expired.status());
        assertEquals("/signin?reason=expired", expired.header("Location").orElseThrow());

        ApiClient banned = signedIn("banny", AccountType.User);
        Account admin = Account.create(AccountType.Admin, "root", "Root", "Admin", "root@example.org");
        accountService.setBanned(admin, "banny", true);
        Response r = page(banned, "/reports/source");
        assertEquals(302, r.status());
        assertEquals("/signin?reason=banned", r.header("Location").orElseThrow());

        Response notice = page(browser(), "/signin?reason=banned");
        assertTrue(notice.body().contains("role=\"alert\""), notice::toString);
        // Only known reasons are shown: anything else is not echoed.
        Response unknown = page(browser(), "/signin?reason=%3Cb%3Ehello%3C%2Fb%3E");
        assertEquals(200, unknown.status());
        assertFalse(unknown.body().contains("hello"), unknown::toString);
    }

    @Test
    void everyPageFollowsThePermissionMatrix() {
        Map<AccountType, List<String>> allowed = new LinkedHashMap<>();
        allowed.put(AccountType.User, List.of("/map", "/reports/source", "/reports/source/1", "/reports/source/new",
                "/profile"));
        allowed.put(AccountType.Worker, List.of("/map", "/reports/source", "/reports/source/1", "/reports/source/new",
                "/reports/purity", "/reports/purity/1", "/reports/purity/new", "/profile"));
        allowed.put(AccountType.Manager, List.of("/map", "/reports/source", "/reports/source/1", "/reports/source/new",
                "/reports/purity", "/reports/purity/1", "/reports/purity/new", "/history", "/profile"));
        allowed.put(AccountType.Admin, List.of("/map", "/reports/source", "/reports/source/1", "/profile",
                "/admin/accounts", "/admin/security-log"));

        for (Map.Entry<AccountType, List<String>> entry : allowed.entrySet()) {
            AccountType type = entry.getKey();
            ApiClient web = signedIn(type.name().toLowerCase(), type);
            for (String path : PAGES) {
                int denials = permissionDenials();
                Response r = page(web, path);
                if (entry.getValue().contains(path)) {
                    assertEquals(200, r.status(), type + " " + path);
                    assertEquals(denials, permissionDenials(), type + " " + path);
                } else {
                    assertEquals(403, r.status(), type + " " + path);
                    assertTrue(r.header("Content-Type").orElseThrow().startsWith(HTML), type + " " + path);
                    assertTrue(r.body().contains("Your account type may not see this page."), r::toString);
                    assertTrue(permissionDenials() >= denials, type + " " + path);
                }
            }
            // The navigation shows exactly the allowed list pages.
            String map = page(web, "/map").body();
            assertEquals(entry.getValue().contains("/reports/purity"), map.contains("href=\"/reports/purity\""), type::name);
            assertEquals(entry.getValue().contains("/history"), map.contains("href=\"/history\""), type::name);
            assertEquals(entry.getValue().contains("/admin/accounts"), map.contains("href=\"/admin/accounts\""), type::name);
            assertEquals(entry.getValue().contains("/admin/security-log"), map.contains("href=\"/admin/security-log\""),
                    type::name);
            // The username in the header is isolated from the text around it.
            assertTrue(map.contains("<bdi>" + type.name().toLowerCase() + "</bdi>"), type::name);
            // Signed in, the sign-in pages lead to the map.
            assertEquals("/map", page(web, "/signin").header("Location").orElseThrow().replaceAll("^https?://[^/]+", ""));
        }
        assertTrue(permissionDenials() > 0, "page denials are recorded like API denials");
    }

    @Test
    void unknownPagesAndReportNumbersAreNotFoundPages() {
        ApiClient web = signedIn("walker", AccountType.Manager);
        for (String path : List.of("/nowhere", "/reports/source/abc", "/reports/purity/0", "/reports/source/1234567890")) {
            Response r = page(web, path);
            assertEquals(404, r.status(), path);
            assertTrue(r.header("Content-Type").orElseThrow().startsWith(HTML), path);
            assertTrue(r.body().contains("There is no such page."), path);
        }
        // Well-formed numbers that name no report: a real 404 too.
        for (String path : List.of("/reports/source/2", "/reports/purity/99")) {
            Response r = page(web, path);
            assertEquals(404, r.status(), path);
            assertTrue(r.body().contains("There is no such report."), path);
        }
        // The permission comes first: a User learns nothing about purity report numbers.
        ApiClient user = signedIn("walker2", AccountType.User);
        assertEquals(403, page(user, "/reports/purity/99").status());
        assertEquals(403, page(user, "/reports/purity/1").status());
        Response api = web.get("/api/v1/nowhere");
        assertEquals(404, api.status());
        assertTrue(api.header("Content-Type").orElseThrow().startsWith("application/problem+json"), api::toString);
    }

    @Test
    void pagesCarryTheSecurityHeadersAndNoInlineCode() {
        ApiClient manager = signedIn("marker", AccountType.Manager);
        Map<String, Response> pages = new LinkedHashMap<>();
        pages.put("/signin", page(browser(), "/signin"));
        pages.put("/register", page(browser(), "/register"));
        pages.put("/privacy", page(browser(), "/privacy"));
        pages.put("/privacy (signed in)", page(manager, "/privacy"));
        pages.put("/nowhere", page(manager, "/nowhere"));
        for (String path : PAGES) {
            pages.put(path, page(manager, path));
        }
        Pattern script = Pattern.compile("<script\\b([^>]*)>(.*?)</script>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
        for (Map.Entry<String, Response> entry : pages.entrySet()) {
            String path = entry.getKey();
            Response r = entry.getValue();
            String csp = r.header("Content-Security-Policy").orElseThrow();
            assertTrue(csp.startsWith("default-src 'none'; script-src 'self'; style-src 'self';"), csp);
            assertTrue(csp.contains("frame-ancestors 'none'") && csp.contains("base-uri 'none'")
                    && csp.contains("form-action 'self'"), csp);
            assertFalse(csp.contains("*"), csp);
            assertTrue(csp.contains("img-src 'self' data: https://tile.openstreetmap.org;"), csp);
            assertEquals("DENY", r.header("X-Frame-Options").orElseThrow(), path);
            assertTrue(r.header("Cache-Control").orElseThrow().contains("no-store"), path);

            String html = r.body();
            Matcher m = script.matcher(html);
            int scripts = 0;
            while (m.find()) {
                scripts++;
                assertTrue(m.group(1).matches("(?s).*\\bsrc=\"/assets/[^\"]+\\.js\".*"), path + ": " + m.group(1));
                assertEquals("", m.group(2).strip(), path + ": no inline script");
            }
            if (!path.equals("/nowhere")) {
                assertTrue(scripts > 0, path + " has its script");
                assertTrue(html.contains("<meta name=\"csrf-token\" content=\""), path + ": the CSRF token for the scripts");
            }
            assertFalse(Pattern.compile("<style\\b", Pattern.CASE_INSENSITIVE).matcher(html).find(), path);
            assertFalse(Pattern.compile("\\sstyle\\s*=", Pattern.CASE_INSENSITIVE).matcher(html).find(), path);
            assertFalse(Pattern.compile("\\son[a-z]+\\s*=", Pattern.CASE_INSENSITIVE).matcher(html).find(), path);
            assertFalse(html.toLowerCase().contains("javascript:"), path);
        }
    }

    @Test
    void theClientFilesAreServedWithoutASession() {
        ApiClient web = browser();
        for (String path : List.of("/assets/js/map.js", "/assets/css/app.css", "/assets/leaflet/leaflet.js",
                "/assets/leaflet/leaflet.css", "/assets/geo/zone-coordinates.tsv", "/assets/img/favicon.svg")) {
            Response r = web.get(path, "Accept", "*/*");
            assertEquals(200, r.status(), path);
            assertTrue(r.header("Content-Security-Policy").isPresent(), path);
        }
        Response missing = web.get("/assets/js/nowhere.js", "Accept", "*/*");
        assertEquals(404, missing.status(), missing::toString);
    }

    @Test
    void versionedFilesAreCachedForAYearButPagesAndTheApiNever() {
        ApiClient web = signedIn("cacher", AccountType.Manager);
        Matcher signIn = Pattern.compile("src=\"/assets/([0-9a-f]{16})/js/signin\\.js\"")
                .matcher(page(browser(), "/signin").body());
        assertTrue(signIn.find(), "the sign-in page loads its script from a versioned path");
        String base = "/assets/" + signIn.group(1);

        // Every file reference of every page uses the same version.
        Pattern reference = Pattern.compile("(?:src|href)=\"(/assets/[^\"]*)\"");
        for (String path : PAGES) {
            Response r = page(web, path);
            assertTrue(r.header("Cache-Control").orElseThrow().contains("no-store"), path);
            Matcher m = reference.matcher(r.body());
            int references = 0;
            while (m.find()) {
                references++;
                assertTrue(m.group(1).startsWith(base + "/"), path + ": " + m.group(1));
            }
            assertTrue(references >= 3, path + ": favicon, stylesheet and script");
        }
        // The versioned files, including what modules import and stylesheets refer to
        // relatively (api.js, Leaflet's images, the time zone table).
        for (String file : List.of("/js/map.js", "/js/api.js", "/css/app.css", "/leaflet/leaflet.css",
                "/leaflet/images/layers.png", "/geo/zone-coordinates.tsv", "/img/favicon.svg")) {
            Response r = web.get(base + file, "Accept", "*/*");
            assertEquals(200, r.status(), file);
            String cache = r.header("Cache-Control").orElseThrow();
            assertTrue(cache.contains("max-age=31536000") && cache.contains("public") && cache.contains("immutable"),
                    file + ": " + cache);
            assertFalse(cache.contains("no-store"), file + ": " + cache);
            assertTrue(r.header("Content-Security-Policy").isPresent(), file);
        }
        // An old (or made-up) version is not found, and that answer is not cached.
        Response old = web.get("/assets/0123456789abcdef/js/map.js", "Accept", "*/*");
        assertEquals(base.equals("/assets/0123456789abcdef") ? 200 : 404, old.status());
        assertTrue(old.header("Cache-Control").orElse("no-store").contains("no-store"), old.headers().toString());
        assertEquals(404, web.get(base + "/js/nowhere.js", "Accept", "*/*").status());
        // The unversioned files still work, without caching.
        Response plain = web.get("/assets/js/map.js", "Accept", "*/*");
        assertEquals(200, plain.status());
        assertTrue(plain.header("Cache-Control").orElseThrow().contains("no-store"));
        // The API and errors stay uncached.
        assertTrue(web.get("/api/v1/auth/me").header("Cache-Control").orElseThrow().contains("no-store"));
        assertTrue(page(web, "/nowhere").header("Cache-Control").orElseThrow().contains("no-store"));
    }

    @Test
    void reportFormsCarryTheCoreRulesAndAreLinkedForThoseWhoMayFile() {
        ApiClient worker = signedIn("filer", AccountType.Worker);
        String source = page(worker, "/reports/source/new").body();
        for (String message : List.of(Validation.MSG_INVALID_LATITUDE, Validation.MSG_INVALID_LONGITUDE,
                Validation.MSG_TYPE_REQUIRED, Validation.MSG_CONDITION_REQUIRED)) {
            assertTrue(source.contains("data-invalid=\"" + message + "\""), message);
        }
        for (WaterSourceType type : WaterSourceType.values()) {
            assertTrue(source.contains("<option value=\"" + type.name() + "\">"), type::name);
        }
        assertTrue(source.contains("id=\"latitude-error\" class=\"field-error\" hidden"), "each field has its message");
        assertTrue(source.contains("<label for=\"latitude\">"), "labelled fields");
        String purity = page(worker, "/reports/purity/new").body();
        for (String message : List.of(Validation.MSG_PURITY_CONDITION_REQUIRED, Validation.MSG_INVALID_VIRUS_PPM,
                Validation.MSG_INVALID_CONTAMINANT_PPM)) {
            assertTrue(purity.contains("data-invalid=\"" + message + "\""), message);
        }

        // The lists and the map link to the forms the account may use.
        assertTrue(page(worker, "/reports/source").body().contains("href=\"/reports/source/new\""));
        assertTrue(page(worker, "/reports/purity").body().contains("href=\"/reports/purity/new\""));
        String workerMap = page(worker, "/map").body();
        assertTrue(workerMap.contains("href=\"/reports/source/new\"") && workerMap.contains("href=\"/reports/purity/new\""));
        ApiClient user = signedIn("filer2", AccountType.User);
        String userMap = page(user, "/map").body();
        assertTrue(userMap.contains("href=\"/reports/source/new\""));
        assertFalse(userMap.contains("/reports/purity/new"));
        ApiClient admin = signedIn("root", AccountType.Admin);
        assertFalse(page(admin, "/reports/source").body().contains("/reports/source/new"));
        assertFalse(page(admin, "/map").body().contains("/new\""));

        // After filing, the report's page says so; only for filed=1, and as text.
        assertTrue(page(worker, "/reports/source/1?filed=1").body()
                .contains("Thank you. Water source report #1 has been filed."));
        assertTrue(page(worker, "/reports/purity/1?filed=1").body()
                .contains("Thank you. Water purity report #1 has been filed."));
        assertFalse(page(worker, "/reports/source/1").body().contains("has been filed"));
        assertFalse(page(worker, "/reports/source/1?filed=%3Cb%3E").body().contains("has been filed"));
        assertEquals(404, page(worker, "/reports/source/2?filed=1").status());

        // Filing needs the CSRF token like every browser write.
        worker.forgetCsrf();
        String report = json("latitude", 33.7, "longitude", -84.4, "waterType", "Lake", "waterCondition", "Clear");
        Response refused = worker.post("/api/v1/source-reports", report);
        assertEquals(403, refused.status(), refused::toString);
        assertEquals("The CSRF token is missing or not valid", refused.detail());
        worker.fetchCsrf();
        assertEquals(201, worker.post("/api/v1/source-reports", report).status());
        assertEquals(200, page(worker, "/reports/source/2?filed=1").status());
    }

    @Test
    void theProfilePageEditsWhatTheApiAllowsWithTheCoreMessagesAndTheCsrfToken() {
        ApiClient web = signedIn("carol", AccountType.User);
        String profile = page(web, "/profile").body();
        for (String message : List.of(Validation.MSG_INVALID_NAME, Validation.MSG_INVALID_EMAIL,
                PasswordChangeService.MSG_WRONG_CURRENT_PASSWORD, Validation.MSG_INVALID_PASSWORD,
                Validation.MSG_PASSWORD_MISMATCH)) {
            assertTrue(profile.contains("data-invalid=\"" + message + "\""), message);
        }
        for (String id : List.of("firstName", "lastName", "email", "phone", "address", "currentPassword",
                "newPassword", "confirmPassword")) {
            assertTrue(profile.contains("<label for=\"" + id + "\">"), id);
            assertTrue(profile.contains("id=\"" + id + "-error\" class=\"field-error\" hidden"), id);
        }
        // Every page links to it from the username; on the profile page that link is current.
        assertTrue(profile.contains("<a class=\"account-name\" href=\"/profile\" aria-current=\"page\">"), profile);
        assertTrue(page(web, "/map").body().contains("<a class=\"account-name\" href=\"/profile\">"));

        // Its writes need the CSRF token, like every browser write.
        String details = json("firstName", "Carol", "lastName", "Jones", "email", "carol@example.org",
                "phone", "555", "address", "1 Main St");
        String password = json("currentPassword", PASSWORD, "newPassword", "Newer4567");
        web.forgetCsrf();
        for (Response refused : List.of(web.patch("/api/v1/me", details), web.post("/api/v1/auth/password", password))) {
            assertEquals(403, refused.status(), refused::toString);
            assertEquals("The CSRF token is missing or not valid", refused.detail());
        }
        web.fetchCsrf();
        Response saved = web.patch("/api/v1/me", details);
        assertEquals(200, saved.status(), saved::toString);
        assertEquals("Jones", saved.json().path("lastName").asString());

        // Changing the password keeps this session and ends the account's others.
        ApiClient desktop = ApiClient.desktop(port, TestAddresses.next());
        Response login = desktop.post("/api/v1/auth/login", json("username", "carol", "password", PASSWORD));
        assertEquals(200, login.status(), login::toString);
        desktop.useToken(login.json().path("token").asString());
        assertEquals(204, web.post("/api/v1/auth/password", password).status());
        assertEquals(200, page(web, "/profile").status());
        assertEquals(401, desktop.get("/api/v1/me").status());
    }

    @Test
    void theAdminPagesKnowTheAdministratorAndTheEventLabelsAndTheirWritesNeedTheCsrfToken() {
        ApiClient admin = signedIn("root", AccountType.Admin);
        String selfId = admin.get("/api/v1/auth/me").json().path("id").asString();
        String accountsPage = page(admin, "/admin/accounts").body();
        assertTrue(accountsPage.contains("data-self=\"" + selfId + "\""), accountsPage);
        assertTrue(accountsPage.contains("<a href=\"/admin/accounts\" aria-current=\"page\">Accounts</a>"), accountsPage);
        String log = page(admin, "/admin/security-log").body();
        // The labels as the desktop app shows them, as JSON in an attribute (escaped by Thymeleaf).
        Matcher labels = Pattern.compile("data-labels=\"([^\"]*)\"").matcher(log);
        assertTrue(labels.find(), log);
        String json = labels.group(1).replace("&quot;", "\"");
        for (String pair : List.of("\"LOGIN_FAILURE\":\"Login failed\"", "\"ACCOUNT_BANNED\":\"Account banned\"",
                "\"SESSION_REVOKED\":\"Signed out everywhere\"", "\"PASSWORD_CHANGED\":\"Password changed\"")) {
            assertTrue(json.contains(pair), pair + " in " + json);
        }

        ApiClient user = signedIn("dave", AccountType.User);
        String daveId = user.get("/api/v1/auth/me").json().path("id").asString();
        admin.forgetCsrf();
        for (Response refused : List.of(admin.send("POST", "/api/v1/admin/accounts/" + daveId + "/ban", null),
                admin.send("POST", "/api/v1/admin/accounts/" + daveId + "/sessions/revoke", null),
                admin.send("DELETE", "/api/v1/admin/accounts/" + daveId, null))) {
            assertEquals(403, refused.status(), refused::toString);
            assertEquals("The CSRF token is missing or not valid", refused.detail());
        }
        assertEquals(200, user.get("/api/v1/auth/me").status(), "nothing happened to the account");
        admin.fetchCsrf();
        assertEquals(200, admin.send("POST", "/api/v1/admin/accounts/" + daveId + "/ban", null).status());
        assertEquals(401, user.get("/api/v1/auth/me").status());
    }

    @Test
    void pageWritesStillNeedTheCsrfToken() {
        ApiClient web = signedIn("writer", AccountType.User);
        web.forgetCsrf();
        Response r = web.post("/api/v1/auth/logout", null);
        assertEquals(403, r.status(), r::toString);
        web.fetchCsrf();
        assertEquals(204, web.post("/api/v1/auth/logout", null).status());
        Response after = page(web, "/map");
        assertEquals(302, after.status());
    }
}
