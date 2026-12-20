package server.importer;

import model.AccountType;
import model.WaterPurityReport;
import model.WaterSourceReport;
import model.security.PasswordHasher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The checks of an untrusted desktop database: what is refused as a whole, and which rows
 * are refused one by one (never loaded, never thrown).
 */
class DesktopDatabaseTest {

    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-03-01T10:00:00Z"), ZoneOffset.UTC);

    @TempDir
    Path dir;

    private static <T> List<DesktopRow<T>> collect(java.util.function.Consumer<java.util.function.Consumer<DesktopRow<T>>> reader) {
        List<DesktopRow<T>> rows = new ArrayList<>();
        reader.accept(rows::add);
        return rows;
    }

    private static <T> List<T> valid(List<DesktopRow<T>> rows) {
        return rows.stream().filter(r -> r instanceof DesktopRow.Valid<T>).map(r -> ((DesktopRow.Valid<T>) r).value())
                .toList();
    }

    private static <T> Map<String, String> invalid(List<DesktopRow<T>> rows) {
        return rows.stream().filter(r -> r instanceof DesktopRow.Invalid<T>).map(r -> (DesktopRow.Invalid<T>) r)
                .collect(Collectors.toMap(DesktopRow.Invalid::what, DesktopRow.Invalid::reason, (a, b) -> a + " | " + b));
    }

    private String refusal(Path file) {
        return assertThrows(DesktopFileException.class, () -> DesktopDatabase.open(file, CLOCK).close()).getMessage();
    }

    @Test
    void readsTheSeededDatabaseWrittenByTheDesktopApp() throws IOException {
        Path file = dir.resolve("cwc.db");
        DesktopFixture.seed(file);
        byte[] before = Files.readAllBytes(file);
        try (DesktopDatabase db = DesktopDatabase.open(file, CLOCK)) {
            assertEquals(3, db.schemaVersion());
            List<DesktopRow<DesktopAccount>> accounts = collect(db::accounts);
            assertEquals(DesktopFixture.ACCOUNTS, accounts.size());
            Map<String, DesktopAccount> byName = valid(accounts).stream()
                    .collect(Collectors.toMap(DesktopAccount::username, Function.identity()));
            assertEquals(List.of("Carol", "alice", "bob", "dave", "root"), byName.keySet().stream().sorted().toList());
            assertEquals(AccountType.Admin, byName.get("root").type());
            assertEquals(AccountType.Manager, byName.get("Carol").type());
            assertTrue(byName.get("dave").banned());
            assertFalse(byName.get("alice").banned());
            assertEquals(PasswordHasher.DEFAULT_ITERATIONS, PasswordHasher.iterationsOf(byName.get("Carol").passwordHash())
                    .orElseThrow());
            assertEquals(PasswordHasher.MIN_ITERATIONS, PasswordHasher.iterationsOf(byName.get("alice").passwordHash())
                    .orElseThrow());
            assertTrue(new PasswordHasher().verify(DesktopFixture.PASSWORD_ALICE.toCharArray(),
                    byName.get("alice").passwordHash()));
            assertFalse(byName.get("alice").toString().contains("pbkdf2"), "no hash in toString");
            assertFalse(byName.get("alice").toString().contains("@"), "no e-mail in toString");

            List<WaterSourceReport> source = valid(collect(db::sourceReports));
            assertEquals(DesktopFixture.SOURCE_REPORTS, source.size());
            assertEquals(List.of(1, 2, 3, 4, 5), source.stream().map(WaterSourceReport::getReportNumber).toList());
            assertEquals("erin", source.get(3).getReporter());
            List<WaterPurityReport> purity = valid(collect(db::purityReports));
            assertEquals(DesktopFixture.PURITY_REPORTS, purity.size());
            assertEquals(120.5, purity.get(0).getVirusPpm());
        }
        assertArrayEquals(before, Files.readAllBytes(file), "opened read-only: the file is unchanged");
        assertFalse(Files.exists(dir.resolve("cwc.db-journal")));
    }

    @Test
    void readsOlderSchemaVersions() {
        Path v1 = dir.resolve("v1.db");
        DesktopFixture.emptyOfVersion(v1, 1);
        DesktopFixture.sql(v1, "INSERT INTO accounts (username_key, username, account_type, password_hash, first_name,"
                        + " last_name, email) VALUES ('old', 'Old', 'User', '"
                        + new PasswordHasher(PasswordHasher.MIN_ITERATIONS).hash("secret1".toCharArray())
                        + "', 'Old', 'Timer', 'old@example.org')",
                "INSERT INTO water_source_reports VALUES (1, 'Old', 1600000000000, 1.5, 2.5, 'Pond', 'Clear')");
        try (DesktopDatabase db = DesktopDatabase.open(v1, CLOCK)) {
            assertEquals(1, db.schemaVersion());
            DesktopAccount old = valid(collect(db::accounts)).get(0);
            assertEquals("Old", old.username());
            assertFalse(old.banned(), "schema 1 has no bans");
            assertEquals(1, valid(collect(db::sourceReports)).size());
            assertEquals(0, collect(db::purityReports).size(), "schema 1 has no purity reports");
        }
        Path v2 = dir.resolve("v2.db");
        DesktopFixture.emptyOfVersion(v2, 2);
        try (DesktopDatabase db = DesktopDatabase.open(v2, CLOCK)) {
            assertEquals(2, db.schemaVersion());
        }
    }

