package server.importer;

import model.AccountType;
import model.Validation;
import model.WaterPurityReport;
import model.WaterSourceReport;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import server.persistence.ServerEventLog;
import server.persistence.ServerEventType;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Imports a desktop database into the server (P4.5), all or nothing: everything happens in
 * one transaction, which a dry run, a refusal or any failure rolls back.
 * <p>
 * The rules, in the order they apply to each desktop account:
 * <ol>
 *     <li>an invalid row, or a username that appears twice in the file, is rejected;</li>
 *     <li>an administrator is skipped unless {@code --include-admins} is given;</li>
 *     <li>a username that is free on the server (ignoring case; deleted accounts do not
 *         count) is imported as it is: role, password hash (so the old password works), profile
 *         and ban;</li>
 *     <li>a username that is taken is handled by the {@link ConflictMode}.</li>
 * </ol>
 * Lockout state, sessions, settings and the desktop's security log are not imported. Reports
 * get new server numbers, keep their time, place and values, and go to the server account
 * their reporter became; reports of a skipped or rejected account are held back with it, and
 * reports whose reporter has no account in the file (deleted on the desktop) are imported
 * without an account under the reporter's name. A report identical to one already on the
 * server (same reporter name, time to the millisecond, place and values) is skipped, so
 * {@code --force} does not duplicate reports that are already there. One
 * {@link ServerEventType#IMPORTED} event and one {@code imports} row record the import.
 */
public class ImportService {

    /** The actor of the IMPORTED event: a tool, never linked to an account. */
    public static final String ACTOR = "import-sqlite";
    /** How many {@code name-N} candidates are tried for a free username. */
    static final int MAX_RENAME_ATTEMPTS = 1000;

    private static final String HELD_SKIPPED = "skipped";

    private final ImportStore store;
    private final ServerEventLog log;
    private final PlatformTransactionManager transactions;
    private final Clock clock;

    public ImportService(ImportStore store, ServerEventLog log, PlatformTransactionManager transactions, Clock clock) {
        this.store = Objects.requireNonNull(store, "store");
        this.log = Objects.requireNonNull(log, "log");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Runs the import in one transaction; a dry run rolls it back at the end.
     *
     * @param file     the open desktop database
     * @param sha256   the file's SHA-256 (lower-case hex)
     * @param fileName the file's name, for the report and the record
     * @return what was imported (or, in a dry run, would have been)
     * @throws ImportRefusedException if the file was imported before and {@code --force} was not given
     * @throws DesktopFileException if the file could not be read to the end (nothing is written)
     * @throws org.springframework.dao.DataAccessException if the server database failed (nothing is written)
     */
    public ImportReport run(DesktopDatabase file, String sha256, String fileName, ImportOptions options) {
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(options, "options");
        TransactionTemplate tx = new TransactionTemplate(transactions);
        return tx.execute(status -> {
            ImportReport report = new ImportReport(fileName, sha256, file.schemaVersion(), options);
            Instant now = clock.instant();
            store.lock();
            List<ImportStore.PriorImport> earlier = store.findImports(sha256);
            if (!earlier.isEmpty()) {
                Instant last = earlier.get(earlier.size() - 1).importedAt();
                if (!options.force()) {
                    throw new ImportRefusedException("This file was already imported (" + earlier.size()
                            + " time(s), last at " + last + "); nothing was written. Use --force to import it again.");
                }
                report.earlierImports(earlier.size(), last);
            }
            Map<String, Object> reporters = importAccounts(file, options, report, now);
            importSourceReports(file, reporters, report.sourceReports());
            importPurityReports(file, reporters, report.purityReports());
            log.recordByTool(ServerEventType.IMPORTED, ACTOR, "sha256:" + sha256, report.eventDetail());
            store.recordImport(new ImportStore.ImportRecord(sha256, fileName, now, options.describe(), options.force(),
                    report.summaryJson()));
            if (options.dryRun()) {
                status.setRollbackOnly();
            }
            return report;
        });
    }

    // ------------------------------------------------------------------ accounts

    /** A desktop account that became (or was merged into) this server account. */
    private record Target(UUID id, String username) {
    }

    /**
     * @return for each username key of the file: its {@link Target}, or the reason (a String)
     *         why its reports are held back
     */
    private Map<String, Object> importAccounts(DesktopDatabase file, ImportOptions options, ImportReport report,
                                               Instant now) {
        Set<String> fileKeys = new HashSet<>();
        Set<String> repeated = new HashSet<>();
        file.accounts(row -> {
            String key = row instanceof DesktopRow.Valid<DesktopAccount> valid ? valid.value().key()
                    : ((DesktopRow.Invalid<DesktopAccount>) row).key();
            if (key != null && !fileKeys.add(key)) {
                repeated.add(key);
            }
        });
        Map<String, Object> reporters = new HashMap<>();
        file.accounts(row -> {
            if (row instanceof DesktopRow.Invalid<DesktopAccount> invalid) {
                report.accountRejected(invalid.what(), invalid.reason());
                if (invalid.key() != null) {
                    reporters.put(invalid.key(), "rejected");
                }
                return;
            }
            DesktopAccount account = ((DesktopRow.Valid<DesktopAccount>) row).value();
            if (repeated.contains(account.key())) {
                report.accountRejected(ImportText.show(account.username()),
                        "the username appears more than once in the file");
                reporters.put(account.key(), "rejected");
            } else {
                reporters.put(account.key(), importAccount(account, options, fileKeys, report, now));
            }
        });
        return reporters;
    }

    private Object importAccount(DesktopAccount account, ImportOptions options, Set<String> fileKeys,
                                 ImportReport report, Instant now) {
        if (account.type() == AccountType.Admin && !options.includeAdmins()) {
            report.accountSkipped(account.username(),
                    "administrator; --include-admins imports administrators");
            return HELD_SKIPPED;
        }
        Optional<ImportStore.ExistingAccount> existing = store.findAccount(account.key());
        if (existing.isEmpty()) {
            UUID id = store.addAccount(account, account.username(), now);
            report.accountImported();
            return new Target(id, account.username());
        }
        String note = null;
        switch (options.onConflict()) {
            case SKIP -> {
                report.accountSkipped(account.username(), "the username is taken on the server");
                return HELD_SKIPPED;
            }
            case MERGE_BY_EMAIL -> {
                ImportStore.ExistingAccount other = existing.get();
                if (normalizeEmail(account.email()).equals(normalizeEmail(other.email()))) {
                    report.accountMerged(account.username(), other.username());
                    return new Target(other.id(), other.username());
                }
                note = "the server account with that username has another e-mail address";
            }
            case RENAME -> {
                // below
            }
        }
        String newName = freeUsername(account.username(), fileKeys);
        if (newName == null) {
            report.accountRejected(ImportText.show(account.username()),
                    "the username is taken and no free name-N was found");
            return "rejected";
        }
        UUID id = store.addAccount(account, newName, now);
        report.accountRenamed(account.username(), newName, note);
        return new Target(id, newName);
    }

    /**
     * @return the first {@code username-N} (N from 2) that is free on the server and is not
     *         the username of another account in the file, cut to fit 200 characters; null if
     *         none of {@value #MAX_RENAME_ATTEMPTS} candidates is free
     */
    private String freeUsername(String username, Set<String> fileKeys) {
        for (int n = 2; n < MAX_RENAME_ATTEMPTS + 2; n++) {
            String suffix = "-" + n;
            String stem = username;
            int room = DesktopDatabase.MAX_TEXT - suffix.length();
            if (stem.length() > room) {
                int cut = room;
                if (Character.isLowSurrogate(stem.charAt(cut))) {
                    cut--;
                }
                stem = stem.substring(0, cut);
            }
            String candidate = stem + suffix;
            String key = Validation.idKey(candidate);
            if (Validation.isValidNewId(candidate) && !fileKeys.contains(key) && store.findAccount(key).isEmpty()) {
                return candidate;
            }
        }
        return null;
    }

    private static String normalizeEmail(String email) {
        return email == null ? "" : email.strip().toLowerCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------ reports

    /** Where a report goes: its account (or none) and the reporter name it is stored under. */
    private record Reporter(UUID id, String name) {
    }

    /**
     * @return the reporter on the server, or null if the report is held back (counted) or
     *         rejected (reported)
     */
    private static Reporter reporterOf(String desktopReporter, Map<String, Object> reporters,
                                       ImportReport.Reports counters, String what) {
        Object target = reporters.get(Validation.idKey(desktopReporter));
        if (target instanceof Target account) {
            return new Reporter(account.id(), account.username());
        }
        if (target != null) {
            counters.holdBack();
            return null;
        }
        // No account in the file: deleted on the desktop. Kept under its name, without an account,
        // if the name would be accepted for a new account (no invisible characters).
        if (!Validation.isValidNewId(desktopReporter)) {
            counters.rejected(what, "reporter " + ImportText.show(desktopReporter)
                    + " has no account in the file and " + Validation.MSG_INVISIBLE_ID.toLowerCase(Locale.ROOT));
            return null;
        }
        return new Reporter(null, desktopReporter);
    }

    private void importSourceReports(DesktopDatabase file, Map<String, Object> reporters,
                                     ImportReport.Reports counters) {
        int[] next = {store.nextSourceReportNumber()};
        file.sourceReports(row -> {
            if (row instanceof DesktopRow.Invalid<WaterSourceReport> invalid) {
                counters.rejected(invalid.what(), invalid.reason());
                return;
            }
            {
                {
                    WaterSourceReport old = ((DesktopRow.Valid<WaterSourceReport>) row).value();
                    Reporter reporter = reporterOf(old.getReporter(), reporters, counters,
                            "source report " + old.getReportNumber());
                    if (reporter == null) {
                        return;
                    }
                    WaterSourceReport report = new WaterSourceReport(next[0], reporter.name(), old.getReportedAt(),
                            old.getLatitude(), old.getLongitude(), old.getType(), old.getCondition());
                    if (store.hasSourceReport(report)) {
                        counters.duplicate();
                        return;
                    }
                    store.addSourceReport(report, reporter.id());
                    counters.imported(old.getReportNumber(), next[0], reporter.id() != null);
                    next[0]++;
                }
            }
        });
    }

    private void importPurityReports(DesktopDatabase file, Map<String, Object> reporters,
                                     ImportReport.Reports counters) {
        int[] next = {store.nextPurityReportNumber()};
        file.purityReports(row -> {
            if (row instanceof DesktopRow.Invalid<WaterPurityReport> invalid) {
                counters.rejected(invalid.what(), invalid.reason());
                return;
            }
            {
                {
                    WaterPurityReport old = ((DesktopRow.Valid<WaterPurityReport>) row).value();
                    Reporter reporter = reporterOf(old.getReporter(), reporters, counters,
                            "purity report " + old.getReportNumber());
                    if (reporter == null) {
                        return;
                    }
                    WaterPurityReport report = new WaterPurityReport(next[0], reporter.name(), old.getReportedAt(),
                            old.getLocation(), old.getCondition(), old.getVirusPpm(), old.getContaminantPpm());
                    if (store.hasPurityReport(report)) {
                        counters.duplicate();
                        return;
                    }
                    store.addPurityReport(report, reporter.id());
                    counters.imported(old.getReportNumber(), next[0], reporter.id() != null);
                    next[0]++;
                }
            }
        });
    }
}
