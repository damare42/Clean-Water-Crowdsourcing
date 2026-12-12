package server;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import server.cli.ImportSqliteCommand;
import server.importer.DesktopFixture;
import server.support.ApiClient;
import server.support.ApiClient.Response;
import server.support.TestClockConfiguration;
import server.support.TestDatabase;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static server.support.ApiClient.json;

/**
 * The P4.5 acceptance criteria against PostgreSQL 16, with desktop databases written by the
 * desktop app's own code ({@link DesktopFixture}):
 * <ol>
 *     <li>importing the seeded database gives the expected counts;</li>
 *     <li>imported users sign in through the API with their desktop passwords;</li>
 *     <li>a username clash is renamed, and the report says so;</li>
 *     <li>importing the same file again is refused without {@code --force};</li>
 *     <li>a dry run writes nothing (not even the security log or {@code imports}).</li>
 * </ol>
 * Plus merge-by-email, {@code --include-admins}, and a database failure in the middle of the
 * import, which leaves no partial data.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "cwc.password-iterations=1000",
        "cwc.trusted-proxies=127.0.0.1,::1"})
@Import(TestClockConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class ImportSqliteIT {

    private static final List<String> TABLES = List.of("accounts", "sessions", "source_reports", "purity_reports",
            "security_log", "imports", "login_failures", "revoked_sessions", "app_settings");
    private static final Pattern REPORT_LINE = Pattern.compile("ImportSqliteCommand\\s*:\\s(.*)");
    private static final AtomicInteger ADDRESSES = new AtomicInteger();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", TestDatabase::url);
    }

    @LocalServerPort
    int port;

    @Autowired
    ImportSqliteCommand command;

    @TempDir
    Path dir;

    private Path desktopDb;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        desktopDb = dir.resolve("cwc.db");
        DesktopFixture.seed(desktopDb);
    }

    private static JdbcClient db() {
        return TestDatabase.jdbc();
    }

    private static int count(String table) {
        return db().sql("select count(*) from " + table).query(Integer.class).single();
    }

    private static Map<String, Integer> counts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String table : TABLES) {
            counts.put(table, count(table));
        }
        return counts;
    }

    private int run(String... args) {
        List<String> all = new ArrayList<>();
        all.add(desktopDb.toString());
        all.addAll(List.of(args));
        return command.run(all);
    }

    private ApiClient desktop() {
        return ApiClient.desktop(port, "10.45." + (ADDRESSES.get() / 250) + "." + (ADDRESSES.incrementAndGet() % 250 + 1));
    }

    private Response login(String username, String password) {
        ApiClient client = desktop();
        Response r = client.post("/api/v1/auth/login", json("username", username, "password", password));
        if (r.status() == 200) {
            client.useToken(r.json().path("token").asString());
            Response me = client.get("/api/v1/auth/me");
            assertEquals(200, me.status(), me::toString);
            return me;
        }
        return r;
    }

    private void register(String username, String email, String password) {
        Response r = desktop().post("/api/v1/auth/register", json("username", username, "accountType", "User",
                "firstName", "Server", "lastName", "Person", "email", email, "password", password));
        assertEquals(201, r.status(), r::toString);
    }

    private static UUID accountId(String username) {
        return db().sql("select id from accounts where username = :u and deleted_at is null").param("u", username)
                .query(UUID.class).single();
    }

    /** The report lines printed since {@code from} (the log prefix removed). */
    private static List<String> reportLines(CapturedOutput output, int from) {
        List<String> lines = new ArrayList<>();
        for (String line : output.getOut().substring(from).split("\\R")) {
            Matcher m = REPORT_LINE.matcher(line);
            if (m.find()) {
                lines.add(m.group(1));
            }
        }
        return lines;
    }

    private List<Instant> desktopReportTimes() {
        List<Instant> times = new ArrayList<>();
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + desktopDb);
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("select reported_at_ms from water_source_reports order by report_number")) {
            while (rs.next()) {
                times.add(Instant.ofEpochMilli(rs.getLong(1)));
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return times;
    }

    @Test
    void importsTheSeededDatabaseAndItsUsersSignInWithTheirDesktopPasswords(CapturedOutput output) {
        assertEquals(ImportSqliteCommand.EXIT_IMPORTED, run());

        // 1: the expected counts
        assertEquals(4, count("accounts"), "alice, bob, Carol, dave; root is an administrator");
        assertEquals(DesktopFixture.SOURCE_REPORTS, count("source_reports"));
        assertEquals(DesktopFixture.PURITY_REPORTS, count("purity_reports"));
        assertEquals(1, count("imports"));
        assertEquals(1, count("security_log"), "one IMPORTED event");
        Map<String, Object> event = db().sql("select event_type, actor_name, actor_id, subject_name, detail"
                + " from security_log").query().singleRow();
        assertEquals("IMPORTED", event.get("event_type"));
        assertEquals("import-sqlite", event.get("actor_name"));
        assertNull(event.get("actor_id"));
        assertTrue(((String) event.get("subject_name")).startsWith("sha256:"));
        Map<String, Object> record = db().sql("select options, forced, summary::text as summary from imports")
                .query().singleRow();
        assertEquals("--on-conflict=skip", record.get("options"));
        assertTrue(((String) record.get("summary")).contains("\"imported\": 4"), record.toString());

        assertEquals(List.of(accountId("alice"), accountId("alice"), accountId("bob")),
                db().sql("select reporter_id from source_reports where number <= 3 order by number")
                        .query(UUID.class).list());
        assertEquals(1, db().sql("select count(*) from source_reports where reporter_name = 'erin'"
                + " and reporter_id is null").query(Integer.class).single(), "deleted on the desktop: no account");
        assertEquals(desktopReportTimes(), db().sql("select reported_at from source_reports order by number")
                .query((rs, n) -> rs.getObject(1, OffsetDateTime.class).toInstant()).list(), "original times kept");
        assertEquals(Boolean.TRUE, db().sql("select banned from accounts where username = 'dave'")
                .query(Boolean.class).single());

        // 2: sign in with the desktop passwords (1,000 and the default 210,000 iterations)
        assertEquals("User", login("alice", DesktopFixture.PASSWORD_ALICE).json()
                .path("accountType").asString());
        assertEquals("Worker", login("BOB", DesktopFixture.PASSWORD_BOB).json()
                .path("accountType").asString());
        assertEquals("Manager", login("Carol", DesktopFixture.PASSWORD_CAROL).json()
                .path("accountType").asString());
        assertEquals(401, login("alice", "wrongpass1").status());
        assertNotEquals(200, login("dave", DesktopFixture.PASSWORD_DAVE).status(), "still banned");
        assertEquals(401, login("root", DesktopFixture.PASSWORD_ROOT).status(), "administrators are left out");

        String out = output.getOut();
        assertTrue(out.contains("skipped: root: administrator; --include-admins imports administrators"), out);
        assertTrue(!out.contains("@example.org") && !out.contains("pbkdf2-sha256$"), "no e-mail or hash printed");
    }

    @Test
    void aClashIsRenamedAndReported(CapturedOutput output) {
        register("Alice", "someone@example.org", "serverpass1");
        assertEquals(ImportSqliteCommand.EXIT_IMPORTED, run("--on-conflict=rename"));
        assertTrue(output.getOut().contains("renamed: alice -> alice-2"), output::getOut);
        assertEquals(200, login("alice-2", DesktopFixture.PASSWORD_ALICE).status());
        assertEquals(200, login("Alice", "serverpass1").status(), "the server's Alice is untouched");
        assertEquals(401, login("Alice", DesktopFixture.PASSWORD_ALICE).status());
        assertEquals(2, db().sql("select count(*) from source_reports where reporter_name = 'alice-2' and reporter_id = :id")
                .param("id", accountId("alice-2")).query(Integer.class).single());
    }

    @Test
    void skipIsTheDefaultAndHoldsBackTheReports(CapturedOutput output) {
        register("Alice", "someone@example.org", "serverpass1");
        assertEquals(ImportSqliteCommand.EXIT_IMPORTED, run());
        assertTrue(output.getOut().contains("skipped: alice: the username is taken on the server"), output::getOut);
        assertEquals(0, db().sql("select count(*) from source_reports where reporter_id = :id")
                .param("id", accountId("Alice")).query(Integer.class).single());
        assertEquals(DesktopFixture.SOURCE_REPORTS - 2, count("source_reports"));
    }

    @Test
    void mergeByEmailGivesTheReportsToTheExistingAccount(CapturedOutput output) {
        register("ALICE", "Alice@Example.org", "serverpass1");
        register("bob", "not-bob@example.org", "serverpass2");
        assertEquals(ImportSqliteCommand.EXIT_IMPORTED, run("--on-conflict=merge-by-email"));
        String out = output.getOut();
        assertTrue(out.contains("merged into: alice -> ALICE (same e-mail address)"), out);
        assertTrue(out.contains("renamed: bob -> bob-2"), out);
        assertEquals(2, db().sql("select count(*) from source_reports where reporter_id = :id")
                .param("id", accountId("ALICE")).query(Integer.class).single());
        assertEquals(200, login("ALICE", "serverpass1").status(), "the existing password is kept");
        assertEquals(401, login("ALICE", DesktopFixture.PASSWORD_ALICE).status());
        assertEquals("User", login("ALICE", "serverpass1").json().path("accountType").asString());
        assertEquals(200, login("bob-2", DesktopFixture.PASSWORD_BOB).status());
    }

    @Test
    void withSkipReportsWithoutAnAccountAreHeldBackIfTheirNameIsTaken(CapturedOutput output) {
        // erin was deleted on the desktop; the server has an ERIN of its own.
        register("ERIN", "erin@elsewhere.example.org", "serverpass1");
        assertEquals(ImportSqliteCommand.EXIT_IMPORTED, run());
        assertTrue(output.getOut().contains("held back: erin: no account in the file, and the name belongs to a"
                + " server account"), output::getOut);
        assertEquals(0, db().sql("select count(*) from source_reports where lower(reporter_name) = 'erin'"
                + " or reporter_id = :id").param("id", accountId("ERIN")).query(Integer.class).single());
        assertEquals(DesktopFixture.SOURCE_REPORTS - 1, count("source_reports"));
    }

    @Test
    void withRenameReportsWithoutAnAccountGetAFreeNameAndKeepTheirs(CapturedOutput output) {
        // A report by "alice-3", who has no account in the file: alice must not be renamed to alice-3.
        DesktopFixture.sql(desktopDb, "INSERT INTO water_source_reports VALUES (6, 'alice-3', "
                + DesktopFixture.START.toEpochMilli() + ", 1.0, 2.0, 'Lake', 'Clear')");
        register("Alice", "someone@example.org", "serverpass1");
        register("alice-2", "other@example.org", "serverpass2");
        register("Erin", "erin@elsewhere.example.org", "serverpass3");
        assertEquals(ImportSqliteCommand.EXIT_IMPORTED, run("--on-conflict=rename"));
        String out = output.getOut();
        assertTrue(out.contains("renamed: alice -> alice-4"), out);
        assertTrue(out.contains("renamed: erin -> erin-2 (no account in the file"), out);
        assertEquals(List.of("alice-3"), db().sql("select reporter_name from source_reports where reporter_id is null"
                + " and reporter_name like 'alice%'").query(String.class).list());
        assertEquals(List.of("erin-2"), db().sql("select reporter_name from source_reports where reporter_id is null"
                + " and reporter_name like 'erin%'").query(String.class).list());
        assertEquals(0, db().sql("select count(*) from source_reports where reporter_name = 'Erin'"
                + " or reporter_id = :id").param("id", accountId("Erin")).query(Integer.class).single());
        assertEquals(200, login("alice-4", DesktopFixture.PASSWORD_ALICE).status());
    }

    @Test
    void aConstraintFailurePrintsNoRowData(CapturedOutput output) {
        Map<String, Integer> before = counts();
        db().sql("alter table accounts add constraint import_test_no_bob check (username <> 'bob') not valid").update();
        try {
            assertEquals(ImportSqliteCommand.EXIT_REFUSED, run());
        } finally {
            db().sql("alter table accounts drop constraint import_test_no_bob").update();
        }
        // only the command's own lines: the test setup logs the seeded accounts itself
        String out = output.getOut().lines().filter(line -> line.contains("ImportSqliteCommand"))
                .collect(java.util.stream.Collectors.joining("\n"));
        assertTrue(out.contains("database error, SQLState 23514 (a constraint was violated), constraint"
                + " import_test_no_bob, table accounts"), out);
        for (String leaked : List.of("Failing row", "pbkdf2", "@example.org", "Detail", "Worker")) {
            assertTrue(!out.contains(leaked), leaked + " printed: " + out);
        }
        assertEquals(before, counts());
    }

    @Test
    void includeAdminsImportsTheAdministrator() {
        assertEquals(ImportSqliteCommand.EXIT_IMPORTED, run("--include-admins"));
        assertEquals("Admin", login("root", DesktopFixture.PASSWORD_ROOT).json()
                .path("accountType").asString());
        assertEquals(5, count("accounts"));
    }

    @Test
    void theSameFileIsRefusedWithoutForce(CapturedOutput output) {
        assertEquals(ImportSqliteCommand.EXIT_IMPORTED, run());
        Map<String, Integer> after = counts();
        assertEquals(ImportSqliteCommand.EXIT_REFUSED, run());
        assertTrue(output.getOut().contains("This file was already imported"), output::getOut);
        assertEquals(after, counts(), "nothing written");

        int from = output.getOut().length();
        assertEquals(ImportSqliteCommand.EXIT_IMPORTED, run("--force"));
        List<String> lines = reportLines(output, from);
        assertTrue(lines.contains("Accounts: 0 imported, 0 renamed, 0 merged, 5 skipped, 0 rejected"), lines::toString);
        assertEquals(2, count("imports"), "recorded again");
        assertEquals(Boolean.TRUE, db().sql("select forced from imports order by id desc limit 1")
                .query(Boolean.class).single());
        assertEquals(after.get("accounts"), count("accounts"));
        assertEquals(after.get("source_reports"), count("source_reports"), "no duplicated reports");
        assertEquals(after.get("purity_reports"), count("purity_reports"));
    }

    @Test
    void aDryRunWritesNothingAndPrintsTheSameReport(CapturedOutput output) {
        register("Alice", "someone@example.org", "serverpass1");
        Map<String, Integer> before = counts();
        long lastEvent = db().sql("select coalesce(max(id), 0) from security_log").query(Long.class).single();

        int from = output.getOut().length();
        assertEquals(ImportSqliteCommand.EXIT_IMPORTED, run("--dry-run", "--on-conflict=rename", "--include-admins"));
        List<String> dry = reportLines(output, from);
        assertEquals(before, counts(), "nothing written, not even the security log or imports");
        assertEquals(lastEvent, (long) db().sql("select coalesce(max(id), 0) from security_log")
                .query(Long.class).single());
        assertTrue(dry.get(0).startsWith("DRY RUN, no rows were written. Import of cwc.db"), dry.get(0));

        from = output.getOut().length();
        assertEquals(ImportSqliteCommand.EXIT_IMPORTED, run("--on-conflict=rename", "--include-admins"));
        List<String> real = reportLines(output, from);
        assertEquals(dry.get(0).replace("DRY RUN, no rows were written. ", "").replace(" --dry-run", ""), real.get(0));
        assertEquals(dry.subList(1, dry.size()), real.subList(1, real.size()), "the same report");
        assertEquals(before.get("accounts") + 5, count("accounts"));
    }

    @Test
    void aDatabaseFailureInTheMiddleLeavesNothingBehind(CapturedOutput output) {
        Map<String, Integer> before = counts();
        // Fails on the last purity report: accounts and source reports are written by then.
        db().sql("""
                create function fail_import() returns trigger language plpgsql as $$
                begin
                    if new.reporter_name = 'Carol' then
                        raise exception 'simulated failure';
                    end if;
                    return new;
                end;
                $$""").update();
        db().sql("create trigger fail_import before insert on purity_reports for each row execute function fail_import()")
                .update();
        try {
            assertEquals(ImportSqliteCommand.EXIT_REFUSED, run());
        } finally {
            db().sql("drop trigger fail_import on purity_reports").update();
            db().sql("drop function fail_import()").update();
        }
        assertTrue(output.getOut().contains("The import failed and was rolled back, nothing was written"),
                output::getOut);
        assertTrue(output.getOut().contains("SQLState P0001 (raised by a database function or trigger)"),
                output::getOut);
        assertTrue(!output.getOut().contains("simulated failure"), "no database message text");
        assertEquals(before, counts(), "no partial data");

        assertEquals(ImportSqliteCommand.EXIT_IMPORTED, run(), "a retry works");
        assertNotNull(accountId("alice"));
    }
}