    @Test
    void refusesFilesThatAreNotSqlite() throws IOException {
        Path text = Files.writeString(dir.resolve("notes.db"), "just some text, long enough to be more than a header? "
                .repeat(5));
        assertTrue(refusal(text).contains("Not an SQLite database"));
        assertTrue(refusal(Files.createFile(dir.resolve("empty.db"))).contains("Not an SQLite database"));
        assertTrue(refusal(dir).contains("Not a file"));
        assertTrue(refusal(dir.resolve("missing.db")).contains("Not a file"));
    }

    @Test
    void refusesOtherSqliteDatabases() {
        Path plain = dir.resolve("plain.db");
        DesktopFixture.sql(plain, "CREATE TABLE t (x TEXT)");
        assertTrue(refusal(plain).contains("no schema version"));

        Path newer = dir.resolve("newer.db");
        DesktopFixture.seed(newer);
        DesktopFixture.sql(newer, "PRAGMA user_version = 4");
        assertTrue(refusal(newer).contains("schema version 4"));

        Path extraTable = dir.resolve("extra.db");
        DesktopFixture.seed(extraTable);
        DesktopFixture.sql(extraTable, "CREATE TABLE secrets (x TEXT)");
        assertTrue(refusal(extraTable).contains("secrets"));

        Path view = dir.resolve("view.db");
        DesktopFixture.seed(view);
        DesktopFixture.sql(view, "CREATE VIEW v AS SELECT 1");
        assertTrue(refusal(view).contains("view"));

        Path extraColumn = dir.resolve("column.db");
        DesktopFixture.seed(extraColumn);
        DesktopFixture.sql(extraColumn, "ALTER TABLE accounts ADD COLUMN role TEXT");
        assertTrue(refusal(extraColumn).contains("columns"));

        Path missing = dir.resolve("missing-table.db");
        DesktopFixture.seed(missing);
        DesktopFixture.sql(missing, "DROP TABLE app_settings");
        assertTrue(refusal(missing).contains("app_settings"));

        Path generated = dir.resolve("generated.db");
        DesktopFixture.unconstrained(generated);
        DesktopFixture.sql(generated, "DROP TABLE app_settings",
                "CREATE TABLE app_settings (key TEXT, value TEXT, v2 TEXT GENERATED ALWAYS AS (value || 'x'))");
        assertTrue(refusal(generated).contains("generated"));

        Path wal = dir.resolve("wal.db");
        DesktopFixture.seed(wal);
        DesktopFixture.sql(wal, "PRAGMA journal_mode = WAL");
        assertTrue(refusal(wal).contains("WAL"));
    }

    @Test
    void refusesDamagedFilesAndUnfinishedTransactions() throws IOException {
        Path damaged = dir.resolve("damaged.db");
        DesktopFixture.seed(damaged);
        long size = Files.size(damaged);
        try (RandomAccessFile raf = new RandomAccessFile(damaged.toFile(), "rw")) {
            byte[] junk = new byte[(int) Math.min(4096, size - 4096)];
            Arrays.fill(junk, (byte) 0x5a);
            raf.seek(4096);
            raf.write(junk);
        }
        refusal(damaged);

        Path truncated = dir.resolve("truncated.db");
        DesktopFixture.seed(truncated);
        try (RandomAccessFile raf = new RandomAccessFile(truncated.toFile(), "rw")) {
            raf.setLength(Files.size(truncated) / 2);
        }
        refusal(truncated);

        Path journal = dir.resolve("journal.db");
        DesktopFixture.seed(journal);
        Files.write(dir.resolve("journal.db-journal"), "pending".getBytes(StandardCharsets.US_ASCII));
        assertTrue(refusal(journal).contains("unfinished transaction"));
    }

