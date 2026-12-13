package server.persistence.jdbc;

import model.Validation;
import model.WaterPurityReport;
import model.WaterSourceReport;
import org.springframework.jdbc.core.simple.JdbcClient;
import server.importer.DesktopAccount;
import server.importer.ImportStore;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * {@link ImportStore} on PostgreSQL. Every statement joins the caller's transaction (the
 * import's single one); nothing here commits by itself.
 */
public final class JdbcImportStore implements ImportStore {

    /** Serializes imports (the check for an earlier import of the same file). */
    private static final long IMPORT_LOCK = 0x4357_4349_4d50_5254L;

    private final JdbcClient jdbc;

    public JdbcImportStore(JdbcClient jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    @Override
    public void lock() {
        // Always in this order: import, then the report number locks (which report filing takes alone).
        for (long lock : new long[]{IMPORT_LOCK, JdbcSourceReportRepository.NUMBER_LOCK,
                JdbcPurityReportRepository.NUMBER_LOCK}) {
            jdbc.sql("select pg_advisory_xact_lock(:lock)").param("lock", lock).query((rs, n) -> 1).list();
        }
    }

    @Override
    public List<PriorImport> findImports(String sha256) {
        return List.copyOf(jdbc.sql("select imported_at, forced from imports where file_sha256 = :sha order by id")
                .param("sha", sha256)
                .query((rs, n) -> new PriorImport(Timestamps.read(rs, "imported_at"), rs.getBoolean("forced")))
                .list());
    }

    @Override
    public Optional<ExistingAccount> findAccount(String usernameKey) {
        return jdbc.sql("select id, username, email from accounts where username_key = :key and deleted_at is null")
                .param("key", usernameKey)
                .query((rs, n) -> new ExistingAccount(rs.getObject("id", UUID.class), rs.getString("username"),
                        rs.getString("email")))
                .optional();
    }

    @Override
    public UUID addAccount(DesktopAccount account, String username, Instant createdAt) {
        return jdbc.sql("""
                        insert into accounts (username, username_key, account_type, password_hash, first_name,
                                              last_name, email, phone, address, banned, created_at)
                        values (:username, :key, :type, :hash, :first, :last, :email, :phone, :address, :banned, :at)
                        returning id""")
                .param("username", username)
                .param("key", Validation.idKey(username))
                .param("type", account.type().name())
                .param("hash", account.passwordHash())
                .param("first", account.firstName())
                .param("last", account.lastName())
                .param("email", account.email())
                .param("phone", account.phone())
                .param("address", account.address())
                .param("banned", account.banned())
                .param("at", Timestamps.of(createdAt))
                .query(UUID.class).single();
    }

    @Override
    public int nextSourceReportNumber() {
        return jdbc.sql("select coalesce(max(number), 0) + 1 from source_reports").query(Integer.class).single();
    }

    @Override
    public int nextPurityReportNumber() {
        return jdbc.sql("select coalesce(max(number), 0) + 1 from purity_reports").query(Integer.class).single();
    }

    @Override
    public boolean hasSourceReport(WaterSourceReport report) {
        return jdbc.sql("""
                        select exists (select 1 from source_reports
                                       where reported_at = :at and reporter_name = :reporter and latitude = :lat
                                         and longitude = :lon and water_type = :type and water_condition = :condition)""")
                .param("at", Timestamps.of(report.getReportedAt()))
                .param("reporter", report.getReporter())
                .param("lat", report.getLatitude())
                .param("lon", report.getLongitude())
                .param("type", report.getType().name())
                .param("condition", report.getCondition().name())
                .query(Boolean.class).single();
    }

    @Override
    public void addSourceReport(WaterSourceReport report, UUID reporterId) {
        jdbc.sql("""
                        insert into source_reports (number, reporter_id, reporter_name, reported_at, latitude, longitude,
                                                    water_type, water_condition)
                        values (:number, :reporterId, :reporter, :at, :lat, :lon, :type, :condition)""")
                .param("number", report.getReportNumber())
                .param("reporterId", reporterId)
                .param("reporter", report.getReporter())
                .param("at", Timestamps.of(report.getReportedAt()))
                .param("lat", report.getLatitude())
                .param("lon", report.getLongitude())
                .param("type", report.getType().name())
                .param("condition", report.getCondition().name())
                .update();
    }

    @Override
    public boolean hasPurityReport(WaterPurityReport report) {
        return jdbc.sql("""
                        select exists (select 1 from purity_reports
                                       where reported_at = :at and reporter_name = :reporter and latitude = :lat
                                         and longitude = :lon and overall_condition = :condition
                                         and virus_ppm = :virus and contaminant_ppm = :contaminant)""")
                .param("at", Timestamps.of(report.getReportedAt()))
                .param("reporter", report.getReporter())
                .param("lat", report.getLocation().latitude())
                .param("lon", report.getLocation().longitude())
                .param("condition", report.getCondition().name())
                .param("virus", report.getVirusPpm())
                .param("contaminant", report.getContaminantPpm())
                .query(Boolean.class).single();
    }

    @Override
    public void addPurityReport(WaterPurityReport report, UUID reporterId) {
        jdbc.sql("""
                        insert into purity_reports (number, reporter_id, reporter_name, reported_at, latitude, longitude,
                                                    overall_condition, virus_ppm, contaminant_ppm)
                        values (:number, :reporterId, :reporter, :at, :lat, :lon, :condition, :virus, :contaminant)""")
                .param("number", report.getReportNumber())
                .param("reporterId", reporterId)
                .param("reporter", report.getReporter())
                .param("at", Timestamps.of(report.getReportedAt()))
                .param("lat", report.getLocation().latitude())
                .param("lon", report.getLocation().longitude())
                .param("condition", report.getCondition().name())
                .param("virus", report.getVirusPpm())
                .param("contaminant", report.getContaminantPpm())
                .update();
    }

    @Override
    public void recordImport(ImportRecord record) {
        jdbc.sql("""
                        insert into imports (file_sha256, file_name, imported_at, options, forced, summary)
                        values (:sha, :name, :at, :options, :forced, cast(:summary as jsonb))""")
                .param("sha", record.sha256())
                .param("name", record.fileName())
                .param("at", Timestamps.of(record.importedAt()))
                .param("options", record.options())
                .param("forced", record.forced())
                .param("summary", record.summary())
                .update();
    }
}
