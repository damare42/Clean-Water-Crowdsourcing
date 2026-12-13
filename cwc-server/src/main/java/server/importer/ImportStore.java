package server.importer;

import model.WaterPurityReport;
import model.WaterSourceReport;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * What {@link ImportService} needs from the server's storage. Every method runs in the
 * caller's transaction: the whole import is one transaction, rolled back on any failure and
 * after a dry run.
 */
public interface ImportStore {

    /**
     * A server account whose username a desktop account clashes with.
     *
     * @param email its e-mail address, for {@link ConflictMode#MERGE_BY_EMAIL}
     */
    record ExistingAccount(UUID id, String username, String email) {
        @Override
        public String toString() {
            return "ExistingAccount[" + id + ", " + username + "]";
        }
    }

    /** An earlier import of the same file. */
    record PriorImport(Instant importedAt, boolean forced) {
    }

    /**
     * One import, as recorded in the {@code imports} table.
     *
     * @param sha256   the file's SHA-256, lower-case hex
     * @param fileName the file's name (without its directory)
     * @param options  the command-line options ({@link ImportOptions#describe()})
     * @param summary  the counts of the import report, as JSON
     */
    record ImportRecord(String sha256, String fileName, Instant importedAt, String options, boolean forced,
                        String summary) {
    }

    /**
     * Serializes imports, and holds back new report numbers (reports filed meanwhile wait),
     * until the transaction ends. Called first.
     */
    void lock();

    /**
     * @return the earlier imports of a file with this SHA-256, oldest first
     */
    List<PriorImport> findImports(String sha256);

    /**
     * @param usernameKey a username key ({@link model.Validation#idKey})
     * @return the account that has this username (not a deleted one)
     */
    Optional<ExistingAccount> findAccount(String usernameKey);

    /**
     * Adds an account with the desktop account's role, password hash, profile and ban.
     *
     * @param username  the username on the server (the desktop's, or a free one)
     * @param createdAt when it was imported
     * @return the new account's id
     */
    UUID addAccount(DesktopAccount account, String username, Instant createdAt);

    /**
     * @return the number the next water source report would get
     */
    int nextSourceReportNumber();

    /**
     * @return the number the next water purity report would get
     */
    int nextPurityReportNumber();

    /**
     * @return true if a report with the same reporter name, time, place, type and condition
     *         exists (its number is ignored)
     */
    boolean hasSourceReport(WaterSourceReport report);

    /**
     * Adds a report with exactly the given number, reporter name and values.
     *
     * @param reporterId the reporter's account, or null for a report without one
     */
    void addSourceReport(WaterSourceReport report, UUID reporterId);

    /**
     * @return true if a report with the same reporter name, time, place and values exists
     *         (its number is ignored)
     */
    boolean hasPurityReport(WaterPurityReport report);

    /**
     * Adds a report with exactly the given number, reporter name and values.
     *
     * @param reporterId the reporter's account, or null for a report without one
     */
    void addPurityReport(WaterPurityReport report, UUID reporterId);

    /**
     * Records the import. A dry run records it too, and rolls it back with everything else.
     */
    void recordImport(ImportRecord record);
}