    @Test
    void hostileAccountRowsAreRefusedOneByOne() {
        Path file = dir.resolve("hostile.db");
        DesktopFixture.unconstrained(file);
        String hash = new PasswordHasher(PasswordHasher.MIN_ITERATIONS).hash("secret1".toCharArray());
        String tooManyIterations = "pbkdf2-sha256$10000000$" + hash.split("\\$")[2] + "$" + hash.split("\\$")[3];
        DesktopFixture.sql(file,
                DesktopFixture.accountRow("good", "User"),
                // 2 MB username: never loaded, just refused
                "INSERT INTO accounts SELECT 'huge', printf('%.*c', 2000000, 'x'), 'User', '" + hash
                        + "', 'A', 'B', 'a@example.org', '', '', 0",
                "INSERT INTO accounts VALUES ('blob', x'00ff', 'User', '" + hash + "', 'A', 'B', 'a@example.org', '', '', 0)",
                "INSERT INTO accounts VALUES ('e​ve', 'e​ve', 'User', '" + hash
                        + "', 'A', 'B', 'a@example.org', '', '', 0)",
                // Invisible letters and symbols: refused like the format characters above.
                "INSERT INTO accounts VALUES ('ha\u3164na', 'ha\u3164na', 'User', '" + hash
                        + "', 'A', 'B', 'a@example.org', '', '', 0)",
                "INSERT INTO accounts VALUES ('br\u2800il', 'br\u2800il', 'User', '" + hash
                        + "', 'A', 'B', 'a@example.org', '', '', 0)",
                "INSERT INTO accounts VALUES ('mallory', 'Trudy', 'User', '" + hash + "', 'A', 'B', 'a@example.org', '', '', 0)",
                "INSERT INTO accounts VALUES ('root2', 'root2', 'Root', '" + hash + "', 'A', 'B', 'a@example.org', '', '', 0)",
                "INSERT INTO accounts VALUES ('plain', 'plain', 'User', 'secret1', 'A', 'B', 'a@example.org', '', '', 0)",
                "INSERT INTO accounts VALUES ('slow', 'slow', 'User', '" + tooManyIterations
                        + "', 'A', 'B', 'a@example.org', '', '', 0)",
                "INSERT INTO accounts VALUES ('mail', 'mail', 'User', '" + hash + "', 'A', 'B', 'not-an-address', '', '', 0)",
                "INSERT INTO accounts VALUES ('ban', 'ban', 'User', '" + hash + "', 'A', 'B', 'a@example.org', '', '', 2)",
                "INSERT INTO accounts VALUES ('phone', 'phone', 'User', '" + hash
                        + "', 'A', 'B', 'a@example.org', char(49, 10, 50), '', 0)",
                "INSERT INTO accounts VALUES ('nul', 'nul', 'User', '" + hash
                        + "', 'A', 'B', 'a@example.org', '', 'x' || char(0) || 'y', 0)",
                "INSERT INTO accounts VALUES ('seven', 'seven', 'User', '" + hash + "', 'A', 'B', 'a@example.org', '', '', 'yes')",
                "INSERT INTO accounts VALUES ('nulltype', 'nulltype', NULL, '" + hash
                        + "', 'A', 'B', 'a@example.org', '', '', 0)");
        try (DesktopDatabase db = DesktopDatabase.open(file, CLOCK)) {
            List<DesktopRow<DesktopAccount>> rows = collect(db::accounts);
            assertEquals(List.of("good"), valid(rows).stream().map(DesktopAccount::username).toList());
            Map<String, String> refused = invalid(rows);
            assertEquals(15, refused.size(), refused::toString);
            assertTrue(refused.get("huge").contains("too long"), refused::toString);
            assertTrue(refused.get("blob").contains("binary data"), refused::toString);
            assertTrue(refused.get("e\\u200Bve").contains("invisible"), refused::toString);
            assertTrue(refused.get("ha\\u3164na").contains("invisible"), refused::toString);
            assertTrue(refused.get("br\\u2800il").contains("invisible"), refused::toString);
            assertTrue(refused.get("Trudy").contains("does not match"), refused::toString);
            assertTrue(refused.get("root2").contains("account type Root is not one of"), refused::toString);
            assertTrue(refused.get("plain").contains("password hash"), refused::toString);
            assertTrue(refused.get("slow").contains("password hash"), refused::toString);
            assertTrue(refused.get("mail").contains("email"), refused::toString);
            assertTrue(refused.get("ban").contains("banned"), refused::toString);
            assertTrue(refused.get("phone").contains("control characters"), refused::toString);
            assertTrue(refused.get("nul").contains("control characters"), refused::toString);
            assertTrue(refused.get("seven").contains("banned is text instead of a whole number"), refused::toString);
            assertTrue(refused.get("nulltype").contains("missing"), refused::toString);
            assertFalse(refused.toString().contains(hash.split("\\$")[3]), "no hash in the reasons");
        }
    }

