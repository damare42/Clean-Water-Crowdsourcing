package server.cli;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import server.importer.ConflictMode;
import server.importer.DesktopFixture;
import server.importer.ImportOptions;
import server.importer.ImportService;
import server.support.InMemoryImportStore;
import server.support.InMemoryServerEventLog;
import server.support.InMemoryStorageConfiguration;
import server.support.NoOpTransactionManager;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.Duration;
import java.time.ZoneOffset;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code import-sqlite}'s arguments, exit codes and printed report, with in-memory storage.
 */
@ExtendWith(OutputCaptureExtension.class)
class ImportSqliteCommandTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-03-01T10:00:00Z"), ZoneOffset.UTC);

    @TempDir
    Path dir;

    private InMemoryImportStore store;
    private ImportSqliteCommand command;

    @BeforeEach
    void setUp() {
        store = new InMemoryImportStore();
        InMemoryServerEventLog events =
                new InMemoryServerEventLog(new InMemoryStorageConfiguration.ResettableSecurityLogRepository());
        command = new ImportSqliteCommand(new ImportService(store, events, new NoOpTransactionManager(), CLOCK), CLOCK);
    }

    @Test
    void parsesTheArguments() {
        ImportSqliteCommand.Arguments plain = ImportSqliteCommand.parse(List.of("cwc.db"));
        assertEquals(Path.of("cwc.db"), plain.file());
        assertEquals(new ImportOptions(false, ConflictMode.SKIP, false, false), plain.options());
        assertEquals(new ImportOptions(true, ConflictMode.MERGE_BY_EMAIL, true, true), ImportSqliteCommand.parse(
                List.of("--dry-run", "--on-conflict=merge-by-email", "x.db", "--force", "--include-admins")).options());
        assertEquals(ConflictMode.RENAME,
                ImportSqliteCommand.parse(List.of("--on-conflict", "rename", "x.db")).options().onConflict());
        for (List<String> bad : List.of(List.<String>of(), List.of("--dry-run"), List.of("a.db", "b.db"),
                List.of("a.db", "--on-conflict=overwrite"), List.of("a.db", "--on-conflict"),
                List.of("a.db", "--force", "--force"), List.of("a.db", "--on-conflict=skip", "--on-conflict=rename"),
                List.of("a.db", "--merge"), List.of("-"))) {
            assertNull(ImportSqliteCommand.parse(bad), bad::toString);
        }
    }

    @Test
    void wrongArgumentsPrintTheUsage(CapturedOutput output) {
        assertEquals(ImportSqliteCommand.EXIT_USAGE, command.run(List.of("--on-conflict=everything", "x.db")));
        assertTrue(output.getOut().contains("Usage: import-sqlite <file>"));
    }

    @Test
    void refusesFilesThatAreNotDesktopDatabases(CapturedOutput output) throws IOException {
        Path text = Files.writeString(dir.resolve("notes.db"), "hello ".repeat(50));
        assertEquals(ImportSqliteCommand.EXIT_REFUSED, command.run(List.of(text.toString())));
        assertEquals(ImportSqliteCommand.EXIT_REFUSED, command.run(List.of(dir.resolve("missing.db").toString())));
        assertTrue(output.getOut().contains("Refused, nothing was written: Not an SQLite database"), output::getOut);
        assertTrue(store.accounts().isEmpty());
    }

    @Test
    void importsAndPrintsTheReportThenRefusesTheSameFile(CapturedOutput output) {
        Path file = dir.resolve("cwc.db");
        DesktopFixture.seed(file);
        assertEquals(ImportSqliteCommand.EXIT_IMPORTED, command.run(List.of(file.toString())));
        String out = output.getOut();
        assertTrue(out.contains("Import of cwc.db (desktop schema version 3, SHA-256 "), out);
        assertTrue(out.contains("Accounts: 4 imported, 0 renamed, 0 merged, 1 skipped, 0 rejected"), out);
        assertTrue(out.contains("Water source reports: 5 imported (1 of them without an account)"), out);
        assertFalse(out.contains("@example.org"), "no e-mail addresses");
        assertFalse(out.contains("pbkdf2-sha256$"), "no password hashes");

        assertEquals(ImportSqliteCommand.EXIT_REFUSED, command.run(List.of(file.toString())));
        assertTrue(output.getOut().contains("This file was already imported"));
        assertEquals(ImportSqliteCommand.EXIT_IMPORTED, command.run(List.of(file.toString(), "--force")));
    }

    @Test
    void rejectedRowsGiveTheirOwnExitCode() {
        Path file = dir.resolve("mixed.db");
        DesktopFixture.unconstrained(file);
        DesktopFixture.sql(file, DesktopFixture.accountRow("good", "User"), DesktopFixture.accountRow("Bad Name", "User"));
        assertEquals(ImportSqliteCommand.EXIT_WITH_REJECTIONS, command.run(List.of(file.toString(), "--dry-run")));
    }

    @Test
    void refusesLinksDevicesAndPipesAtOnce(CapturedOutput output) throws Exception {
        Path file = dir.resolve("cwc.db");
        DesktopFixture.seed(file);
        Path link = Files.createSymbolicLink(dir.resolve("link.db"), file);
        List<Path> refused = new ArrayList<>(List.of(link, dir));
        Path fifo = dir.resolve("fifo.db");
        if (new ProcessBuilder("mkfifo", fifo.toString()).start().waitFor() == 0) {
            refused.add(fifo);
        }
        if (Files.exists(Path.of("/dev/zero"))) {
            refused.add(Path.of("/dev/zero"));
        }
        assertTrue(refused.size() >= 3, "a pipe or a device was tried: " + refused);
        for (Path path : refused) {
            int exit = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> command.run(List.of(path.toString())),
                    path::toString);
            assertEquals(ImportSqliteCommand.EXIT_REFUSED, exit, path::toString);
        }
        assertTrue(output.getOut().contains("Not a regular file (a link, folder, device or pipe)"), output::getOut);
        assertTrue(store.accounts().isEmpty());
    }

    @Test
    void refusesFilesOverTheSizeLimit(CapturedOutput output) {
        Path file = dir.resolve("cwc.db");
        DesktopFixture.seed(file);
        ImportSqliteCommand small = new ImportSqliteCommand(new ImportService(store,
                new InMemoryServerEventLog(new InMemoryStorageConfiguration.ResettableSecurityLogRepository()),
                new NoOpTransactionManager(), CLOCK), CLOCK, 4096);
        assertEquals(ImportSqliteCommand.EXIT_REFUSED, small.run(List.of(file.toString())));
        assertTrue(output.getOut().contains("larger than"), output::getOut);
    }

    @Test
    void importsAndRecordsExactlyThePrivateCopy() throws Exception {
        Path file = dir.resolve("cwc.db");
        DesktopFixture.seed(file);
        String before = sha256(Files.readAllBytes(file));
        List<Path> copies = new ArrayList<>();
        command.afterCopy((original, copy) -> {
            copies.add(copy);
            assertEquals(dir.resolve("cwc.db"), original);
            try {
                if (Files.getFileStore(copy).supportsFileAttributeView("posix")) {
                    assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(copy)));
                    assertEquals("rwx------",
                            PosixFilePermissions.toString(Files.getPosixFilePermissions(copy.getParent())));
                }
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            // The desktop app writes to the original while the import runs.
            DesktopFixture.sql(original, DesktopFixture.accountRow("late", "User"));
        });
        assertEquals(ImportSqliteCommand.EXIT_IMPORTED, command.run(List.of(file.toString())));
        assertFalse(store.accounts().containsKey("late"), "the row written meanwhile is not imported");
        assertEquals(before, store.imports().get(0).sha256(), "the hash of the bytes imported");
        assertNotEquals(before, sha256(Files.readAllBytes(file)));
        assertFalse(Files.exists(copies.get(0)), "the copy is deleted");
        assertFalse(Files.exists(copies.get(0).getParent()));
    }

    @Test
    void theCopyIsDeletedAfterARefusal() throws IOException {
        Path text = Files.writeString(dir.resolve("notes.db"), "hello ".repeat(50));
        List<Path> copies = new ArrayList<>();
        command.afterCopy((original, copy) -> copies.add(copy));
        assertEquals(ImportSqliteCommand.EXIT_REFUSED, command.run(List.of(text.toString())));
        assertEquals(1, copies.size());
        assertFalse(Files.exists(copies.get(0).getParent()));
    }

    @Test
    void describesDatabaseFailuresWithoutRowData() {
        java.sql.SQLException sql = new java.sql.SQLException("ERROR: new row for relation \"accounts\" violates check"
                + " constraint \"accounts_check\"\n  Detail: Failing row contains (0b1e..., bob, bob, Worker,"
                + " pbkdf2-sha256$1000$c2FsdA==, Bob, Tester, bob@example.org)", "23514");
        String described = ImportSqliteCommand.describeFailure(
                new org.springframework.dao.DataIntegrityViolationException("PreparedStatementCallback; " + sql.getMessage(),
                        sql));
        assertEquals("database error, SQLState 23514 (a constraint was violated), constraint accounts_check,"
                + " table accounts", described);
        assertEquals("IllegalStateException", ImportSqliteCommand.describeFailure(new IllegalStateException("bob")));
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
