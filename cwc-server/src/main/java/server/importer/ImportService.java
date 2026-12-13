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
 * without an account under the reporter's name, unless that name belongs to a server account:
 * then they are held back ({@code skip}) or get a free {@code name-N} (the other modes). A report identical to one already on the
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
                            + " time(s), last at " + last + "). Use --force to import it again.");
                }
                report.earlierImports(earlier.size(), last);
            }
            Run run = new Run(options, report);
            importAccounts(file, run, now);
            importSourceReports(file, run, report.sourceReports());
            importPurityReports(file, run, report.purityReports());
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

    /** The state of one import run. */
    private static final class Run {
        final ImportOptions options;
        final ImportReport report;
        /**
         * Username keys a rename must not take: the file's accounts, the reporters without an
         * account in the file, and the names given to such reporters.
         */
        final Set<String> reserved = new HashSet<>();
        /**
         * For each username key of the file: its {@link Target}, or the reason (a String) why its
         * reports are held back. Reporters without an account get an entry when first met: a
         * {@link Reporter} without an id, or a String.
         */
        final Map<String, Object> reporters = new HashMap<>();

        Run(ImportOptions options, ImportReport report) {
            this.options = options;
            this.report = report;
        }
    }

    private void importAccounts(DesktopDatabase file, Run run, Instant now) {
        ImportOptions options = run.options;
        ImportReport report = run.report;
        Map<String, Object> reporters = run.reporters;
        Set<String> fileKeys = new HashSet<>();
        Set<String> repeated = new HashSet<>();
        file.accounts(row -> {
            String key = row instanceof DesktopRow.Valid<DesktopAccount> valid ? valid.value().key()
                    : ((DesktopRow.Invalid<DesktopAccount>) row).key();
            if (key != null && !fileKeys.add(key)) {
                repeated.add(key);
            }
        });
        run.reserved.addAll(fileKeys);
        // Reporters without an account in the file (deleted on the desktop): no rename may take their names.
        file.sourceReports(row -> {
            if (row instanceof DesktopRow.Valid<WaterSourceReport> valid) {
                run.reserved.add(Validation.idKey(valid.value().getReporter()));
            }
        });
        file.purityReports(row -> {
            if (row instanceof DesktopRow.Valid<WaterPurityReport> valid) {
                run.reserved.add(Validation.idKey(valid.value().getReporter()));
            }
        });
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
                reporters.put(account.key(), importAccount(account, options, run.reserved, report, now));
            }
        });
    }

    private Object importAccount(DesktopAccount account, ImportOptions options, Set<String> reserved,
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
        String newName = freeUsername(account.username(), reserved);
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
     * @return the first {@code username-N} (N from 2) that is free on the server and not
     *         reserved (another account or reporter in the file, or a name given earlier in this
     *         import), cut to fit 200 characters; null if none of {@value #MAX_RENAME_ATTEMPTS}
     *         candidates is free
     */
    private String freeUsername(String username, Set<String> reserved) {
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
            if (Validation.isValidNewId(candidate) && !reserved.contains(key) && store.findAccount(key).isEmpty()) {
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
    private Reporter reporterOf(String desktopReporter, Run run, ImportReport.Reports counters, String what) {
        String key = Validation.idKey(desktopReporter);
        Object target = run.reporters.get(key);
        if (target == null) {
            // No account in the file: deleted on the desktop. Kept without an account if the name
            // would be accepted for a new account (no invisible characters).
            if (!Validation.isValidNewId(desktopReporter)) {
                counters.rejected(what, "reporter " + ImportText.show(desktopReporter)
                        + " has no account in the file and " + Validation.MSG_INVISIBLE_ID.toLowerCase(Locale.ROOT));
                return null;
            }
            target = reporterWithoutAccount(desktopReporter, key, run);
            run.reporters.put(key, target);
        }
        if (target instanceof Target account) {
            return new Reporter(account.id(), account.username());
        }
        if (target instanceof Reporter reporter) {
            return reporter;
        }
        counters.holdBack();
        return null;
    }

    /**
     * A reporter with no account in the file keeps its name unless the name (ignoring case)
     * belongs to a server account: then its reports must not appear under that account's name.
     * With {@code skip} they are held back; otherwise the name becomes a free {@code name-N},
     * still without an account (there is no e-mail address to merge by).
     *
     * @return a {@link Reporter} without an id, or the reason (a String) to hold the reports back
     */
    private Object reporterWithoutAccount(String name, String key, Run run) {
        if (store.findAccount(key).isEmpty()) {
            return new Reporter(null, name);
        }
        if (run.options.onConflict() == ConflictMode.SKIP) {
            run.report.reporterHeldBack(name, "no account in the file, and the name belongs to a server account");
            return HELD_SKIPPED;
        }
        String newName = freeUsername(name, run.reserved);
        if (newName == null) {
            run.report.reporterHeldBack(name, "no account in the file, the name belongs to a server account and "
                    + "no free name-N was found");
            return HELD_SKIPPED;
        }
        run.reserved.add(Validation.idKey(newName));
        run.report.reporterRenamed(name, newName);
        return new Reporter(null, newName);
    }

    private void importSourceReports(DesktopDatabase file, Run run, ImportReport.Reports counters) {
        int[] next = {store.nextSourceReportNumber()};
        file.sourceReports(row -> {
            if (row instanceof DesktopRow.Invalid<WaterSourceReport> invalid) {
                counters.rejected(invalid.what(), invalid.reason());
                return;
            }
            {
                {
                    WaterSourceReport old = ((DesktopRow.Valid<WaterSourceReport>) row).value();
                    Reporter reporter = reporterOf(old.getReporter(), run, counters,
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

    private void importPurityReports(DesktopDatabase file, Run run, ImportReport.Reports counters) {
        int[] next = {store.nextPurityReportNumber()};
        file.purityReports(row -> {
            if (row instanceof DesktopRow.Invalid<WaterPurityReport> invalid) {
                counters.rejected(invalid.what(), invalid.reason());
                return;
            }
            {
                {
                    WaterPurityReport old = ((DesktopRow.Valid<WaterPurityReport>) row).value();
                    Reporter reporter = reporterOf(old.getReporter(), run, counters,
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
