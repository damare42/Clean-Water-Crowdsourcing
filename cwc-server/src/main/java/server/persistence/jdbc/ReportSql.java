package server.persistence.jdbc;

import model.BoundingBox;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * SQL pieces shared by the report repositories.
 */
final class ReportSql {

    private ReportSql() {
    }

    /**
     * @return the condition for "inside the box" on latitude/longitude columns; parameters
     *         :minLat, :maxLat, :minLon and :maxLon (see {@link #bind})
     */
    static String insideBox(BoundingBox box) {
        return "latitude between :minLat and :maxLat and "
                + (box.crossesAntimeridian()
                ? "(longitude >= :minLon or longitude <= :maxLon)"
                : "longitude between :minLon and :maxLon");
    }

    static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec statement, BoundingBox box) {
        return statement.param("minLat", box.minLatitude()).param("maxLat", box.maxLatitude())
                .param("minLon", box.minLongitude()).param("maxLon", box.maxLongitude());
    }

    /**
     * The reporter's account id: the not-deleted account with this username key.
     */
    static final String REPORTER_ID =
            "(select id from accounts where username_key = :reporterKey and deleted_at is null)";
}
