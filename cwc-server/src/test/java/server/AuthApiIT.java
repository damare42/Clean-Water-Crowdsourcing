package server;

import model.AccountType;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import server.support.ApiClient;
import server.support.ApiClient.Response;
import server.support.TestClockConfiguration;
import server.support.TestDatabase;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static server.support.ApiClient.json;

/**
 * The P4.1 acceptance scenarios against PostgreSQL 16, plus what only a real database
 * shows: the raw token is nowhere in the database, events carry the client address, and
 * {@code create-admin} works once and then refuses.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "cwc.password-iterations=1000",
        "cwc.trusted-proxies=127.0.0.1,::1"})
@Import(TestClockConfiguration.class)
class AuthApiIT extends AuthApiScenarios {

    private static final List<String> TABLES =
            List.of("accounts", "sessions", "revoked_sessions", "login_failures", "security_log", "app_settings",
                    "imports", "source_reports", "purity_reports");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestDatabase.register(registry);
    }

    private static JdbcClient db() {
        return TestDatabase.jdbc();
    }

    @Override
    protected void resetStorage() {
        TestDatabase.reset();
    }

    @Override
    protected int countServerEvents(String type) {
        return db().sql("select count(*) from security_log where event_type = :type").param("type", type)
                .query(Integer.class).single();
    }

    @Override
    protected boolean failStorage(boolean failing) {
        return false;
    }

    @Override
    protected void assertRawTokenNotStored(String token) {
        for (String table : TABLES) {
            int found = db().sql("select count(*) from " + table + " t where t::text like :pattern")
                    .param("pattern", "%" + token + "%").query(Integer.class).single();
            assertEquals(0, found, "the raw token is in " + table);
        }
        assertEquals(1, db().sql("select (select count(*) from sessions where token_hash = sha256(convert_to(:t, 'UTF8')))"
                        + " + (select count(*) from revoked_sessions where token_hash = sha256(convert_to(:t, 'UTF8')))")
                .param("t", token).query(Integer.class).single(), "the stored value is SHA-256 of the token");
    }

    @Test
    void revokedTokensAreKeptOnlyAsHashes() {
        ApiClient alice = desktop();
        registerDesktop(alice, "alice");
        accountService.setBanned(admin(), "alice", true);
        assertEquals(1, db().sql("select count(*) from revoked_sessions where reason = 'banned'"
                        + " and token_hash = sha256(convert_to(:t, 'UTF8'))")
                .param("t", alice.token()).query(Integer.class).single());
        assertRawTokenNotStored(alice.token());
    }

    @Test
    void securityEventsRecordTheClientAddressAndLinkTheAccount() {
        ApiClient alice = desktop();
        registerDesktop(alice, "Alice");
        ApiClient attacker = desktop();
        login(attacker, "alice", "Wrong999");

        String ip = db().sql("select host(ip) from security_log where event_type = 'LOGIN_FAILURE'")
                .query(String.class).single();
        assertEquals(attacker.clientIp(), ip, "the address from X-Forwarded-For of the trusted proxy");
        assertEquals(1, db().sql("""
                        select count(*) from security_log l join accounts a on a.id = l.subject_id
                        where l.event_type = 'REGISTRATION' and a.username = 'Alice'""")
                .query(Integer.class).single());
        assertEquals(1, db().sql("select count(*) from login_failures where username_key = 'alice'")
                .query(Integer.class).single());
    }

    @Test
    void createAdminWorksOnceThenRefuses(CapturedOutput output) {
        String adminPassword = "AdminPass42";
        secrets.add(adminPassword);
        // The command runs as the server would: as the runtime role, migrating as the owner.
        Map<String, String> previous = new java.util.HashMap<>();
        TestDatabase.serverProperties().forEach((name, value) -> {
            previous.put(name, System.getProperty(name));
            System.setProperty(name, value);
        });
        InputStream stdin = System.in;
        try {
            System.setIn(new ByteArrayInputStream((adminPassword + "\n").getBytes(StandardCharsets.UTF_8)));
            assertEquals(0, ServerApplication.createAdmin(List.of("--id", "Root", "--email", "root@example.org")));
            System.setIn(new ByteArrayInputStream(("Other1234\n").getBytes(StandardCharsets.UTF_8)));
            assertEquals(1, ServerApplication.createAdmin(List.of("--id", "Second", "--email", "s@example.org")));
        } finally {
            System.setIn(stdin);
            previous.forEach((name, value) -> {
                if (value == null) {
                    System.clearProperty(name);
                } else {
                    System.setProperty(name, value);
                }
            });
        }
        assertEquals(List.of("Root"), db().sql("select username from accounts where account_type = 'Admin'")
                .query(String.class).list());
        assertEquals(1, db().sql("select count(*) from security_log where event_type = 'ADMIN_CREATED'")
                .query(Integer.class).single());

        Response login = login(desktop(), "root", adminPassword);
        assertEquals(200, login.status(), login::toString);
        assertEquals(AccountType.Admin.name(), login.json().path("account").path("accountType").asString());
        Response me = desktop().useToken(login.json().path("token").asString()).get("/api/v1/auth/me");
        assertEquals("[\"VIEW_SOURCE_REPORTS\",\"MANAGE_USERS\"]", me.json().path("permissions").toString());

        String log = output.getAll();
        assertFalse(log.contains(adminPassword), "the password is in the output");
        assertFalse(log.contains("Other1234"), "the password is in the output");
        for (String secret : secrets) {
            assertFalse(log.contains(secret), "a secret is in the output");
        }
        assertEquals(201, desktop().post("/api/v1/auth/register", json("username", "after", "accountType", "User",
                "firstName", "A", "lastName", "B", "email", "a@example.org", "password", "Secret123")).status());
    }
}
