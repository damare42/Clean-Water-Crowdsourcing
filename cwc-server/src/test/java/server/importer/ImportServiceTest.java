package server.importer;

import model.AccountType;
import model.WaterPurityReport;
import model.WaterSourceReport;
import model.security.PasswordHasher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import server.persistence.ServerEventType;
import server.support.InMemoryImportStore;
import server.support.InMemoryServerEventLog;
import server.support.InMemoryStorageConfiguration;
import server.support.NoOpTransactionManager;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The import rules (conflict modes, administrators, re-import, report mapping) without a
 * database. That everything is one transaction, that a dry run writes nothing and that
 * imported users can sign in is shown against PostgreSQL in {@code ImportSqliteIT}.
 */
class ImportServiceTest {

    private static final String SHA = "ab".repeat(32);
    @TempDir
    Path dir;

    private InMemoryImportStore store;
    private InMemoryServerEventLog events;
    private ImportService service;

    @BeforeEach
    void setUp() {
        store = new InMemoryImportStore();
        events = new InMemoryServerEventLog(new InMemoryStorageConfiguration.ResettableSecurityLogRepository());
        service = new ImportService(store, events, new NoOpTransactionManager(), DesktopDatabaseTest.CLOCK);
    }

    private Path seededFile() {
        Path file = dir.resolve("cwc.db");
        if (!file.toFile().exists()) {
            DesktopFixture.seed(file);
        }
        return file;
    }

    private ImportReport run(Path file, ConflictMode mode, boolean force, boolean includeAdmins) {
        try (DesktopDatabase db = DesktopDatabase.open(file, DesktopDatabaseTest.CLOCK)) {
            return service.run(db, SHA, "cwc.db", new ImportOptions(false, mode, force, includeAdmins));
        }
    }

    private InMemoryImportStore.Stored account(String username) {
        return store.accounts().get(username.toLowerCase());
    }

    @Test
    void importsTheSeededDatabase() {
        ImportReport report = run(seededFile(), ConflictMode.SKIP, false, false);

        assertEquals(4, report.accountsImported());
        assertEquals(1, report.accountsSkipped(), "root, an administrator");
        assertEquals(0, report.accountsRejected());
        assertFalse(report.hasRejections());
        assertEquals(List.of("Carol", "alice", "bob", "dave"),
                store.accounts().values().stream().map(InMemoryImportStore.Stored::username).sorted().toList());
        assertTrue(account("dave").account().banned(), "the ban is kept");
        assertEquals(AccountType.Manager, account("Carol").account().type());
        assertTrue(new PasswordHasher().verify(DesktopFixture.PASSWORD_ALICE.toCharArray(),
                account("alice").account().passwordHash()), "hash copied as it is");

        // All five source reports: none of them is root's (administrators cannot file reports).
        List<WaterSourceReport> source = store.sourceReports();
        assertEquals(DesktopFixture.SOURCE_REPORTS, report.sourceReports().imported());
        assertEquals(List.of(1, 2, 3, 4, 5), source.stream().map(WaterSourceReport::getReportNumber).toList());
        assertEquals(List.of("alice", "alice", "bob", "erin", "dave"),
                source.stream().map(WaterSourceReport::getReporter).toList());
        List<UUID> reporters = store.sourceReporters();
        assertEquals(account("alice").id(), reporters.get(0));
        assertNull(reporters.get(3), "erin was deleted on the desktop: no account");
        assertEquals(1, report.sourceReports().withoutAccount());
        try (DesktopDatabase db = DesktopDatabase.open(seededFile(), DesktopDatabaseTest.CLOCK)) {
            List<Object> desktop = new java.util.ArrayList<>();
            db.sourceReports(row -> desktop.add(((DesktopRow.Valid<WaterSourceReport>) row).value().getReportedAt()));
            assertEquals(desktop, source.stream().map(WaterSourceReport::getReportedAt).toList(),
                    "the original report times are kept");
        }
        assertEquals(33.7756, source.get(0).getLatitude());

        List<WaterPurityReport> purity = store.purityReports();
        assertEquals(DesktopFixture.PURITY_REPORTS, purity.size());
        assertEquals(120.5, purity.get(0).getVirusPpm());
        assertEquals(account("Carol").id(), store.purityReporters().get(2));

        assertEquals(1, store.imports().size());
        assertEquals("--on-conflict=skip", store.imports().get(0).options());
        assertTrue(store.imports().get(0).summary().contains("\"imported\":4"), store.imports().get(0).summary());
        InMemoryServerEventLog.Recorded event = events.all().get(0);
        assertEquals(ServerEventType.IMPORTED, event.type());
        assertEquals(ImportService.ACTOR, event.actor());
        assertEquals("sha256:" + SHA, event.subject());
        assertTrue(event.detail().contains("accounts 4 new"), event.detail());

        String lines = String.join("\n", report.lines());
        assertTrue(lines.contains("root: administrator; --include-admins imports administrators"), lines);
        assertTrue(lines.contains("new numbers: 1-5 -> 1-5"), lines);
        assertFalse(lines.contains("@example.org"), "no e-mail addresses in the report");
        assertFalse(lines.contains("pbkdf2-sha256$"), "no password hashes in the report");
    }

