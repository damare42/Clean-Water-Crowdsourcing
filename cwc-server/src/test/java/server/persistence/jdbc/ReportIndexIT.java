package server.persistence.jdbc;

import model.BoundingBox;
import model.GeoPoint;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import server.support.TestDatabase;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * EXPLAIN of the repositories' own queries on 50,000 reports per kind: the bounding-box lists
 * and the purity history's pre-filter use the indexes, not a sequential scan.
 */
class ReportIndexIT {

    private static final JdbcClient DB = TestDatabase.jdbc();

    @BeforeAll
    static void fill() {
        TestDatabase.reset();
        DB.sql("""
                insert into source_reports (number, reporter_name, reported_at, latitude, longitude, water_type,
                                            water_condition)
                select n, 'gen', timestamptz '2025-01-01' + n * interval '10 minutes',
                       -90 + random() * 180, -180 + random() * 360, 'Well', 'Clear'
                from generate_series(1, 50000) n""").update();
        DB.sql("""
                insert into purity_reports (number, reporter_name, reported_at, latitude, longitude,
                                            overall_condition, virus_ppm, contaminant_ppm)
                select n, 'gen', timestamptz '2020-01-01' + n * interval '1 hour',
                       -90 + random() * 180, -180 + random() * 360, 'Safe', random() * 100, random() * 100
                from generate_series(1, 50000) n""").update();
        DB.sql("analyze source_reports").update();
        DB.sql("analyze purity_reports").update();
    }

    private static String explain(String sql, BoundingBox box, Object... params) {
        JdbcClient.StatementSpec statement = ReportSql.bind(DB.sql("explain " + sql), box);
        for (int i = 0; i + 1 < params.length; i += 2) {
            statement = statement.param((String) params[i], params[i + 1]);
        }
        List<String> lines = statement.query(String.class).list();
        return String.join("\n", lines);
    }

    private static void assertIndexed(String plan, String index) {
        assertTrue(plan.contains(index), plan);
        assertFalse(plan.contains("Seq Scan"), plan);
    }

    @Test
    void boundingBoxListsUseTheLocationIndex() {
        BoundingBox city = new BoundingBox(33.5, -84.6, 34.0, -84.1);
        assertIndexed(explain(JdbcSourceReportRepository.pageSql(city), city, "after", 0, "limit", 101),
                "source_reports_location");
        assertIndexed(explain(JdbcPurityReportRepository.pageSql(city), city, "after", 0, "limit", 101),
                "purity_reports_location");
        BoundingBox wrapped = new BoundingBox(-1, 179.5, 1, -179.5);
        assertIndexed(explain(JdbcSourceReportRepository.pageSql(wrapped), wrapped, "after", 0, "limit", 101),
                "source_reports_location");
    }

    @Test
    void historyPreFilterUsesAnIndex() {
        BoundingBox around = BoundingBox.around(new GeoPoint(33.75, -84.39), 50);
        String plan = explain(JdbcPurityReportRepository.historySql(around), around,
                "from", Timestamps.of(Instant.parse("2023-01-01T00:00:00Z")),
                "until", Timestamps.of(Instant.parse("2024-01-01T00:00:00Z")));
        assertTrue(plan.contains("purity_reports_time_location") || plan.contains("purity_reports_location"), plan);
        assertFalse(plan.contains("Seq Scan"), plan);
    }
}
