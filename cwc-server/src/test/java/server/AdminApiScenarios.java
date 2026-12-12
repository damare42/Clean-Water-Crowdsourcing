package server;

import model.Account;
import model.AccountType;
import model.security.PasswordHasher;
import model.service.AccountService;
import model.service.AuthService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import server.admin.AdminService;
import server.persistence.ServerAccountRepository;
import server.support.ApiClient;
import server.support.ApiClient.Response;
import server.support.SettableClock;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static server.support.ApiClient.json;

/**
 * The P4.4 admin API scenarios over real HTTP against the whole server: hermetically with
 * in-memory storage ({@code AdminApiTest}) and against PostgreSQL ({@code AdminApiIT}).
 */
abstract class AdminApiScenarios {

    private static final AtomicInteger NEXT_ADDRESS = new AtomicInteger(1);
    protected static final String PASSWORD = "Secret123";
    protected static final String ACCOUNTS = "/api/v1/admin/accounts";
    protected static final String LOG = "/api/v1/admin/security-log";

    @LocalServerPort
    protected int port;
    @Autowired
    protected SettableClock clock;
    @Autowired
    protected AuthService auth;
    @Autowired
    protected ServerAccountRepository accounts;
    @Autowired
    protected PasswordHasher hasher;

    /** Empties all storage. */
    protected abstract void resetStorage();

    @BeforeEach
    void startClean() {
        resetStorage();
        clock.set(SettableClock.START);
    }

    protected ApiClient desktop() {
        int n = NEXT_ADDRESS.getAndIncrement();
        return ApiClient.desktop(port, "198.51." + (n / 250) + "." + (1 + n % 250));
    }

    protected ApiClient login(String username) {
        ApiClient client = desktop();
        Response login = client.post("/api/v1/auth/login", json("username", username, "password", PASSWORD));
        assertEquals(200, login.status(), login::toString);
        return client.useToken(login.json().path("token").asString());
    }

    /** Creates an administrator (the first through the core, later ones directly) and signs it in. */
    protected ApiClient admin(String username) {
        if (!auth.hasAdministrator()) {
            auth.createFirstAdministrator(username, "Root", "Admin", username + "@example.org",
                    username + "@example.org", PASSWORD.toCharArray(), PASSWORD.toCharArray());
        } else {
            accounts.add(Account.create(AccountType.Admin, username, "Second", "Admin", username + "@example.org"),
                    hasher.hash(PASSWORD.toCharArray()));
        }
        return login(username);
    }

    /** Registers an account of the type and returns its signed-in desktop client. */
    protected ApiClient user(String username, AccountType type) {
        ApiClient client = desktop();
        Response r = client.post("/api/v1/auth/register", json("username", username, "accountType", type.name(),
                "firstName", "First", "lastName", "Last", "email", username + "@example.org", "password", PASSWORD));
        assertEquals(201, r.status(), r::toString);
        return client.useToken(r.json().path("token").asString());
    }

    protected UUID idOf(String username) {
        return accounts.findUuid(username).orElseThrow();
    }

    protected static UUID idOf(ApiClient client) {
        return UUID.fromString(client.get("/api/v1/auth/me").json().path("id").asString());
    }

    protected static String path(UUID id, String action) {
        return ACCOUNTS + "/" + id + (action.isEmpty() ? "" : "/" + action);
    }

    // Permissions

    @Test
    void onlyAdministratorsMayUseTheAdminApi() {
        admin("root");
        UUID target = idOf(user("target", AccountType.User));
        for (AccountType type : List.of(AccountType.User, AccountType.Worker, AccountType.Manager)) {
            ApiClient client = user("a" + type.name().toLowerCase(), type);
            assertEquals(403, client.get(ACCOUNTS).status(), type::name);
            assertEquals(403, client.get(LOG).status(), type::name);
            assertEquals(403, client.post(path(target, "ban"), null).status(), type::name);
            assertEquals(403, client.post(path(target, "unban"), null).status(), type::name);
            assertEquals(403, client.post(path(target, "sessions/revoke"), null).status(), type::name);
            assertEquals(403, client.send("DELETE", path(target, ""), null).status(), type::name);
        }
        ApiClient anonymous = desktop();
        assertEquals(401, anonymous.get(ACCOUNTS).status());
        assertEquals(401, anonymous.get(LOG).status());
        assertEquals(401, anonymous.post(path(target, "ban"), null).status());
        assertFalse(accounts.findActive(target).orElseThrow().banned(), "nothing was changed");
    }