    @Test
    void newNumbersFollowTheServersReports() {
        store.addSourceReport(new WaterSourceReport(41, "someone", DesktopFixture.START, 1, 1,
                model.WaterSourceType.Lake, model.WaterSourceCondition.Clear), null);
        ImportReport report = run(seededFile(), ConflictMode.SKIP, false, false);
        assertEquals(List.of("1-5 -> 42-46"), report.sourceReports().numberMapping());
    }

    @Test
    void skipLeavesOutTheClashingAccountAndItsReports() {
        UUID existing = store.existing("ALICE", "someone@example.org");
        ImportReport report = run(seededFile(), ConflictMode.SKIP, false, false);
        assertEquals(3, report.accountsImported());
        assertEquals(2, report.accountsSkipped());
        assertEquals(2, report.sourceReports().heldBack());
        assertEquals(3, report.sourceReports().imported());
        assertFalse(store.sourceReporters().contains(existing), "never attached to the server's alice");
        assertTrue(String.join("\n", report.lines()).contains("alice: the username is taken on the server"));
    }

    @Test
    void renameGivesAFreeNameAndReportsIt() {
        store.existing("Alice", "alice@example.org");
        store.existing("alice-2", "x@example.org");
        ImportReport report = run(seededFile(), ConflictMode.RENAME, false, false);
        assertEquals(1, report.accountsRenamed());
        InMemoryImportStore.Stored renamed = account("alice-3");
        assertNotNull(renamed);
        assertEquals(AccountType.User, renamed.account().type());
        assertEquals("alice-3", store.sourceReports().get(0).getReporter());
        assertEquals(renamed.id(), store.sourceReporters().get(0));
        assertTrue(String.join("\n", report.lines()).contains("renamed: alice -> alice-3"), report.lines()::toString);
    }

    @Test
    void renameAvoidsNamesOfOtherAccountsInTheFile() {
        Path file = dir.resolve("names.db");
        DesktopFixture.unconstrained(file);
        DesktopFixture.sql(file, DesktopFixture.accountRow("sam", "User"), DesktopFixture.accountRow("sam-2", "User"));
        store.existing("sam", "other@example.org");
        ImportReport report = run(file, ConflictMode.RENAME, false, false);
        assertEquals(1, report.accountsImported());
        assertEquals(1, report.accountsRenamed());
        assertEquals(List.of("sam", "sam-2", "sam-3"), store.accounts().keySet().stream().sorted().toList());
    }

