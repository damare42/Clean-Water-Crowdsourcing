package server.cli;

import model.security.SecurityEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import server.importer.ConflictMode;
import server.importer.DesktopDatabase;
import server.importer.DesktopFileException;
import server.importer.ImportOptions;
import server.importer.ImportRefusedException;
import server.importer.ImportReport;
import server.importer.ImportService;
import server.importer.PrivateCopy;

import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code import-sqlite <file> [--dry-run] [--on-conflict=skip|rename|merge-by-email] [--force]
 * [--include-admins]}: imports a desktop app database (P4.5) in one transaction, then prints
 * the import report. The file is first copied once into a private temporary file and hashed
 * while copying ({@link PrivateCopy}); the copy is what is checked, imported and recorded. See
 * {@link ImportService} for the rules and {@link DesktopDatabase} for the checks of the file.
 * <p>
 * Exit codes: {@value #EXIT_IMPORTED} imported (or, with {@code --dry-run}, would be) with no
 * rejected rows; {@value #EXIT_REFUSED} nothing was written (not a desktop database, damaged,
 * imported before without {@code --force}, or the import failed and was rolled back);
 * {@value #EXIT_USAGE} wrong arguments; {@value #EXIT_WITH_REJECTIONS} imported (or would be),
 * but some rows were rejected as invalid (listed in the report).
 */
public class ImportSqliteCommand {

    private static final Logger LOGGER = LoggerFactory.getLogger(ImportSqliteCommand.class);

    /** The command name, the first program argument. */
    public static final String NAME = "import-sqlite";
    /** Imported, or would be in a dry run; nothing rejected. */
    public static final int EXIT_IMPORTED = 0;
    /** Nothing was written. */
    public static final int EXIT_REFUSED = 1;
    /** Wrong arguments. */
    public static final int EXIT_USAGE = 2;
    /** Imported (or would be), but some rows were rejected. */
    public static final int EXIT_WITH_REJECTIONS = 3;

    static final String USAGE = "Usage: import-sqlite <file> [--dry-run] [--on-conflict=skip|rename|merge-by-email]"
            + " [--force] [--include-admins]";

    private final ImportService imports;
    private final Clock clock;
    private final long maxBytes;
    /** For tests: runs with (original, copy) once the copy is made, before it is opened. */
    private BiConsumer<Path, Path> afterCopy = (original, copy) -> { };

    public ImportSqliteCommand(ImportService imports, Clock clock) {
        this(imports, clock, PrivateCopy.MAX_BYTES);
    }

    ImportSqliteCommand(ImportService imports, Clock clock, long maxBytes) {
        this.imports = Objects.requireNonNull(imports, "imports");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.maxBytes = maxBytes;
    }

    void afterCopy(BiConsumer<Path, Path> hook) {
        this.afterCopy = Objects.requireNonNull(hook, "hook");
    }

    /** Parsed arguments: the file and the options. */
    record Arguments(Path file, ImportOptions options) {
    }

    /**
     * @param args the arguments after the command name
     * @return the exit code
     */
    public int run(List<String> args) {
        Arguments arguments = parse(args);
        if (arguments == null) {
            LOGGER.error(USAGE);
            return EXIT_USAGE;
        }
        Path file = arguments.file();
        String name = SecurityEvent.clean(file.getFileName() == null ? file.toString() : file.getFileName().toString());
        // The file is copied once (and hashed while copying); the copy is what is checked, imported and recorded.
        // File times are wall-clock times, so the cutoff is too (not the server's clock).
        PrivateCopy.removeStale(Instant.now().minus(Duration.ofDays(1)));
        try (PrivateCopy copy = PrivateCopy.of(file, maxBytes)) {
            afterCopy.accept(file, copy.file());
            return importCopy(copy, name, arguments.options());
        } catch (DesktopFileException e) {
            LOGGER.error("Refused, nothing was written: {}", e.getMessage());
            return EXIT_REFUSED;
        }
    }

    private int importCopy(PrivateCopy copy, String name, ImportOptions options) {
        try (DesktopDatabase database = DesktopDatabase.open(copy.file(), clock)) {
            ImportReport report = imports.run(database, copy.sha256(), name, options);
            for (String line : report.lines()) {
                LOGGER.info("{}", line);
            }
            return report.hasRejections() ? EXIT_WITH_REJECTIONS : EXIT_IMPORTED;
        } catch (DesktopFileException | ImportRefusedException e) {
            LOGGER.error("Refused, nothing was written: {}", e.getMessage());
            return EXIT_REFUSED;
        } catch (RuntimeException e) {
            LOGGER.error("The import failed and was rolled back, nothing was written: {}", describeFailure(e));
            return EXIT_REFUSED;
        }
    }

    private static final Pattern CONSTRAINT = Pattern.compile("constraint \"([^\"]{1,63})\"");
    private static final Pattern RELATION = Pattern.compile("relation \"([^\"]{1,63})\"");

    /**
     * Describes a failure without any row data: the database's messages can quote the failing
     * row ("Failing row contains (...)" with ids, names and part of the password hash), so only
     * the SQLState, its class and the names of the constraint and table are shown.
     */
    static String describeFailure(Throwable e) {
        SQLException sql = null;
        for (Throwable t = e; t != null && sql == null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof SQLException found) {
                sql = found;
            }
        }
        if (sql == null) {
            return e.getClass().getSimpleName();
        }
        String state = sql.getSQLState() == null ? "?????" : SecurityEvent.clean(sql.getSQLState());
        StringBuilder out = new StringBuilder("database error, SQLState ").append(state)
                .append(" (").append(stateClass(state)).append(')');
        String firstLine = sql.getMessage() == null ? "" : sql.getMessage().lines().findFirst().orElse("");
        Matcher constraint = CONSTRAINT.matcher(firstLine);
        if (constraint.find()) {
            out.append(", constraint ").append(SecurityEvent.clean(constraint.group(1)));
        }
        Matcher relation = RELATION.matcher(firstLine);
        if (relation.find()) {
            out.append(", table ").append(SecurityEvent.clean(relation.group(1)));
        }
        return out.toString();
    }

    private static String stateClass(String state) {
        return switch (state.length() >= 2 ? state.substring(0, 2) : "") {
            case "08" -> "connection problem";
            case "23" -> "a constraint was violated";
            case "40" -> "transaction rolled back by the database, e.g. a deadlock";
            case "53" -> "not enough resources";
            case "55" -> "object not in the required state, e.g. a lock timeout";
            case "57" -> "stopped by the database operator or a timeout";
            case "P0" -> "raised by a database function or trigger";
            default -> "see the database server's log";
        };
    }

    /**
     * @return the arguments, or null if they are malformed
     */
    static Arguments parse(List<String> args) {
        Path file = null;
        boolean dryRun = false;
        boolean force = false;
        boolean includeAdmins = false;
        ConflictMode mode = null;
        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            switch (arg) {
                case "--dry-run" -> {
                    if (dryRun) {
                        return null;
                    }
                    dryRun = true;
                }
                case "--force" -> {
                    if (force) {
                        return null;
                    }
                    force = true;
                }
                case "--include-admins" -> {
                    if (includeAdmins) {
                        return null;
                    }
                    includeAdmins = true;
                }
                default -> {
                    String value;
                    if (arg.startsWith("--on-conflict=")) {
                        value = arg.substring("--on-conflict=".length());
                    } else if (arg.equals("--on-conflict") && i + 1 < args.size()) {
                        value = args.get(++i);
                    } else if (!arg.startsWith("-") && file == null && !arg.isEmpty()) {
                        file = Path.of(arg);
                        continue;
                    } else {
                        return null;
                    }
                    if (mode != null) {
                        return null;
                    }
                    mode = ConflictMode.parse(value).orElse(null);
                    if (mode == null) {
                        return null;
                    }
                }
            }
        }
        if (file == null) {
            return null;
        }
        return new Arguments(file, new ImportOptions(dryRun, mode == null ? ConflictMode.SKIP : mode, force,
                includeAdmins));
    }
}