    @Test
    void otherAccountsGet403WhateverTheirParametersAndAreLogged() {
        ApiClient root = admin("root");
        Map<String, AccountType> probes = new LinkedHashMap<>();
        probes.put("puser", AccountType.User);
        probes.put("pworker", AccountType.Worker);
        probes.put("pmanager", AccountType.Manager);
        for (Map.Entry<String, AccountType> probe : probes.entrySet()) {
            ApiClient client = user(probe.getKey(), probe.getValue());
            String name = probe.getKey();
            assertEquals(403, client.post(ACCOUNTS + "/not-a-uuid/ban", null).status(), name + ": malformed id");
            assertEquals(403, client.send("DELETE", ACCOUNTS + "/not-a-uuid", null).status(), name);
            assertEquals(403, client.post(path(UUID.randomUUID(), "sessions/revoke"), null).status(), name + ": unknown id");
            assertEquals(403, client.get(ACCOUNTS + "?limit=0").status(), name + ": bad limit");
            assertEquals(403, client.get(ACCOUNTS + "?after=").status(), name + ": bad after");
            assertEquals(403, client.get(LOG + "?before=x").status(), name + ": bad before");
            assertEquals(403, client.get(LOG + "?limit=9999").status(), name + ": bad limit");
        }
        JsonNode events = root.get(LOG + "?limit=200").json().path("items");
        for (String name : probes.keySet()) {
            boolean logged = false;
            for (JsonNode e : events) {
                logged |= e.path("eventType").asString().equals("PERMISSION_DENIED")
                        && e.path("actorName").asString().equals(name);
            }
            assertTrue(logged, name + "'s probes are recorded as permission denials");
        }
        // Administrators still get the parameter errors.
        assertEquals(404, root.post(ACCOUNTS + "/not-a-uuid/ban", null).status());
        assertEquals(404, root.post(path(UUID.randomUUID(), "sessions/revoke"), null).status());
        assertEquals(400, root.get(ACCOUNTS + "?limit=0").status());
        assertEquals(400, root.get(LOG + "?before=x").status());
    }

    // Accounts

    @Test
    void accountsArePagedInUsernameOrder() {
        ApiClient root = admin("root");
        for (String name : List.of("delta", "Alpha", "charlie", "Bravo", "echo", "foxtrot")) {
            user(name, AccountType.User);
        }
        assertEquals(204, root.send("DELETE", path(idOf("charlie"), ""), null).status());
        List<String> seen = new ArrayList<>();
        String after = null;
        int pages = 0;
        do {
            Response page = root.get(ACCOUNTS + "?limit=2" + (after == null ? "" : "&after=" + after));
            assertEquals(200, page.status(), page::toString);
            page.json().path("items").forEach(item -> seen.add(item.path("username").asString()));
            after = page.json().path("nextAfter").isNull() ? null : page.json().path("nextAfter").asString();
            pages++;
        } while (after != null && pages < 10);
        assertEquals(List.of("Alpha", "Bravo", "delta", "echo", "foxtrot", "root"), seen);
        JsonNode first = root.get(ACCOUNTS + "?limit=1").json().path("items").get(0);
        assertEquals(idOf("Alpha").toString(), first.path("id").asString());
        assertEquals("User", first.path("accountType").asString());
        assertEquals("Alpha@example.org", first.path("email").asString());
        assertFalse(first.path("banned").asBoolean());
        assertTrue(first.path("phone").isMissingNode(), "only the list's fields");

        assertEquals(400, root.get(ACCOUNTS + "?limit=0").status());
        assertEquals(400, root.get(ACCOUNTS + "?limit=201").status());
        assertEquals(400, root.get(ACCOUNTS + "?limit=ten").status());
        assertEquals(200, root.get(ACCOUNTS + "?limit=200").status());
        assertEquals(400, root.get(ACCOUNTS + "?after=" + "x".repeat(201)).status());
        assertEquals(400, root.get(ACCOUNTS + "?after=a%0Ab").status());
    }

    // Ban and unban

