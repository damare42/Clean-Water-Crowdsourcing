package server.persistence.jdbc;

import model.BoundingBox;
import model.GeoPoint;
import model.Validation;
import model.WaterPurityCondition;
import model.WaterPurityReport;
import model.WaterPurityReportDraft;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import server.persistence.ServerPurityReportRepository;
import server.persistence.StoredPurityReport;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Water purity reports in PostgreSQL ({@code purity_reports}), numbered like
 * {@link JdbcSourceReportRepository} but separately.
 */
public final class JdbcPurityReportRepository implements ServerPurityReportRepository {

    private static final long NUMBER_LOCK = 0x4357_4350_5552_4954L;
    private static final String COLUMNS = "number, reporter_id, reporter_name, reported_at, latitude, longitude,"
            + " overall_condition, virus_ppm, contaminant_ppm";

    /** The page query; package-private for the EXPLAIN test. */
    static String pageSql(BoundingBox box) {
        return "select " + COLUMNS + " from purity_reports where number > :after and " + ReportSql.insideBox(box)
                + " order by number limit :limit";
    }

    /** The purity history's candidate query; package-private for the EXPLAIN test. */
    static String historySql(BoundingBox box) {
        return "select " + COLUMNS + " from purity_reports where reported_at >= :from and reported_at < :until and "
                + ReportSql.insideBox(box) + " order by number";
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public JdbcPurityReportRepository(JdbcClient jdbc, TransactionTemplate tx) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.tx = Objects.requireNonNull(tx, "tx");
    }

    @Override
    public WaterPurityReport add(WaterPurityReportDraft draft) {
        Objects.requireNonNull(draft, "draft");
        return tx.execute(status -> {
            jdbc.sql("select pg_advisory_xact_lock(:lock)").param("lock", NUMBER_LOCK).query((rs, n) -> 1).list();
            int number = nextReportNumber();
            jdbc.sql("insert into purity_reports (" + COLUMNS + ") values (:number, " + ReportSql.REPORTER_ID
                            + ", :reporter, :at, :lat, :lon, :condition, :virus, :contaminant)")
                    .param("number", number)
                    .param("reporterKey", Validation.idKey(draft.reporter()))
                    .param("reporter", draft.reporter())
                    .param("at", Timestamps.of(draft.reportedAt()))
                    .param("lat", draft.location().latitude())
                    .param("lon", draft.location().longitude())
                    .param("condition", draft.condition().name())
                    .param("virus", draft.virusPpm())
                    .param("contaminant", draft.contaminantPpm())
                    .update();
            return draft.withNumber(number);
        });
    }

    @Override
    public List<WaterPurityReport> findAll() {
        return jdbc.sql("select " + COLUMNS + " from purity_reports order by number")
                .query((rs, n) -> map(rs).report()).list().stream().toList();
    }

    @Override
    public List<WaterPurityReport> findReportedBetween(Instant from, Instant until) {
        return jdbc.sql("select " + COLUMNS + " from purity_reports where reported_at >= :from and reported_at < :until"
                        + " order by number")
                .param("from", Timestamps.of(from))
                .param("until", Timestamps.of(until))
                .query((rs, n) -> map(rs).report()).list().stream().toList();
    }

    @Override
    public Optional<WaterPurityReport> findByNumber(int reportNumber) {
        return find(reportNumber).map(StoredPurityReport::report);
    }

    @Override
    public int nextReportNumber() {
        return jdbc.sql("select coalesce(max(number), 0) + 1 from purity_reports").query(Integer.class).single();
    }

    @Override
    public List<StoredPurityReport> page(BoundingBox box, int after, int limit) {
        return ReportSql.bind(jdbc.sql(pageSql(box)), box)
                .param("after", after)
                .param("limit", limit)
                .query((rs, n) -> map(rs)).list().stream().toList();
    }

    @Override
    public Optional<StoredPurityReport> find(int number) {
        return jdbc.sql("select " + COLUMNS + " from purity_reports where number = :number")
                .param("number", number)
                .query((rs, n) -> map(rs)).optional();
    }

    @Override
    public List<WaterPurityReport> findForHistory(Instant from, Instant until, BoundingBox box) {
        return ReportSql.bind(jdbc.sql(historySql(box)), box)
                .param("from", Timestamps.of(from))
                .param("until", Timestamps.of(until))
                .query((rs, n) -> map(rs).report()).list().stream().toList();
    }

    private static StoredPurityReport map(ResultSet rs) throws SQLException {
        WaterPurityReport report = new WaterPurityReport(rs.getInt("number"), rs.getString("reporter_name"),
                Timestamps.read(rs, "reported_at"), new GeoPoint(rs.getDouble("latitude"), rs.getDouble("longitude")),
                WaterPurityCondition.valueOf(rs.getString("overall_condition")), rs.getDouble("virus_ppm"),
                rs.getDouble("contaminant_ppm"));
        return new StoredPurityReport(report, rs.getObject("reporter_id", UUID.class));
    }
}