    @Test
    void mergeByEmailAttachesTheReportsToTheExistingAccount() {
        UUID alice = store.existing("Alice", " ALICE@example.org ");
        store.existing("bob", "not-bob@example.org");
        ImportReport report = run(seededFile(), ConflictMode.MERGE_BY_EMAIL, false, false);
        assertEquals(1, report.accountsMerged());
        assertEquals(1, report.accountsRenamed(), "bob's address differs: renamed instead");
        assertEquals(alice, store.sourceReporters().get(0));
        assertEquals("Alice", store.sourceReports().get(0).getReporter(), "the existing account's name");
        assertNull(account("alice").account(), "the existing account is kept as it is");
        assertNotNull(account("bob-2"));
        String lines = String.join("\n", report.lines());
        assertTrue(lines.contains("merged into: alice -> Alice (same e-mail address)"), lines);
        assertTrue(lines.contains("renamed: bob -> bob-2 (the server account with that username has another e-mail"
                + " address)"), lines);
    }

    @Test
    void reportsWithoutAnAccountNeverShowUnderAServerAccountsName() {
        // erin was deleted on the desktop; the server has an Erin of its own.
        UUID serverErin = store.existing("Erin", "erin@elsewhere.example.org");
        ImportReport skipped = run(seededFile(), ConflictMode.SKIP, false, false);
        assertEquals(1, skipped.reportersHeldBack());
        assertEquals(1, skipped.sourceReports().heldBack());
        assertTrue(store.sourceReports().stream().noneMatch(r -> r.getReporter().equalsIgnoreCase("erin")));
        assertTrue(String.join("\n", skipped.lines()).contains(
                "held back: erin: no account in the file, and the name belongs to a server account"), skipped.lines()::toString);
        assertTrue(String.join("\n", skipped.lines()).contains(
                "1 held back (with their account, or because their reporter's name is taken)"),
                skipped.lines()::toString);
        assertFalse(store.sourceReporters().contains(serverErin));

        setUp();
        store.existing("Erin", "erin@elsewhere.example.org");
        ImportReport renamed = run(seededFile(), ConflictMode.MERGE_BY_EMAIL, false, false);
        assertEquals(1, renamed.reportersRenamed());
        WaterSourceReport erins = store.sourceReports().get(3);
        assertEquals("erin-2", erins.getReporter());
        assertNull(store.sourceReporters().get(3), "still without an account");
        assertTrue(String.join("\n", renamed.lines()).contains("renamed: erin -> erin-2 (no account in the file"),
                renamed.lines()::toString);
    }

    @Test
    void renameNeverTakesTheNameOfAReporterWithoutAnAccount() {
        Path file = dir.resolve("orphans.db");
        DesktopFixture.unconstrained(file);
        long at = DesktopFixture.START.toEpochMilli();
        DesktopFixture.sql(file, DesktopFixture.accountRow("alice", "User"),
                "INSERT INTO water_source_reports VALUES (1, 'alice-3', " + at + ", 1, 2, 'Lake', 'Clear')",
                "INSERT INTO water_source_reports VALUES (2, 'admin', " + at + ", 1, 2, 'Lake', 'Clear')",
                "INSERT INTO water_source_reports VALUES (3, 'alice', " + at + ", 1, 2, 'Lake', 'Clear')");
        store.existing("ALICE", "a@example.org");
        store.existing("alice-2", "b@example.org");
        UUID admin = store.existing("Admin", "admin@example.org");
        ImportReport report = run(file, ConflictMode.RENAME, false, false);
        assertNotNull(account("alice-4"), "alice-3 is the name of a reporter in the file");
        assertNull(account("alice-3"));
        assertEquals(List.of("alice-3", "admin-2", "alice-4"),
                store.sourceReports().stream().map(WaterSourceReport::getReporter).toList());
        assertFalse(store.sourceReporters().contains(admin));
        assertEquals(1, report.reportersRenamed());
    }

    @Test
    void includeAdminsImportsAdministrators() {
        ImportReport report = run(seededFile(), ConflictMode.SKIP, false, true);
        assertEquals(5, report.accountsImported());
        assertEquals(AccountType.Admin, account("root").account().type());
    }

