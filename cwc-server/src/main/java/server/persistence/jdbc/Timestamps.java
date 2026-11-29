package server.persistence.jdbc;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/**
 * Converts between {@link Instant} and {@code timestamptz} parameters and columns.
 */
final class Timestamps {

    private Timestamps() {
    }

    /**
     * @param instant a point in time, or null
     * @return the value to bind to a {@code timestamptz} parameter (PostgreSQL keeps microseconds)
     */
    static OffsetDateTime of(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    /**
     * @return the column's value, or null
     */
    static Instant read(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
