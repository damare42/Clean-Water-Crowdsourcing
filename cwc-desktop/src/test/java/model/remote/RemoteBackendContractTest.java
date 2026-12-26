package model.remote;

import model.Account;
import model.AccountSummary;
import model.AccountType;
import model.GeoPoint;
import model.PurityHistory;
import model.PurityMetric;
import model.Validation;
import model.WaterPurityCondition;
import model.WaterPurityReport;
import model.WaterSourceCondition;
import model.WaterSourceReport;
import model.WaterSourceType;
import model.client.AdminClient;
import model.client.LogEntry;
import model.client.SecurityLogClient;
import model.client.SignInResult;
import model.geo.JsonReader;
import model.persistence.DataAccessException;
import model.service.AccountService;
import model.service.LoginResult;
import model.service.PermissionDeniedException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.ServerSocket;
import java.time.Instant;
import java.time.Month;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The remote client against responses recorded from the real server
 * ({@code src/test/resources/server-api}, recorded from cwc-server with curl; the tokens in
 * them are replaced by fakes). Covers every endpoint the desktop app uses, the requests it
 * sends (desktop marker, Bearer token, JSON bodies) and how it reads errors: problem
 * details, 401 (with and without a reason), 403, 404, 409, 429 with Retry-After, 500, 503 (busy),
 * non-JSON answers and an unreachable server. The admin fixtures (P4.4) were recorded the
 * same way: alice, bob and carol registered, root created with create-admin, then alice
 * banned and unbanned, bob signed out everywhere and carol deleted. Hermetic: loopback only.
 */
class RemoteBackendContractTest {

    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final String TOKEN = "recorded-test-token-not-a-secret-login-200";