    @Test
    void reimportIsRefusedWithoutForceAndAddsNothingWithForceAndSkip() {
        run(seededFile(), ConflictMode.SKIP, false, false);
        ImportRefusedException refused = assertThrows(ImportRefusedException.class,
                () -> run(seededFile(), ConflictMode.SKIP, false, false));
        assertTrue(refused.getMessage().contains("already imported"), refused.getMessage());

        ImportReport again = run(seededFile(), ConflictMode.SKIP, true, false);
        assertEquals(0, again.accountsImported());
        assertEquals(5, again.accountsSkipped(), "4 clash with themselves, root is an administrator");
        assertEquals(4, again.sourceReports().heldBack());
        assertEquals(1, again.sourceReports().duplicates(), "erin's report is already there");
        assertEquals(DesktopFixture.SOURCE_REPORTS, store.sourceReports().size());
        assertEquals(DesktopFixture.PURITY_REPORTS, store.purityReports().size());
        assertEquals(2, store.imports().size(), "recorded again");
        assertTrue(store.imports().get(1).forced());
        assertTrue(String.join("\n", again.lines()).contains("imported 1 time(s) before"));
    }

    @Test
    void rejectedRowsAreReportedAndTheirReportsHeldBack() {
        Path file = dir.resolve("mixed.db");
        DesktopFixture.unconstrained(file);
        long at = DesktopFixture.START.toEpochMilli();
        DesktopFixture.sql(file,
                DesktopFixture.accountRow("good", "User"),
                DesktopFixture.accountRow("e‮ve", "User"),
                DesktopFixture.accountRow("twin", "User"),
                DesktopFixture.accountRow("Twin", "User"),
                "INSERT INTO water_source_reports VALUES (1, 'good', " + at + ", 1, 2, 'Lake', 'Clear')",
                "INSERT INTO water_source_reports VALUES (2, 'e‮ve', " + at + ", 1, 2, 'Lake', 'Clear')",
                "INSERT INTO water_source_reports VALUES (3, 'twin', " + at + ", 1, 2, 'Lake', 'Clear')",
                "INSERT INTO water_source_reports VALUES (4, 'gone​', " + at + ", 1, 2, 'Lake', 'Clear')",
                "INSERT INTO water_source_reports VALUES (5, 'good', " + at + ", 1, 2, 'Sea', 'Clear')",
                "INSERT INTO water_source_reports VALUES (6, 'gone', " + at + ", 3, 4, 'Lake', 'Clear')");
        ImportReport report = run(file, ConflictMode.SKIP, false, false);
        assertTrue(report.hasRejections());
        assertEquals(1, report.accountsImported());
        assertEquals(3, report.accountsRejected(), "e‮ve and both twins");
        assertEquals(2, report.sourceReports().imported(), "good's and gone's");
        assertEquals(2, report.sourceReports().heldBack());
        assertEquals(2, report.sourceReports().rejected(), "gone​ (invisible) and the Sea");
        assertEquals(List.of("1 -> 1", "6 -> 2"), report.sourceReports().numberMapping());
        String lines = String.join("\n", report.lines());
        assertTrue(lines.contains("rejected: e\\u202Eve: username:"), lines);
        assertTrue(lines.contains("rejected: twin: the username appears more than once in the file"), lines);
        assertFalse(lines.contains("‮"), "invisible characters are spelled out");
    }

    @Test
    void reportListsAreBounded() {
        ImportReport report = new ImportReport("f", SHA, 3, new ImportOptions(true, ConflictMode.SKIP, false, false));
        for (int i = 1; i <= ImportReport.MAX_LISTED + 5; i++) {
            report.accountRejected("user" + i, "bad");
            report.sourceReports().imported(2 * i, i, true);
        }
        List<String> lines = report.lines();
        assertTrue(lines.get(0).startsWith("DRY RUN, no rows were written."), lines.get(0));
        assertTrue(lines.contains("  ... and 5 more rejected"), lines::toString);
        assertTrue(lines.stream().anyMatch(l -> l.endsWith("... and 5 more ranges")));
        assertTrue(lines.size() < ImportReport.MAX_LISTED + 20);
    }
}
