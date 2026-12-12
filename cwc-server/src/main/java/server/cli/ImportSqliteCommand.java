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

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * {@code import-sqlite <file> [--dry-run] [--on-conflict=skip|rename|merge-by-email] [--force]
 * [--include-admins]}: imports a desktop app database (P4.5) in one transaction, then prints
 * the import report. See {@link ImportService} for the rules and {@link DesktopDatabase} for
 * the checks of the file.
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

    public ImportSqliteCommand(ImportService imports, Clock clock) {
        this.imports = Objects.requireNonNull(imports, "imports");
        this.clock = Objects.requireNonNull(clock, "clock");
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
        String sha256;
        try {
            sha256 = sha256(file);
        } catch (IOException e) {
            LOGGER.error("Refused: cannot read {}: {}", name, e.getMessage());
            return EXIT_REFUSED;
        }
        try (DesktopDatabase database = DesktopDatabase.open(file, clock)) {
            ImportReport report = imports.run(database, sha256, name, arguments.options());
            for (String line : report.lines()) {
                LOGGER.info("{}", line);
            }
            return report.hasRejections() ? EXIT_WITH_REJECTIONS : EXIT_IMPORTED;
        } catch (DesktopFileException | ImportRefusedException e) {
            LOGGER.error("Refused, nothing was written: {}", e.getMessage());
            return EXIT_REFUSED;
        } catch (RuntimeException e) {
            LOGGER.error("The import failed and was rolled back, nothing was written: {}", rootMessage(e));
            return EXIT_REFUSED;
        }
    }

    private static String rootMessage(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getClass().getSimpleName() + ": " + SecurityEvent.clean(root.getMessage());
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

    static String sha256(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            for (int n; (n = in.read(buffer)) > 0; ) {
                digest.update(buffer, 0, n);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