    private StubServer stub;
    private RemoteBackend backend;
    private final List<String> ended = new ArrayList<>();
    private final List<String> unavailable = new ArrayList<>();
    private int available;
    private final List<String> logLines = new ArrayList<>();
    private final Logger remoteLogger = Logger.getLogger("model.remote");
    private final Handler logCapture = new Handler() {
        @Override
        public void publish(LogRecord record) {
            logLines.add(record.getMessage() + " " + java.util.Arrays.toString(record.getParameters())
                    + (record.getThrown() == null ? "" : " " + record.getThrown()));
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };

    private final ServerEvents events = new ServerEvents() {
        @Override
        public void sessionEnded(String message) {
            ended.add(message);
        }

        @Override
        public void serverUnavailable(String message) {
            unavailable.add(message);
        }

        @Override
        public void serverAvailable() {
            available++;
        }
    };

    @BeforeEach
    void start() throws Exception {
        stub = new StubServer();
        backend = backendFor(stub.url());
        remoteLogger.setLevel(Level.ALL);
        remoteLogger.addHandler(logCapture);
    }

    @AfterEach
    void stop() {
        remoteLogger.removeHandler(logCapture);
        stub.close();
        for (String line : logLines) {
            assertFalse(line.contains("recorded-test-token"), "a token in the log: " + line);
            assertFalse(line.contains("Secret123") || line.contains("Better456"), "a password in the log: " + line);
        }
    }

    private RemoteBackend backendFor(String url) {
        return new RemoteBackend(new ServerConnection(ServerConfig.parse(url), ServerConnection.newClient(), events,
                "test-agent"), NEW_YORK);
    }

    private Account signIn() {
        stub.on("POST", "auth/login", "login-200");
        SignInResult result = backend.auth().signIn("max", "Secret123".toCharArray());
        assertTrue(result.getAccount().isPresent(), result.message());
        return result.account();
    }

    private static Map<String, Object> json(String body) {
        return JsonReader.parseObject(body);
    }

    @Test
    void thePrivacyLinkIsTheConfiguredServersPage() {
        assertEquals(java.util.Optional.of(java.net.URI.create(stub.url() + "/privacy")), backend.privacyPage());
        assertEquals(0, stub.requests().size(), "building the link sends nothing");
    }

    // Auth

    @Test
    void signInSendsTheDesktopMarkerAndKeepsTheTokenForLaterRequests() {
        Account max = signIn();
        assertEquals("max", max.getId());
        assertEquals(AccountType.User, max.getType());
        StubServer.Request login = stub.last();
        assertEquals("POST", login.method());
        assertEquals("/api/v1/auth/login", login.pathAndQuery());
        assertEquals("desktop", login.header("x-cwc-client"));
        assertEquals("application/json", login.header("content-type"));
        assertNull(login.header("authorization"), "no token before signing in");
        assertNull(login.header("cookie"));
        assertEquals(Map.of("username", "max", "password", "Secret123"), json(login.body()));
        assertTrue(backend.connection().hasSession());

        stub.on("GET", "source-reports/1", "source-get-200");
        backend.sourceReports().find(max, 1);
        assertEquals("Bearer " + TOKEN, stub.last().header("authorization"));
        assertEquals("desktop", stub.last().header("x-cwc-client"));
        assertTrue(available > 0);
        assertFalse(backend.connection().toString().contains(TOKEN), "toString never shows the token");
    }

    @Test
    void refusedSignInsGiveTheServersMessage() {
        stub.on("POST", "auth/login", "login-401-invalid");
        assertEquals(LoginResult.MSG_INVALID, backend.auth().signIn("max", "Wrong999".toCharArray()).message());
        stub.on("POST", "auth/login", "login-401-locked");
        assertEquals("Too many failed log-ins. Please try again in 15 minutes.",
                backend.auth().signIn("locky", "Wrong999".toCharArray()).message());
        stub.on("POST", "auth/login", "login-401-banned");
        assertEquals(LoginResult.MSG_BANNED, backend.auth().signIn("alice", "Secret123".toCharArray()).message());
        stub.on("POST", "auth/login", "login-429");
        SignInResult limited = backend.auth().signIn("nobody", "Wrong999".toCharArray());
        assertTrue(limited.getAccount().isEmpty());
        assertTrue(limited.message().startsWith("Too many requests. Please try again in"), limited.message());
        assertFalse(backend.connection().hasSession());
        assertTrue(ended.isEmpty(), "a refused sign-in does not end a session");
    }

    @Test
    void registrationSignsInAndRefusalsBecomeUserErrors() {
        stub.on("POST", "auth/register", "register-201");
        Account alice = backend.auth().register("alice", AccountType.Worker, "Alice", "Smith", "alice@example.org",
                "alice@example.org", "Secret123".toCharArray(), "Secret123".toCharArray());
        assertEquals(AccountType.Worker, alice.getType());
        assertEquals(Map.of("username", "alice", "accountType", "Worker", "firstName", "Alice", "lastName", "Smith",
                "email", "alice@example.org", "password", "Secret123"), json(stub.last().body()),
                "no confirmation fields are sent");
        assertTrue(backend.connection().hasSession());
        assertEquals(alice.getId(), backend.auth().registeredAccount("ALICE").orElseThrow().getId());

        stub.on("POST", "auth/register", "register-409");
        assertEquals(Validation.MSG_ID_TAKEN, assertThrows(IllegalArgumentException.class,
                () -> backend.auth().register("ALICE", AccountType.User, "Alice", "Smith", "alice@example.org",
                        "alice@example.org", "Secret123".toCharArray(), "Secret123".toCharArray())).getMessage());
        stub.on("POST", "auth/register", "register-400");
        int before = stub.requests().size();
        assertEquals(Validation.MSG_PASSWORD_MISMATCH, assertThrows(IllegalArgumentException.class,
                () -> backend.auth().register("bob", AccountType.User, "Bob", "Smith", "bob@example.org",
                        "bob@example.org", "Secret123".toCharArray(), "Other123".toCharArray())).getMessage());
        assertEquals(before, stub.requests().size(), "checked here first, like in local mode");
    }

    @Test
    void signOutLogsOutOnTheServerAndForgetsTheToken() {
        signIn();
        stub.on("POST", "auth/logout", "logout-204");
        backend.auth().signOut();
        assertEquals("/api/v1/auth/logout", stub.last().pathAndQuery());
        assertEquals("Bearer " + TOKEN, stub.last().header("authorization"));
        assertFalse(backend.connection().hasSession());
        int before = stub.requests().size();
        assertThrows(SessionEndedException.class, () -> backend.sourceReports().list(null));
        assertEquals(before, stub.requests().size(), "no request without a session");
    }

    // Profile and password

    @Test
    void profileAndPasswordChanges() {
        Account self = signIn();
        stub.on("PATCH", "me", "profile-200");
        backend.profile().updateProfile(self, "Alicia", "Smith", "alice@example.org", "555-0100", "1 Main St");
        assertEquals("Alicia", self.getFname());
        assertEquals("1 Main St", self.getAddress());
        assertEquals("PATCH", stub.last().method());
        assertEquals("555-0100", json(stub.last().body()).get("phone"));

        stub.on("PATCH", "me", "profile-400");
        // The server's message (the same as the core's) reaches the page.
        assertEquals(Validation.MSG_INVALID_EMAIL, assertThrows(IllegalArgumentException.class,
                () -> backend.profile().updateProfile(self, "Alicia", "Smith", "alice@example.org", "", ""))
                .getMessage());

        assertTrue(backend.profile().canChangePassword());
        stub.on("POST", "auth/password", "password-400");
        assertEquals("The current password is not correct", assertThrows(IllegalArgumentException.class,
                () -> backend.profile().changePassword("Wrong999".toCharArray(), "Better456".toCharArray()))
                .getMessage());
        stub.on("POST", "auth/password", "password-204");
        backend.profile().changePassword("Secret123".toCharArray(), "Better456".toCharArray());
        assertEquals(Map.of("currentPassword", "Secret123", "newPassword", "Better456"), json(stub.last().body()));
    }

    // Reports

    @Test
    void sourceReportsAreListedPageByPage() {
        Account max = signIn();
        stub.on("GET", "source-reports?limit=500&after=0", "source-list-after-0")
                .on("GET", "source-reports?limit=500&after=1", "source-list-after-1");
        List<WaterSourceReport> reports = backend.sourceReports().list(max);
        assertEquals(List.of(1, 2), reports.stream().map(WaterSourceReport::getReportNumber).toList());
        WaterSourceReport first = reports.get(0);
        assertEquals("alice", first.getReporter());
        assertEquals(33.75, first.getLatitude());
        assertEquals(WaterSourceType.Well, first.getType());
        assertEquals(WaterSourceCondition.Potable, first.getCondition());
        assertEquals(179.9, reports.get(1).getLongitude(), "across the antimeridian");
    }

    @Test
    void sourceReportGetAndSubmit() {
        Account max = signIn();
        stub.on("GET", "source-reports/1", "source-get-200").on("GET", "source-reports/99", "source-get-404");
        assertEquals(1, backend.sourceReports().find(max, 1).orElseThrow().getReportNumber());
        assertTrue(backend.sourceReports().find(max, 99).isEmpty());
        assertTrue(backend.sourceReports().nextNumber(max).isEmpty(), "only the server knows the next number");

        stub.on("POST", "source-reports", "source-create-201");
        WaterSourceReport filed = backend.sourceReports().submit(max, 33.75, -84.39, WaterSourceType.Well,
                WaterSourceCondition.Potable);
        assertEquals(1, filed.getReportNumber());
        assertEquals(Map.of("latitude", 33.75, "longitude", -84.39, "waterType", "Well", "waterCondition", "Potable"),
                json(stub.last().body()));

        stub.on("POST", "source-reports", "source-create-400");
        assertEquals(Validation.MSG_INVALID_LATITUDE, assertThrows(IllegalArgumentException.class,
                () -> backend.sourceReports().submit(max, 33.75, -84.39, WaterSourceType.Well,
                        WaterSourceCondition.Potable)).getMessage());
        stub.on("POST", "source-reports", "source-create-403");
        PermissionDeniedException denied = assertThrows(PermissionDeniedException.class,
                () -> backend.sourceReports().submit(max, 1, 2, WaterSourceType.Well, WaterSourceCondition.Potable));
        assertEquals(model.Permission.SUBMIT_SOURCE_REPORT, denied.getPermission());
        stub.on("POST", "source-reports", "source-create-429");
        String limited = assertThrows(IllegalArgumentException.class,
                () -> backend.sourceReports().submit(max, 1, 2, WaterSourceType.Well, WaterSourceCondition.Potable))
                .getMessage();
        assertTrue(limited.startsWith("Too many requests. Please try again in"), limited);
        stub.on("POST", "source-reports", "source-create-503");
        assertEquals("The server is busy and could not file the report right now. Please try again shortly.",
                assertThrows(DataAccessException.class, () -> backend.sourceReports().submit(max, 1, 2,
                        WaterSourceType.Well, WaterSourceCondition.Potable)).getMessage());
        assertTrue(unavailable.isEmpty(), "a busy server is not an unreachable one");
        assertTrue(backend.connection().hasSession(), "the session survives a busy server");
    }

    @Test
    void purityReportsAndHistory() {
        Account alice = signIn();
        stub.on("GET", "purity-reports?limit=500&after=0", "purity-list-200")
                .on("GET", "purity-reports/1", "purity-get-200")
                .on("POST", "purity-reports", "purity-create-201");
        List<WaterPurityReport> reports = backend.purityReports().list(alice);
        assertEquals(1, reports.size());
        WaterPurityReport report = backend.purityReports().find(alice, 1).orElseThrow();
        assertEquals(WaterPurityCondition.Treatable, report.getCondition());
        assertEquals(12.5, report.getVirusPpm());
        assertEquals(40.0, report.getContaminantPpm());
        WaterPurityReport filed = backend.purityReports().submit(alice, new GeoPoint(33.76, -84.38),
                WaterPurityCondition.Treatable, 12.5, 40);
        assertEquals(1, filed.getReportNumber());
        assertEquals(Map.of("latitude", 33.76, "longitude", -84.38, "overallCondition", "Treatable", "virusPpm", 12.5,
                "contaminantPpm", 40.0), json(stub.last().body()));

        stub.on("GET", "purity-history?lat=33.75&lon=-84.39&radiusKm=25.0&year=2026&metric=Virus"
                + "&zone=America%2FNew_York", "history-200");
        PurityHistory history = backend.purityReports().history(alice, new GeoPoint(33.75, -84.39), 25, 2026,
                PurityMetric.Virus);
        assertEquals(1, history.months().size());
        assertEquals(Month.DECEMBER, history.months().get(0).month());
        assertEquals(12.5, history.months().get(0).average());
        assertEquals(1, history.months().get(0).reportCount());
        assertEquals(NEW_YORK, backend.purityReports().zone());
    }

    @Test
    void forbiddenPurityRequestsArePermissionDenials() {
        Account max = signIn();
        stub.on("GET", "purity-reports?limit=500&after=0", "purity-list-403")
                .on("POST", "purity-reports", "purity-create-403")
                .on("GET", "purity-history?lat=33.75&lon=-84.39&radiusKm=25.0&year=2026&metric=Virus"
                        + "&zone=America%2FNew_York", "history-403");
        assertEquals(model.Permission.VIEW_PURITY_REPORTS,
                assertThrows(PermissionDeniedException.class, () -> backend.purityReports().list(max)).getPermission());
        assertThrows(PermissionDeniedException.class, () -> backend.purityReports().submit(max,
                new GeoPoint(1, 2), WaterPurityCondition.Safe, 1, 2));
        assertEquals(model.Permission.VIEW_PURITY_HISTORY, assertThrows(PermissionDeniedException.class,
                () -> backend.purityReports().history(max, new GeoPoint(33.75, -84.39), 25, 2026, PurityMetric.Virus))
                .getPermission());
        assertTrue(ended.isEmpty());
    }

    // Ended sessions and connection problems

    @Test
    void aBannedAccountsNextRequestEndsTheSessionWithTheBanMessage() {
        Account alice = signIn();
        stub.on("GET", "source-reports?limit=500&after=0", "me-401-banned");
        SessionEndedException e = assertThrows(SessionEndedException.class, () -> backend.sourceReports().list(alice));
        assertEquals(LoginResult.MSG_BANNED, e.getMessage());
        assertEquals(List.of(LoginResult.MSG_BANNED), ended);
        assertFalse(backend.connection().hasSession(), "the token is forgotten");
        assertInstanceOf(DataAccessException.class, e, "pages that catch storage errors stay safe");
    }

    @Test
    void aSessionEndedWithoutAReasonGetsTheGeneralMessage() {
        Account max = signIn();
        stub.on("GET", "source-reports/1", "me-401-plain");
        assertEquals(ServerConnection.MSG_SESSION_ENDED,
                assertThrows(SessionEndedException.class, () -> backend.sourceReports().find(max, 1)).getMessage());
        assertEquals(List.of(ServerConnection.MSG_SESSION_ENDED), ended);
    }

    @Test
    void serverErrorsAndForeignAnswersAreStorageErrors() {
        Account max = signIn();
        stub.on("GET", "source-reports/1", "server-500");
        DataAccessException failed = assertThrows(DataAccessException.class, () -> backend.sourceReports().find(max, 1));
        assertTrue(failed.getMessage().contains("error 500"), failed.getMessage());
        stub.on("GET", "source-reports/1", "proxy-502-html");
        assertThrows(ServerUnavailableException.class, () -> backend.sourceReports().find(max, 1));
        assertEquals(1, unavailable.size(), "an answer that is not the API's JSON is reported");
        assertTrue(backend.connection().hasSession(), "the session survives a server problem");
    }

    @Test
    void anUnreachableServerIsReportedWithoutACrash() throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        RemoteBackend offline = backendFor("http://127.0.0.1:" + closedPort);
        ServerUnavailableException e = assertThrows(ServerUnavailableException.class,
                () -> offline.auth().signIn("max", "Secret123".toCharArray()));
        assertTrue(e.getMessage().startsWith("Cannot reach the server 127.0.0.1:" + closedPort), e.getMessage());
        assertEquals(1, unavailable.size());
    }