    @Test
    void hostileReportRowsAreRefusedOneByOne() {
        Path file = dir.resolve("reports.db");
        DesktopFixture.unconstrained(file);
        long now = CLOCK.millis();
        DesktopFixture.sql(file,
                "INSERT INTO water_source_reports VALUES (1, 'alice', " + now + ", 1.0, 2.0, 'Lake', 'Clear')",
                "INSERT INTO water_source_reports VALUES (2, 'alice', " + now + ", 0.0/0.0, 2.0, 'Lake', 'Clear')",
                "INSERT INTO water_source_reports VALUES (3, 'alice', " + now + ", 1.0, 1e999, 'Lake', 'Clear')",
                "INSERT INTO water_source_reports VALUES (4, 'alice', " + now + ", 91.0, 2.0, 'Lake', 'Clear')",
                "INSERT INTO water_source_reports VALUES (5, 'alice', " + now + ", 1.0, 2.0, 'Sea', 'Clear')",
                "INSERT INTO water_source_reports VALUES (6, 'alice', " + (now + 3L * 86_400_000) + ", 1.0, 2.0, 'Lake', 'Clear')",
                "INSERT INTO water_source_reports VALUES (7, 'alice', 'yesterday', 1.0, 2.0, 'Lake', 'Clear')",
                "INSERT INTO water_source_reports VALUES (0, 'alice', " + now + ", 1.0, 2.0, 'Lake', 'Clear')",
                "INSERT INTO water_source_reports VALUES (8, 'alice', " + now + ", 1.0, 2.0, 'Lake', 'Clear')",
                "INSERT INTO water_source_reports VALUES (8, 'alice', " + now + ", 1.0, 2.0, 'Lake', 'Clear')",
                "INSERT INTO water_source_reports VALUES (9, x'00', " + now + ", 1.0, 2.0, 'Lake', 'Clear')",
                "INSERT INTO water_source_reports VALUES (10, 'alice', " + now + ", 'north', 2.0, 'Lake', 'Clear')",
                "INSERT INTO water_purity_reports VALUES (1, 'bob', " + now + ", 1.0, 2.0, 'Safe', 0, 1000000)",
                "INSERT INTO water_purity_reports VALUES (2, 'bob', " + now + ", 1.0, 2.0, 'Safe', -1, 0)",
                "INSERT INTO water_purity_reports VALUES (3, 'bob', " + now + ", 1.0, 2.0, 'Safe', 0, 2e6)",
                "INSERT INTO water_purity_reports VALUES (4, 'bob', " + now + ", 1.0, 2.0, 'Safe', 0.0/0.0, 0)",
                "INSERT INTO water_purity_reports VALUES (5, 'bob', " + now + ", 1.0, 2.0, 'Dirty', 0, 0)",
                "INSERT INTO water_purity_reports VALUES (6, 'bob', " + now + ", 1.0, 2.0, 'Safe', 1e999, 0)");
        try (DesktopDatabase db = DesktopDatabase.open(file, CLOCK)) {
            List<DesktopRow<WaterSourceReport>> source = collect(db::sourceReports);
            assertEquals(List.of(1, 8), valid(source).stream().map(WaterSourceReport::getReportNumber).toList());
            Map<String, String> refused = invalid(source);
            assertTrue(refused.get("source report 2").contains("missing"), refused::toString);
            assertTrue(refused.get("source report 3").contains("finite"), refused::toString);
            assertTrue(refused.get("source report 4").contains("atitude"), refused::toString);
            assertTrue(refused.get("source report 5").contains("water type Sea"), refused::toString);
            assertTrue(refused.get("source report 6").contains("future"), refused::toString);
            assertTrue(refused.get("source report 7").contains("text instead of a whole number"), refused::toString);
            assertTrue(refused.get("source report row 1").contains("out of range"), refused::toString);
            assertTrue(refused.get("source report 8").contains("twice"), refused::toString);
            assertTrue(refused.get("source report 9").contains("binary"), refused::toString);
            assertTrue(refused.get("source report 10").contains("instead of a number"), refused::toString);

            List<DesktopRow<WaterPurityReport>> purity = collect(db::purityReports);
            assertEquals(List.of(1), valid(purity).stream().map(WaterPurityReport::getReportNumber).toList());
            Map<String, String> refusedPurity = invalid(purity);
            assertEquals(5, refusedPurity.size(), refusedPurity::toString);
            assertTrue(refusedPurity.get("purity report 4").contains("missing"), refusedPurity::toString);
            assertTrue(refusedPurity.get("purity report 5").contains("Dirty"), refusedPurity::toString);
            assertTrue(refusedPurity.get("purity report 6").contains("finite"), refusedPurity::toString);
        }
    }

    @Test
    void showsInvisibleCharactersAndCutsLongValues() {
        assertEquals("a\\u202Eb\\u000Ac", ImportText.show("a‮b\nc"));
        assertEquals("ha\\u3164na\\u2800\\uFE0F\\u2028", ImportText.show("ha\u3164na\u2800\uFE0F\u2028"));
        assertEquals("x".repeat(ImportText.MAX_SHOWN) + "...", ImportText.show("x".repeat(500)));
        assertEquals("(unreadable)", ImportText.show(null));
    }
}
