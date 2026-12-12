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
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
    void hashesTheWholeFile() throws IOException {
        Path file = Files.writeString(dir.resolve("abc"), "abc");
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", ImportSqliteCommand.sha256(file));
    }
}