    /** A backend whose requests may take 1 s in all (the real limit is 15 s). */
    private RemoteBackend impatientBackend() {
        return new RemoteBackend(new ServerConnection(ServerConfig.parse(stub.url()), ServerConnection.newClient(),
                events, "test-agent", java.time.Duration.ofSeconds(1)), NEW_YORK);
    }

    @Test
    void aBodyThatStallsAfterTheHeadersRunsIntoTheDeadline() {
        RemoteBackend impatient = impatientBackend();
        stub.on("POST", "auth/login", StubServer.STALL_BODY);
        long start = System.nanoTime();
        ServerUnavailableException e = assertThrows(ServerUnavailableException.class,
                () -> impatient.auth().signIn("max", "Secret123".toCharArray()));
        long millis = (System.nanoTime() - start) / 1_000_000;
        assertTrue(millis >= 900 && millis < 4000, "gave up after " + millis + " ms");
        assertTrue(e.getMessage().contains("did not answer in time"), e.getMessage());
        assertEquals(1, unavailable.size(), "the app is told (offline banner)");
    }

    @Test
    void aBodyThatTricklesInRunsIntoTheDeadlineToo() {
        RemoteBackend impatient = impatientBackend();
        stub.on("POST", "auth/login", "login-200").on("GET", "source-reports?limit=500&after=0",
                StubServer.TRICKLE_BODY);
        Account max = impatient.auth().signIn("max", "Secret123".toCharArray()).account();
        long start = System.nanoTime();
        assertThrows(ServerUnavailableException.class, () -> impatient.sourceReports().list(max));
        long millis = (System.nanoTime() - start) / 1_000_000;
        assertTrue(millis < 4000, "a slow body does not extend the deadline: " + millis + " ms");
        assertTrue(impatient.connection().hasSession(), "a slow server does not end the session");
    }

