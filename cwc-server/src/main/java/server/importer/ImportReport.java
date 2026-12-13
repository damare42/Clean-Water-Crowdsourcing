package server.importer;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * What one import did (or, in a dry run, would do): accounts imported, renamed, merged,
 * skipped and rejected with their reasons, and per report kind how many were imported, held
 * back, already there or rejected, and how the old numbers map onto the new ones.
 * <p>
 * Usernames appear (cleaned by {@link ImportText}); e-mail addresses and password hashes
 * never do. Memory stays bounded: at most {@value #MAX_LISTED} lines are kept per list, the
 * rest is only counted.
 */
public final class ImportReport {

    /** Most entries kept per list; further ones are only counted. */
    public static final int MAX_LISTED = 1000;

    private final String fileName;
    private final String sha256;
    private final int schemaVersion;
    private final ImportOptions options;
    private int earlierImports;
    private Instant lastImport;

    private int accountsImported;
    private final Listing renamed = new Listing();
    private final Listing merged = new Listing();
    private final Listing skipped = new Listing();
    private final Listing rejected = new Listing();
    private final Listing reportersRenamed = new Listing();
    private final Listing reportersHeldBack = new Listing();
    private final Reports sourceReports = new Reports("Water source reports");
    private final Reports purityReports = new Reports("Water purity reports");

    ImportReport(String fileName, String sha256, int schemaVersion, ImportOptions options) {
        this.fileName = Objects.requireNonNull(fileName, "fileName");
        this.sha256 = Objects.requireNonNull(sha256, "sha256");
        this.schemaVersion = schemaVersion;
        this.options = Objects.requireNonNull(options, "options");
    }

    // ------------------------------------------------------------------ recording

    void earlierImports(int count, Instant last) {
        earlierImports = count;
        lastImport = last;
    }

    void accountImported() {
        accountsImported++;
    }

    void accountRenamed(String from, String to, String note) {
        renamed.add(ImportText.show(from) + " -> " + ImportText.show(to) + (note == null ? "" : " (" + note + ")"));
    }

    void accountMerged(String from, String into) {
        merged.add(ImportText.show(from) + " -> " + ImportText.show(into) + " (same e-mail address)");
    }

    void accountSkipped(String username, String reason) {
        skipped.add(ImportText.show(username) + ": " + reason);
    }

    void accountRejected(String what, String reason) {
        rejected.add(what + ": " + reason);
    }

    void reporterRenamed(String from, String to) {
        reportersRenamed.add(ImportText.show(from) + " -> " + ImportText.show(to)
                + " (no account in the file, and the name belongs to a server account)");
    }

    void reporterHeldBack(String name, String reason) {
        reportersHeldBack.add(ImportText.show(name) + ": " + reason);
    }

    /**
     * @return the counters of the water source reports
     */
    public Reports sourceReports() {
        return sourceReports;
    }

    /**
     * @return the counters of the water purity reports
     */
    public Reports purityReports() {
        return purityReports;
    }

    // ------------------------------------------------------------------ results

    public int accountsImported() {
        return accountsImported;
    }

    public int accountsRenamed() {
        return renamed.count;
    }

    public int accountsMerged() {
        return merged.count;
    }

    public int accountsSkipped() {
        return skipped.count;
    }

    public int accountsRejected() {
        return rejected.count;
    }

    /**
     * @return reporters without an account in the file whose name was taken on the server and
     *         who got a free name-N
     */
    public int reportersRenamed() {
        return reportersRenamed.count;
    }

    /**
     * @return reporters without an account in the file whose name was taken on the server and
     *         whose reports were held back
     */
    public int reportersHeldBack() {
        return reportersHeldBack.count;
    }

    /**
     * @return true if any account or report row was refused as invalid
     */
    public boolean hasRejections() {
        return rejected.count > 0 || sourceReports.rejected.count > 0 || purityReports.rejected.count > 0;
    }

    /**
     * @return the report for the operator, one line per entry; a dry run says so first
     */
    public List<String> lines() {
        List<String> lines = new ArrayList<>();
        lines.add((options.dryRun() ? "DRY RUN, no rows were written. " : "")
                + "Import of " + ImportText.show(fileName) + " (desktop schema version " + schemaVersion + ", SHA-256 "
                + sha256 + ") with " + options.describe());
        if (earlierImports > 0) {
            lines.add("This file was imported " + earlierImports + " time(s) before, last at " + lastImport
                    + "; --force imports it again");
        }
        lines.add("Accounts: " + accountsImported + " imported, " + renamed.count + " renamed, " + merged.count
                + " merged, " + skipped.count + " skipped, " + rejected.count + " rejected");
        renamed.appendTo(lines, "renamed");
        merged.appendTo(lines, "merged into");
        skipped.appendTo(lines, "skipped");
        rejected.appendTo(lines, "rejected");
        if (reportersRenamed.count + reportersHeldBack.count > 0) {
            lines.add("Reporters without an account in the file whose name is taken on the server: "
                    + reportersRenamed.count + " renamed, " + reportersHeldBack.count + " held back");
            reportersRenamed.appendTo(lines, "renamed");
            reportersHeldBack.appendTo(lines, "held back");
        }
        sourceReports.appendTo(lines);
        purityReports.appendTo(lines);
        return lines;
    }

    /**
     * @return the counts as JSON, for the {@code imports} table (no names)
     */
    String summaryJson() {
        return "{\"schemaVersion\":" + schemaVersion
                + ",\"accounts\":{\"imported\":" + accountsImported + ",\"renamed\":" + renamed.count
                + ",\"merged\":" + merged.count + ",\"skipped\":" + skipped.count + ",\"rejected\":" + rejected.count
                + "},\"reportersWithoutAccount\":{\"renamed\":" + reportersRenamed.count + ",\"heldBack\":"
                + reportersHeldBack.count + "},\"sourceReports\":" + sourceReports.json()
                + ",\"purityReports\":" + purityReports.json() + "}";
    }

    /**
     * @return the counts for the security log's IMPORTED event (at most 200 characters)
     */
    String eventDetail() {
        return "accounts " + (accountsImported + renamed.count) + " new, " + merged.count + " merged, "
                + skipped.count + " skipped, " + rejected.count + " rejected; reports "
                + (sourceReports.imported + purityReports.imported) + " imported, "
                + (sourceReports.rejected.count + purityReports.rejected.count) + " rejected"
                + (options.force() ? "; forced" : "");
    }

    /** The counters of one kind of report. */
    public static final class Reports {
        private final String title;
        private int imported;
        private int withoutAccount;
        private int heldBack;
        private int duplicates;
        private final Listing rejected = new Listing();
        private final NumberRuns numbers = new NumberRuns();

        Reports(String title) {
            this.title = title;
        }

        void imported(int oldNumber, int newNumber, boolean hasAccount) {
            imported++;
            if (!hasAccount) {
                withoutAccount++;
            }
            numbers.add(oldNumber, newNumber);
        }

        void holdBack() {
            heldBack++;
        }

        void duplicate() {
            duplicates++;
        }

        void rejected(String what, String reason) {
            rejected.add(what + ": " + reason);
        }

        public int imported() {
            return imported;
        }

        public int withoutAccount() {
            return withoutAccount;
        }

        public int heldBack() {
            return heldBack;
        }

        public int duplicates() {
            return duplicates;
        }

        public int rejected() {
            return rejected.count;
        }

        /**
         * @return the number mapping as ranges, e.g. {@code 1-40 -> 101-140}
         */
        public List<String> numberMapping() {
            return numbers.describe();
        }

        private void appendTo(List<String> lines) {
            lines.add(title + ": " + imported + " imported (" + withoutAccount + " of them without an account), "
                    + heldBack + " held back (with their account, or because their reporter's name is taken), "
                    + duplicates + " already on the server, " + rejected.count + " rejected");
            if (imported > 0) {
                lines.add("  new numbers: " + String.join(", ", numbers.describe()));
            }
            rejected.appendTo(lines, "rejected");
        }

        private String json() {
            return "{\"imported\":" + imported + ",\"withoutAccount\":" + withoutAccount + ",\"heldBack\":" + heldBack
                    + ",\"duplicates\":" + duplicates + ",\"rejected\":" + rejected.count + "}";
        }
    }

    /** Counted entries; the first {@value #MAX_LISTED} are kept. */
    private static final class Listing {
        private final List<String> entries = new ArrayList<>();
        private int count;

        void add(String entry) {
            count++;
            if (entries.size() < MAX_LISTED) {
                entries.add(entry);
            }
        }

        void appendTo(List<String> lines, String label) {
            for (String entry : entries) {
                lines.add("  " + label + ": " + entry);
            }
            if (count > entries.size()) {
                lines.add("  ... and " + (count - entries.size()) + " more " + label);
            }
        }
    }

    /** Old to new report numbers as runs of consecutive numbers. */
    private static final class NumberRuns {
        private final List<int[]> runs = new ArrayList<>();
        private int dropped;
        private int lastOld = -1;
        private int lastNew = -1;

        void add(int oldNumber, int newNumber) {
            boolean continues = oldNumber == lastOld + 1 && newNumber == lastNew + 1 && !runs.isEmpty();
            lastOld = oldNumber;
            lastNew = newNumber;
            if (continues && dropped == 0) {
                runs.get(runs.size() - 1)[2]++;
            } else if (continues) {
                return;
            } else if (runs.size() < MAX_LISTED) {
                runs.add(new int[]{oldNumber, newNumber, 1});
            } else {
                dropped++;
            }
        }

        List<String> describe() {
            List<String> out = new ArrayList<>();
            for (int[] run : runs) {
                out.add(run[2] == 1 ? run[0] + " -> " + run[1]
                        : run[0] + "-" + (run[0] + run[2] - 1) + " -> " + run[1] + "-" + (run[1] + run[2] - 1));
            }
            if (dropped > 0) {
                out.add("... and " + dropped + " more ranges");
            }
            return out;
        }
    }
}