    @Test
    void aBanEndsTheSessionsAndTheirNextRequestSaysWhy() {
        ApiClient root = admin("root");
        ApiClient alice = user("alice", AccountType.Worker);
        UUID id = idOf("alice");

        Response banned = root.post(path(id, "ban"), null);
        assertEquals(200, banned.status(), banned::toString);
        assertTrue(banned.json().path("banned").asBoolean());
        assertEquals("alice", banned.json().path("username").asString());

        Response refused = alice.get("/api/v1/auth/me");
        assertEquals(401, refused.status());
        assertEquals("banned", refused.json().path("reason").asString());
        Response login = desktop().post("/api/v1/auth/login", json("username", "alice", "password", PASSWORD));
        assertEquals(401, login.status());
        assertEquals(model.service.LoginResult.MSG_BANNED, login.detail());

        Response again = root.post(path(id, "ban"), null);
        assertEquals(409, again.status());
        assertEquals(AdminService.MSG_ALREADY_BANNED, again.detail());

        Response unbanned = root.post(path(id, "unban"), null);
        assertEquals(200, unbanned.status(), unbanned::toString);
        assertFalse(unbanned.json().path("banned").asBoolean());
        assertEquals(409, root.post(path(id, "unban"), null).status());
        assertEquals(AdminService.MSG_NOT_BANNED, root.post(path(id, "unban"), null).detail());
        login("alice");
    }

    @Test
    void administratorsCannotActOnThemselves() {
        ApiClient root = admin("root");
        UUID me = idOf(root);
        Response ban = root.post(path(me, "ban"), null);
        assertEquals(409, ban.status());
        assertEquals(AccountService.MSG_CANNOT_BAN_SELF, ban.detail());
        assertEquals(409, root.post(path(me, "unban"), null).status());
        Response delete = root.send("DELETE", path(me, ""), null);
        assertEquals(409, delete.status());
        assertEquals(AccountService.MSG_CANNOT_DELETE_SELF, delete.detail());
        Response revoke = root.post(path(me, "sessions/revoke"), null);
        assertEquals(409, revoke.status());
        assertEquals(AdminService.MSG_CANNOT_REVOKE_SELF, revoke.detail());
        assertEquals(200, root.get("/api/v1/auth/me").status(), "still signed in");
        assertFalse(accounts.findActive(me).orElseThrow().banned());
    }

    @Test
    void anAdministratorCanRemoveAnotherButNotTheOneActing() {
        ApiClient root = admin("root");
        ApiClient second = admin("second");
        assertEquals(200, root.post(path(idOf("second"), "ban"), null).status());
        assertEquals(401, second.get(ACCOUNTS).status(), "the banned administrator is signed out");
        assertEquals(200, root.get(ACCOUNTS).status(), "the one acting always remains");
    }

    @Test
    void unknownAndDeletedAccountsAre404() {
        ApiClient root = admin("root");
        UUID unknown = UUID.randomUUID();
        for (String action : List.of("ban", "unban", "sessions/revoke")) {
            Response r = root.post(path(unknown, action), null);
            assertEquals(404, r.status(), action);
            assertEquals(AccountService.MSG_NO_SUCH_ACCOUNT, r.detail());
        }
        assertEquals(404, root.send("DELETE", path(unknown, ""), null).status());
        assertEquals(404, root.post(ACCOUNTS + "/not-a-uuid/ban", null).status());
        assertEquals(404, root.post(ACCOUNTS + "/123/ban", null).status());
        UUID bob = idOf(user("bob", AccountType.User));
        assertEquals(204, root.send("DELETE", path(bob, ""), null).status());
        assertEquals(404, root.send("DELETE", path(bob, ""), null).status());
        assertEquals(404, root.post(path(bob, "ban"), null).status());
    }

    // Delete

    @Test
    void deleteIsSoftEndsTheSessionsAndFreesTheUsername() {
        ApiClient root = admin("root");
        ApiClient bob = user("bob", AccountType.User);
        UUID old = idOf("bob");
        Response filed = bob.post("/api/v1/source-reports", json("latitude", 33.75, "longitude", -84.39,
                "waterType", "Well", "waterCondition", "Potable"));
        assertEquals(201, filed.status());

        assertEquals(204, root.send("DELETE", path(old, ""), null).status());
        Response refused = bob.get("/api/v1/auth/me");
        assertEquals(401, refused.status());
        assertEquals("deleted", refused.json().path("reason").asString());
        assertTrue(root.get(ACCOUNTS).json().path("items").valueStream()
                .noneMatch(a -> a.path("username").asString().equals("bob")));

        user("bob", AccountType.User);
        assertNotEquals(old, idOf("bob"), "a new account with the same username has a new id");
        JsonNode report = root.get("/api/v1/source-reports/" + filed.json().path("number").asInt()).json();
        assertEquals(old.toString(), report.path("reporterId").asString(), "the report keeps its link");
    }

    // Sign out everywhere