    @Test
    void listsMustMoveForwardAndStaySmall() {
        Account max = signIn();
        stub.on("GET", "source-reports?limit=500&after=0", "source-list-stuck");
        assertThrows(ServerUnavailableException.class, () -> backend.sourceReports().list(max),
                "a nextAfter that does not move forward would loop for ever");

        RemoteBackend small = new RemoteBackend(backend.connection(), NEW_YORK, 1);
        stub.on("GET", "source-reports?limit=500&after=0", "source-list-after-0")
                .on("GET", "source-reports?limit=500&after=1", "source-list-after-1");
        assertThrows(ServerUnavailableException.class, () -> small.sourceReports().list(max),
                "more reports than the limit");
        assertEquals(2, backend.sourceReports().list(max).size(), "the normal limit allows them");
    }

    @Test
    void theClientUsesTheSystemProxyAndShortTimeouts() {
        java.net.http.HttpClient client = ServerConnection.newClient();
        assertTrue(client.proxy().isPresent(), "the system proxy settings (ProxySelector.getDefault())");
        assertEquals(java.time.Duration.ofSeconds(5), client.connectTimeout().orElseThrow());
        assertEquals(java.net.http.HttpClient.Redirect.NEVER, client.followRedirects());
        assertTrue(ServerConnection.REQUEST_TIMEOUT.compareTo(java.time.Duration.ofSeconds(30)) <= 0);
    }

