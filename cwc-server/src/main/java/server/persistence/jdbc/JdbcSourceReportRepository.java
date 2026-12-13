package server.persistence.jdbc;

import model.BoundingBox;
import model.Validation;
import model.WaterSourceCondition;
import model.WaterSourceReport;
import model.WaterSourceReportDraft;
import model.WaterSourceType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import server.persistence.ServerReportRepository;
import server.persistence.StoredSourceReport;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Water source reports in PostgreSQL ({@code source_reports}). New reports get the highest
 * number + 1 under a transaction-scoped advisory lock, so numbers have no gaps and become
 * visible in number order. An import holds that lock for its whole run; filing waits for it
 * only briefly and then fails with {@link server.persistence.ServerBusyException}.
 */
public final class JdbcSourceReportRepository implements ServerReportRepository {

    static final long NUMBER_LOCK = 0x4357_4353_5243_5054L;
    private static final String COLUMNS =
            "number, reporter_id, reporter_name, reported_at, latitude, longitude, water_type, water_condition";
    /** The page query; package-private for the EXPLAIN test. */
    static String pageSql(BoundingBox box) {
        return "select " + COLUMNS + " from source_reports where number > :after and " + ReportSql.insideBox(box)
                + " order by number limit :limit";
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public JdbcSourceReportRepository(JdbcClient jdbc, TransactionTemplate tx) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.tx = Objects.requireNonNull(tx, "tx");
    }

    @Override
    public WaterSourceReport add(WaterSourceReportDraft draft) {
        Objects.requireNonNull(draft, "draft");
        return tx.execute(status -> {
            ReportSql.lockNumbers(jdbc, NUMBER_LOCK);
            int number = nextReportNumber();
            jdbc.sql("insert into source_reports (" + COLUMNS + ") values (:number, " + ReportSql.REPORTER_ID
                            + ", :reporter, :at, :lat, :lon, :type, :condition)")
                    .param("number", number)
                    .param("reporterKey", Validation.idKey(draft.reporter()))
                    .param("reporter", draft.reporter())
                    .param("at", Timestamps.of(draft.reportedAt()))
                    .param("lat", draft.latitude())
                    .param("lon", draft.longitude())
                    .param("type", draft.type().name())
                    .param("condition", draft.condition().name())
                    .update();
            return draft.withNumber(number);
        });
    }

    @Override
    public List<WaterSourceReport> findAll() {
        return jdbc.sql("select " + COLUMNS + " from source_reports order by number")
                .query((rs, n) -> map(rs).report()).list().stream().toList();
    }

    @Override
    public Optional<WaterSourceReport> findByNumber(int reportNumber) {
        return find(reportNumber).map(StoredSourceReport::report);
    }

    @Override
    public int nextReportNumber() {
        return jdbc.sql("select coalesce(max(number), 0) + 1 from source_reports").query(Integer.class).single();
    }

    @Override
    public List<StoredSourceReport> page(BoundingBox box, int after, int limit) {
        return ReportSql.bind(jdbc.sql(pageSql(box)), box)
                .param("after", after)
                .param("limit", limit)
                .query((rs, n) -> map(rs)).list().stream().toList();
    }

    @Override
    public Optional<StoredSourceReport> find(int number) {
        return jdbc.sql("select " + COLUMNS + " from source_reports where number = :number")
                .param("number", number)
                .query((rs, n) -> map(rs)).optional();
    }

    private static StoredSourceReport map(ResultSet rs) throws SQLException {
        WaterSourceReport report = new WaterSourceReport(rs.getInt("number"), rs.getString("reporter_name"),
                Timestamps.read(rs, "reported_at"), rs.getDouble("latitude"), rs.getDouble("longitude"),
                WaterSourceType.valueOf(rs.getString("water_type")),
                WaterSourceCondition.valueOf(rs.getString("water_condition")));
        return new StoredSourceReport(report, rs.getObject("reporter_id", UUID.class));
    }
}