    @Test
    void signOutEverywhereEndsEverySessionOfTheAccount() {
        ApiClient root = admin("root");
        ApiClient first = user("bob", AccountType.User);
        ApiClient second = login("bob");
        UUID bob = idOf("bob");

        Response revoked = root.post(path(bob, "sessions/revoke"), null);
        assertEquals(200, revoked.status(), revoked::toString);
        assertEquals(2, revoked.json().path("revoked").asInt());
        for (ApiClient client : List.of(first, second)) {
            Response r = client.get("/api/v1/auth/me");
            assertEquals(401, r.status());
            assertEquals("signed_out", r.json().path("reason").asString());
        }
        assertEquals(0, root.post(path(bob, "sessions/revoke"), null).json().path("revoked").asInt());
        login("bob");
        assertEquals(200, root.get("/api/v1/auth/me").status());
    }

    // The security log

    @Test
    void everyAdministratorActionIsLoggedWithActorSubjectAndAddress() {
        ApiClient root = admin("root");
        UUID rootId = idOf(root);
        user("alice", AccountType.User);
        login("alice");
        UUID alice = idOf("alice");
        UUID bob = idOf(user("bob", AccountType.Worker));
        root.post(path(alice, "ban"), null);
        root.post(path(alice, "unban"), null);
        login("alice");
        root.post(path(alice, "sessions/revoke"), null);
        root.send("DELETE", path(bob, ""), null);

        List<JsonNode> events = root.get(LOG + "?limit=200").json().path("items").valueStream().toList();
        List<String> types = List.of("ACCOUNT_DELETED", "SESSION_REVOKED", "ACCOUNT_UNBANNED", "ACCOUNT_BANNED");
        List<JsonNode> admin = events.stream().filter(e -> types.contains(e.path("eventType").asString())).toList();
        assertEquals(types, admin.stream().map(e -> e.path("eventType").asString()).toList(), "newest first");
        for (JsonNode e : admin) {
            assertEquals(rootId.toString(), e.path("actorId").asString(), e::toString);
            assertEquals("root", e.path("actorName").asString());
            assertEquals(root.clientIp(), e.path("ip").asString(), e::toString);
        }
        assertEquals(bob.toString(), admin.get(0).path("subjectId").asString());
        assertEquals("bob", admin.get(0).path("subjectName").asString());
        assertEquals("Worker; 1 session signed out", admin.get(0).path("detail").asString());
        assertEquals(alice.toString(), admin.get(1).path("subjectId").asString());
        assertEquals("1 session signed out", admin.get(1).path("detail").asString());
        assertEquals("2 sessions signed out", admin.get(3).path("detail").asString());
        assertTrue(events.stream().anyMatch(e -> e.path("eventType").asString().equals("LOGIN_SUCCESS")
                && e.path("subjectName").asString().equals("alice")), "core events are listed too");
    }

    @Test
    void theSecurityLogIsPagedNewestFirstWithoutDuplicatesOrGaps() {
        ApiClient root = admin("root");
        for (int i = 0; i < 23; i++) {
            desktop().post("/api/v1/auth/login", json("username", "nobody" + i, "password", "wrong-password"));
        }
        List<Long> all = new ArrayList<>();
        root.get(LOG + "?limit=200").json().path("items").forEach(e -> all.add(e.path("id").asLong()));
        assertTrue(all.size() >= 25, "events: " + all.size());

        List<Long> paged = new ArrayList<>();
        String before = null;
        for (int pages = 0; pages < 20; pages++) {
            Response page = root.get(LOG + "?limit=7" + (before == null ? "" : "&before=" + before));
            assertEquals(200, page.status(), page::toString);
            page.json().path("items").forEach(e -> paged.add(e.path("id").asLong()));
            JsonNode next = page.json().path("nextBefore");
            if (next.isNull()) {
                break;
            }
            before = next.asString();
        }
        // Reading the log may itself add nothing; the pages are a strict suffix-free cut of all rows.
        Set<Long> distinct = new HashSet<>(paged);
        assertEquals(paged.size(), distinct.size(), "no duplicates");
        for (int i = 1; i < paged.size(); i++) {
            assertTrue(paged.get(i - 1) > paged.get(i), "newest first");
        }
        assertEquals(all.stream().filter(id -> id <= paged.get(0)).toList(), paged, "no gaps");

        assertEquals(400, root.get(LOG + "?before=0").status());
        assertEquals(400, root.get(LOG + "?before=-1").status());
        assertEquals(400, root.get(LOG + "?before=99999999999999999999").status());
        assertEquals(400, root.get(LOG + "?limit=201").status());
        assertEquals(200, root.get(LOG + "?before=1").status());
        assertTrue(root.get(LOG + "?before=1").json().path("items").isEmpty());
    }
}