    @Test
    void recordedReportsAreReadExactly() {
        Map<String, Object> body = json(StubServer.load("source-get-200").body());
        WaterSourceReport report = RemoteBackend.sourceReport(body);
        assertEquals(Instant.parse((String) body.get("reportedAt")), report.getReportedAt());
    }

    // Administration (recorded from the admin API)

    private static final String ALICE_ID = "cf6d000b-c2df-4bca-9796-0c735b7ab002";
    private static final String BOB_ID = "abb36a0b-450b-48b3-8bbd-de412f8fa161";
    private static final String CAROL_ID = "bb2db985-5678-4c5e-8da0-0bea1bb26ffd";
    private static final String ROOT_ID = "afb4ae12-2a26-4d7b-8909-bc41e6d7847d";
    private static final String ADMIN_TOKEN = "recorded-test-token-not-a-secret-login-admin";

    /** An administrator signed in on a backend with pages of two (as recorded). */
    private Account signInAdmin() {
        backend = new RemoteBackend(new ServerConnection(ServerConfig.parse(stub.url()), ServerConnection.newClient(),
                events, "test-agent"), NEW_YORK, RemoteBackend.MAX_ITEMS, 2);
        stub.on("POST", "auth/login", "login-200-admin");
        Account root = backend.auth().signIn("root", "AdminPass42".toCharArray()).account();
        assertEquals(AccountType.Admin, root.getType());
        return root;
    }

