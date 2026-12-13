package server.importer;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The options of one {@code import-sqlite} run.
 *
 * @param dryRun        do all the work, print the report, then roll everything back
 * @param onConflict    what to do with accounts whose username is taken on the server
 * @param force         import a file whose SHA-256 was imported before
 * @param includeAdmins import administrator accounts as administrators (otherwise they are
 *                      skipped, with their reports)
 */
public record ImportOptions(boolean dryRun, ConflictMode onConflict, boolean force, boolean includeAdmins) {

    public ImportOptions {
        Objects.requireNonNull(onConflict, "onConflict");
    }

    /**
     * @return the options as command-line flags, e.g. {@code --on-conflict=rename --include-admins}
     *         (stored with the import)
     */
    public String describe() {
        List<String> flags = new ArrayList<>();
        flags.add("--on-conflict=" + onConflict.option());
        if (includeAdmins) {
            flags.add("--include-admins");
        }
        if (force) {
            flags.add("--force");
        }
        if (dryRun) {
            flags.add("--dry-run");
        }
        return String.join(" ", flags);
    }
}
