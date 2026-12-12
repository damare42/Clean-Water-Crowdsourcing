package server.support;

import model.Validation;
import model.WaterPurityReport;
import model.WaterSourceReport;
import server.importer.DesktopAccount;
import server.importer.ImportStore;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * {@link ImportStore} in memory, for hermetic tests of the import rules. It has no
 * transactions (a dry run is not rolled back here; the -Pit tests check that on PostgreSQL)
 * and its own accounts, apart from the hermetic server's.
 */
public final class InMemoryImportStore implements ImportStore {

    /** An account added by an import (or given as existing). */
    public record Stored(UUID id, String username, DesktopAccount account) {
    }

    /** A report added by an import, with its reporter account. */

    private final Map<String, Stored> accounts = new LinkedHashMap<>();
    private final Map<UUID, String> emails = new LinkedHashMap<>();
    private final List<WaterSourceReport> sourceReports = new ArrayList<>();
    private final List<WaterPurityReport> purityReports = new ArrayList<>();
    private final List<UUID> sourceReporters = new ArrayList<>();
    private final List<UUID> purityReporters = new ArrayList<>();
    private final List<ImportRecord> imports = new ArrayList<>();

    /** Adds an account as if it were on the server before the import. */
    public synchronized UUID existing(String username, String email) {
        UUID id = UUID.randomUUID();
        accounts.put(Validation.idKey(username), new Stored(id, username, null));
        emails.put(id, email);
        return id;
    }

    public synchronized void clear() {
        accounts.clear();
        emails.clear();
        sourceReports.clear();
        purityReports.clear();
        sourceReporters.clear();
        purityReporters.clear();
        imports.clear();
    }

    public synchronized Map<String, Stored> accounts() {
        return Map.copyOf(accounts);
    }

    public synchronized List<WaterSourceReport> sourceReports() {
        return List.copyOf(sourceReports);
    }

    public synchronized List<UUID> sourceReporters() {
        return new ArrayList<>(sourceReporters);
    }

    public synchronized List<WaterPurityReport> purityReports() {
        return List.copyOf(purityReports);
    }

    public synchronized List<UUID> purityReporters() {
        return new ArrayList<>(purityReporters);
    }

    public synchronized List<ImportRecord> imports() {
        return List.copyOf(imports);
    }

    @Override
    public void lock() {
    }

    @Override
    public synchronized List<PriorImport> findImports(String sha256) {
        return imports.stream().filter(i -> i.sha256().equals(sha256))
                .map(i -> new PriorImport(i.importedAt(), i.forced())).toList();
    }

    @Override
    public synchronized Optional<ExistingAccount> findAccount(String usernameKey) {
        Stored stored = accounts.get(usernameKey);
        return stored == null ? Optional.empty()
                : Optional.of(new ExistingAccount(stored.id(), stored.username(), stored.account() == null
                ? emails.get(stored.id()) : stored.account().email()));
    }

    @Override
    public synchronized UUID addAccount(DesktopAccount account, String username, Instant createdAt) {
        String key = Validation.idKey(username);
        if (accounts.containsKey(key)) {
            throw new IllegalStateException("username taken: " + username);
        }
        UUID id = UUID.randomUUID();
        accounts.put(key, new Stored(id, username, account));
        return id;
    }

    @Override
    public synchronized int nextSourceReportNumber() {
        return sourceReports.stream().mapToInt(WaterSourceReport::getReportNumber).max().orElse(0) + 1;
    }

    @Override
    public synchronized int nextPurityReportNumber() {
        return purityReports.stream().mapToInt(WaterPurityReport::getReportNumber).max().orElse(0) + 1;
    }

    @Override
    public synchronized boolean hasSourceReport(WaterSourceReport r) {
        return sourceReports.stream().anyMatch(o -> o.getReporter().equals(r.getReporter())
                && o.getReportedAt().equals(r.getReportedAt()) && o.getLatitude() == r.getLatitude()
                && o.getLongitude() == r.getLongitude() && o.getType() == r.getType()
                && o.getCondition() == r.getCondition());
    }

    @Override
    public synchronized void addSourceReport(WaterSourceReport report, UUID reporterId) {
        sourceReports.add(report);
        sourceReporters.add(reporterId);
    }

    @Override
    public synchronized boolean hasPurityReport(WaterPurityReport r) {
        return purityReports.stream().anyMatch(o -> o.getReporter().equals(r.getReporter())
                && o.getReportedAt().equals(r.getReportedAt()) && o.getLocation().equals(r.getLocation())
                && o.getCondition() == r.getCondition() && o.getVirusPpm() == r.getVirusPpm()
                && o.getContaminantPpm() == r.getContaminantPpm());
    }

    @Override
    public synchronized void addPurityReport(WaterPurityReport report, UUID reporterId) {
        purityReports.add(report);
        purityReporters.add(reporterId);
    }

    @Override
    public synchronized void recordImport(ImportRecord record) {
        imports.add(record);
    }
}