    /** Lists both recorded pages, so the client knows every account's id. */
    private void listAll(Account root) {
        stub.on("GET", "admin/accounts?limit=2", "admin-accounts-first");
        stub.on("GET", "admin/accounts?limit=2&after=bob", "admin-accounts-last");
        backend.admin().accounts(root, null);
        backend.admin().accounts(root, "bob");
    }

    @Test
    void administratorsListAccountsPageByPage() {
        Account root = signInAdmin();
        stub.on("GET", "admin/accounts?limit=2", "admin-accounts-first");
        AdminClient.AccountPage first = backend.admin().accounts(root, null);
        assertEquals("/api/v1/admin/accounts?limit=2", stub.last().pathAndQuery());
        assertEquals("Bearer " + ADMIN_TOKEN, stub.last().header("authorization"));
        assertEquals(List.of(new AccountSummary("alice", AccountType.Worker, "Alice", "Smith", "alice@example.org",
                false), new AccountSummary("bob", AccountType.User, "Bob", "Smith", "bob@example.org", false)),
                first.items());
        assertEquals("bob", first.nextAfter());

        stub.on("GET", "admin/accounts?limit=2&after=bob", "admin-accounts-last");
        AdminClient.AccountPage last = backend.admin().accounts(root, first.nextAfter());
        assertEquals("/api/v1/admin/accounts?limit=2&after=bob", stub.last().pathAndQuery());
        assertEquals(List.of("carol", "root"), last.items().stream().map(AccountSummary::id).toList());
        assertNull(last.nextAfter(), "the last page");

        RemoteBackend usual = backendFor(stub.url());
        usual.connection().startSession(ADMIN_TOKEN);
        stub.on("GET", "admin/accounts?limit=100", "admin-accounts-first");
        usual.admin().accounts(root, null);
        assertEquals("/api/v1/admin/accounts?limit=100", stub.last().pathAndQuery(), "pages of 100 in the app");
        assertTrue(ended.isEmpty());
    }

    @Test
    void banUnbanDeleteAndSignOutGoToTheListedAccountsIds() {
        Account root = signInAdmin();
        listAll(root);
        assertTrue(backend.admin().canSignOutEverywhere());

        stub.on("POST", "admin/accounts/" + ALICE_ID + "/ban", "admin-ban-200");
        AccountSummary banned = backend.admin().setBanned(root, "ALICE", true);
        assertEquals("POST", stub.last().method());
        assertEquals("/api/v1/admin/accounts/" + ALICE_ID + "/ban", stub.last().pathAndQuery());
        assertTrue(banned.banned());
        assertEquals("alice", banned.id());

        stub.on("POST", "admin/accounts/" + ALICE_ID + "/unban", "admin-unban-200");
        assertFalse(backend.admin().setBanned(root, "alice", false).banned());

        stub.on("POST", "admin/accounts/" + BOB_ID + "/sessions/revoke", "admin-revoke-200");
        assertEquals(2, backend.admin().signOutEverywhere(root, "bob"));
        assertEquals("/api/v1/admin/accounts/" + BOB_ID + "/sessions/revoke", stub.last().pathAndQuery());

        stub.on("DELETE", "admin/accounts/" + CAROL_ID, "admin-delete-204");
        backend.admin().delete(root, "carol");
        assertEquals("DELETE", stub.last().method());
        int before = stub.requests().size();
        assertEquals(AccountService.MSG_NO_SUCH_ACCOUNT, assertThrows(IllegalArgumentException.class,
                () -> backend.admin().setBanned(root, "carol", true)).getMessage(), "a deleted account is forgotten");
        assertEquals(before, stub.requests().size(), "no request for an account never listed");
        assertTrue(ended.isEmpty());
    }

    @Test
    void adminRefusalsBecomeMessagesForTheUser() {
        Account root = signInAdmin();
        listAll(root);
        stub.on("POST", "admin/accounts/" + ALICE_ID + "/ban", "admin-ban-409");
        assertEquals("This account is already banned", assertThrows(IllegalArgumentException.class,
                () -> backend.admin().setBanned(root, "alice", true)).getMessage());
        stub.on("POST", "admin/accounts/" + ALICE_ID + "/unban", "admin-unban-409");
        assertEquals("This account is not banned", assertThrows(IllegalArgumentException.class,
                () -> backend.admin().setBanned(root, "alice", false)).getMessage());
        stub.on("POST", "admin/accounts/" + ROOT_ID + "/ban", "admin-ban-409-self");
        assertEquals(AccountService.MSG_CANNOT_BAN_SELF, assertThrows(IllegalArgumentException.class,
                () -> backend.admin().setBanned(root, "root", true)).getMessage());
        stub.on("POST", "admin/accounts/" + ROOT_ID + "/unban", "admin-unban-409-self");
        assertEquals(AccountService.MSG_CANNOT_UNBAN_SELF, assertThrows(IllegalArgumentException.class,
                () -> backend.admin().setBanned(root, "root", false)).getMessage());
        // Deleted by another administrator meanwhile: 404.
        stub.on("DELETE", "admin/accounts/" + CAROL_ID, "admin-delete-404");
        assertEquals(AccountService.MSG_NO_SUCH_ACCOUNT, assertThrows(IllegalArgumentException.class,
                () -> backend.admin().delete(root, "carol")).getMessage());
        stub.on("POST", "admin/accounts/" + CAROL_ID + "/ban", "admin-ban-404");
        assertEquals(AccountService.MSG_NO_SUCH_ACCOUNT, assertThrows(IllegalArgumentException.class,
                () -> backend.admin().setBanned(root, "carol", true)).getMessage());
        stub.on("GET", "admin/accounts?limit=2&after=x", "admin-accounts-400");
        assertThrows(IllegalArgumentException.class, () -> backend.admin().accounts(root, "x"));
        stub.on("GET", "admin/accounts?limit=2", "admin-accounts-403");
        assertEquals(model.Permission.MANAGE_USERS, assertThrows(PermissionDeniedException.class,
                () -> backend.admin().accounts(root, null)).getPermission());
        stub.on("GET", "admin/security-log?limit=2", "admin-log-403");
        assertThrows(PermissionDeniedException.class, () -> backend.securityLog().newestFirst(root, null));
        stub.on("POST", "admin/accounts/" + BOB_ID + "/sessions/revoke", "server-500");
        assertTrue(assertThrows(DataAccessException.class, () -> backend.admin().signOutEverywhere(root, "bob"))
                .getMessage().contains("error 500"));
        assertTrue(ended.isEmpty(), "refusals do not end the session");
        assertTrue(backend.connection().hasSession());
    }

    @Test
    void theSecurityLogIsPagedNewestFirst() {
        Account root = signInAdmin();
        stub.on("GET", "admin/security-log?limit=2", "admin-log-first");
        SecurityLogClient.LogPage newest = backend.securityLog().newestFirst(root, null);
        assertEquals("/api/v1/admin/security-log?limit=2", stub.last().pathAndQuery());
        assertEquals(List.of(11L, 10L, 9L), newest.items().stream().map(LogEntry::sequence).toList());
        LogEntry revoked = newest.items().get(1);
        assertEquals("SESSION_REVOKED", revoked.type());
        assertTrue(revoked.coreType().isEmpty(), "a server event type");
        assertEquals("Signed out everywhere", revoked.label());
        assertEquals("root", revoked.actor());
        assertEquals("bob", revoked.subject());
        assertEquals("127.0.0.1", revoked.address());
        assertEquals("2 sessions signed out", revoked.detail());
        assertEquals(Instant.parse("2026-12-12T14:34:32.978Z"), newest.items().get(0).occurredAt());
        assertEquals(9L, newest.nextBefore());

        stub.on("GET", "admin/security-log?limit=2&before=9", "admin-log-older");
        SecurityLogClient.LogPage older = backend.securityLog().newestFirst(root, newest.nextBefore());
        assertEquals("/api/v1/admin/security-log?limit=2&before=9", stub.last().pathAndQuery());
        assertEquals(List.of(8L, 7L, 6L), older.items().stream().map(LogEntry::sequence).toList());
        assertEquals("Permission denied", older.items().get(1).label());
        assertEquals("", older.items().get(1).subject(), "a null subject is empty");

        // A server whose next page does not go back is not trusted.
        stub.on("GET", "admin/security-log?limit=2&before=5", "admin-log-older");
        assertThrows(ServerUnavailableException.class, () -> backend.securityLog().newestFirst(root, 5L));
    }

    @Test
    void anAccountSignedOutEverywhereIsSentBackToSignIn() {
        Account bob = signIn();
        stub.on("GET", "source-reports/1", "me-401-signed-out");
        SessionEndedException e = assertThrows(SessionEndedException.class, () -> backend.sourceReports().find(bob, 1));
        assertEquals("You were signed out. Please sign in again.", e.getMessage());
        assertEquals(List.of(e.getMessage()), ended);
        assertFalse(backend.connection().hasSession());
    }

    @Test
    void aLateRefusalOfAnEarlierSessionLeavesTheNewSessionAlone() throws Exception {
        Account max = signIn();
        java.util.concurrent.CountDownLatch release = stub.hold("GET", "source-reports/1", "me-401-banned");
        java.util.concurrent.CompletableFuture<Throwable> earlier = java.util.concurrent.CompletableFuture.supplyAsync(
                () -> assertThrows(SessionEndedException.class, () -> backend.sourceReports().find(max, 1)));
        long until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        while (stub.requests().stream().noneMatch(r -> r.pathAndQuery().equals("/api/v1/source-reports/1"))
                && System.nanoTime() < until) {
            Thread.onSpinWait();
        }
        // Signed in again (a new token) while the old session's request is still on its way.
        backend.connection().startSession("recorded-test-token-not-a-secret-newer");
        release.countDown();
        earlier.get(10, java.util.concurrent.TimeUnit.SECONDS);
        assertTrue(backend.connection().hasSession(), "the newer session stays");
        assertTrue(ended.isEmpty(), "the app is not sent back to sign-in");

        // The newer session's own refusal still ends it.
        stub.on("GET", "source-reports/2", "me-401-banned");
        assertThrows(SessionEndedException.class, () -> backend.sourceReports().find(max, 2));
        assertFalse(backend.connection().hasSession());
        assertEquals(List.of(LoginResult.MSG_BANNED), ended);
    }

    @Test
    void endingASessionOnlyForgetsTheTokenThatWasRefused() {
        ServerConnection connection = backend.connection();
        connection.startSession("recorded-test-token-not-a-secret-a");
        assertFalse(connection.endSessionIf("recorded-test-token-not-a-secret-b"));
        assertFalse(connection.endSessionIf(null));
        assertTrue(connection.hasSession());
    }
}
