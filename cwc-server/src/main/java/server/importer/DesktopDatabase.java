package server.importer;

import model.AccountType;
import model.GeoPoint;
import model.Validation;
import model.WaterPurityCondition;
import model.WaterPurityReport;
import model.WaterSourceCondition;
import model.WaterSourceReport;
import model.WaterSourceType;
import model.security.PasswordHasher;
import model.security.SecurityEvent;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteOpenMode;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * A desktop app database (SQLite, schema versions {@value #OLDEST_VERSION} to
 * {@value #NEWEST_VERSION}) opened for import. The file is untrusted, so opening it checks
 * that it really is one:
 * <ul>
 *     <li>it starts with the SQLite header, in the rollback-journal mode the desktop uses, and
 *         has no unfinished transaction next to it ({@code -journal} or {@code -wal} file);</li>
 *     <li>it is opened read-only, with extensions, ATTACH and schema functions switched off and
 *         a cap on the size of any value SQLite hands over; nothing is ever written, so no
 *         trigger in the file can run;</li>
 *     <li>it passes {@code PRAGMA quick_check};</li>
 *     <li>its schema version ({@code PRAGMA user_version}) is a known one, it has exactly the
 *         tables of that version (plus their indexes and triggers, and SQLite's own tables),
 *         and each table has exactly the expected columns and declared types.</li>
 * </ul>
 * Anything else is refused with a {@link DesktopFileException}. The rows are then streamed,
 * one at a time, and every value is checked with the core's validation rules before it is
 * handed on: values of the wrong type, oversized values (whose content is never even
 * loaded), unknown enum names, coordinates and PPM values out of range or not finite,
 * implausible dates and password hashes the server cannot verify make the row
 * {@link DesktopRow.Invalid}, never an exception.
 */
public final class DesktopDatabase implements AutoCloseable {

    /** The oldest desktop schema version this server imports. */
    public static final int OLDEST_VERSION = 1;
    /** The newest desktop schema version this server imports. */
    public static final int NEWEST_VERSION = 3;
    /** Longest accepted text value in characters, as in the server's own tables. */
    static final int MAX_TEXT = 200;
    /** Longest accepted password hash, as in the server's {@code accounts} table. */
    static final int MAX_PASSWORD_HASH = 1000;
    /** Reports may be dated at most this far after the server's clock. */
    static final Duration CLOCK_SKEW = Duration.ofDays(1);

    private static final byte[] HEADER = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
    private static final int HEADER_SIZE = 100;
    /** Bytes per character at most in UTF-8: a bound checked before any text is loaded. */
    private static final int MAX_BYTES_PER_CHAR = 4;
    /** Cap on any single value SQLite returns (the bounded queries never come close). */
    private static final int SQLITE_LENGTH_LIMIT = 64 * 1024;
    private static final int MAX_SCHEMA_OBJECTS = 64;
    private static final int MAX_ENUM = 20;

    private static final Map<String, String> ACCOUNTS_V1 = columns(
            "username_key TEXT", "username TEXT", "account_type TEXT", "password_hash TEXT", "first_name TEXT",
            "last_name TEXT", "email TEXT", "phone TEXT", "address TEXT");
    private static final Map<String, String> ACCOUNTS_V2 = with(ACCOUNTS_V1, "banned INTEGER");
    private static final Map<String, String> SOURCE_REPORTS = columns(
            "report_number INTEGER", "reporter TEXT", "reported_at_ms INTEGER", "latitude REAL", "longitude REAL",
            "water_type TEXT", "water_condition TEXT");
    private static final Map<String, String> PURITY_REPORTS = columns(
            "report_number INTEGER", "reporter TEXT", "reported_at_ms INTEGER", "latitude REAL", "longitude REAL",
            "overall_condition TEXT", "virus_ppm REAL", "contaminant_ppm REAL");
    private static final Map<String, String> SECURITY_LOG = columns(
            "event_id INTEGER", "occurred_at_ms INTEGER", "event_type TEXT", "actor TEXT", "subject TEXT",
            "detail TEXT");
    private static final Map<String, String> APP_SETTINGS = columns("key TEXT", "value TEXT");

    private final Connection connection;
    private final int version;
    private final Instant latest;

    private DesktopDatabase(Connection connection, int version, Instant latest) {
        this.connection = connection;
        this.version = version;
        this.latest = latest;
    }

    /**
     * Opens and checks a desktop database.
     *
     * @param file  the database file
     * @param clock the server clock (reports dated more than a day after it are refused)
     * @return the open database; close it when done
     * @throws DesktopFileException if the file is not a desktop database this server imports
     */
    public static DesktopDatabase open(Path file, Clock clock) {
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(clock, "clock");
        checkFile(file);
        Connection connection = connect(file);
        try {
            int version = check(connection);
            return new DesktopDatabase(connection, version, clock.instant().plus(CLOCK_SKEW));
        } catch (RuntimeException e) {
            closeQuietly(connection);
            throw e;
        }
    }

    /**
     * @return the desktop schema version of the file
     */
    public int schemaVersion() {
        return version;
    }

    // ------------------------------------------------------------------ opening and checks

    private static void checkFile(Path file) {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new DesktopFileException("Not a file: " + file.getFileName());
        }
        byte[] header;
        try (InputStream in = Files.newInputStream(file)) {
            header = in.readNBytes(HEADER_SIZE);
        } catch (IOException e) {
            throw new DesktopFileException("Cannot read the file: " + e.getMessage(), e);
        }
        if (header.length < HEADER_SIZE || !Arrays.equals(header, 0, HEADER.length, HEADER, 0, HEADER.length)) {
            throw new DesktopFileException("Not an SQLite database, so not a desktop app database");
        }
        // Bytes 18 and 19: file format write/read version, 1 = rollback journal, 2 = WAL.
        if (header[18] != 1 || header[19] != 1) {
            throw new DesktopFileException("The database uses a journal mode (WAL) that the desktop app never uses, "
                    + "so it was not written by the desktop app");
        }
        checkNoUnfinishedTransaction(file);
    }

    /**
     * @throws DesktopFileException if a non-empty {@code -journal} or {@code -wal} file lies next
     *         to the database: the desktop app is still open, or stopped in the middle of writing
     */
    public static void checkNoUnfinishedTransaction(Path file) {
        for (String suffix : new String[]{"-journal", "-wal"}) {
            Path sidecar = file.resolveSibling(file.getFileName() + suffix);
            try {
                if (Files.exists(sidecar) && Files.size(sidecar) > 0) {
                    throw new DesktopFileException("The database has an unfinished transaction (" + sidecar.getFileName()
                            + "): close the desktop app, or open the database in it once and close it, then try again");
                }
            } catch (IOException e) {
                throw new DesktopFileException("Cannot check " + sidecar.getFileName() + ": " + e.getMessage(), e);
            }
        }
    }

    private static Connection connect(Path file) {
        SQLiteConfig config = new SQLiteConfig();
        config.setReadOnly(true);
        config.setOpenMode(SQLiteOpenMode.OPEN_URI);
        config.enableLoadExtension(false);
        config.setPragma(SQLiteConfig.Pragma.LIMIT_ATTACHED, "0");
        config.setPragma(SQLiteConfig.Pragma.LIMIT_LENGTH, Integer.toString(SQLITE_LENGTH_LIMIT));
        // A URI, so that no character of the path can add options of its own.
        String url = "jdbc:sqlite:" + file.toAbsolutePath().toUri() + "?mode=ro";
        try {
            Connection connection = config.createConnection(url);
            try (Statement statement = connection.createStatement()) {
                // Schema-defined SQL (views, triggers, defaults) may not call functions with side
                // effects; nothing in the file is executed anyway, as only fixed queries are run.
                statement.execute("PRAGMA trusted_schema = OFF");
                statement.execute("PRAGMA query_only = ON");
                statement.execute("PRAGMA cell_size_check = ON");
            } catch (SQLException e) {
                closeQuietly(connection);
                throw e;
            }
            return connection;
        } catch (SQLException e) {
            throw new DesktopFileException("Not a readable SQLite database: " + e.getMessage(), e);
        }
    }

    private static int check(Connection connection) {
        try (Statement statement = connection.createStatement()) {
            try (ResultSet rs = statement.executeQuery("PRAGMA quick_check(1)")) {
                String result = rs.next() ? rs.getString(1) : null;
                if (!"ok".equals(result)) {
                    throw new DesktopFileException("The database is damaged (SQLite's integrity check reports: "
                            + ImportText.show(result) + ")");
                }
            }
            int version;
            try (ResultSet rs = statement.executeQuery("PRAGMA user_version")) {
                version = rs.next() ? rs.getInt(1) : 0;
            }
            if (version == 0) {
                throw new DesktopFileException("The database has no schema version, so it was not written by the "
                        + "desktop app");
            }
            if (version < OLDEST_VERSION || version > NEWEST_VERSION) {
                throw new DesktopFileException("The database has schema version " + version + "; this server imports "
                        + "desktop databases of versions " + OLDEST_VERSION + " to " + NEWEST_VERSION
                        + (version > NEWEST_VERSION ? " (update the server first)" : ""));
            }
            Map<String, Map<String, String>> expected = expectedTables(version);
            checkSchemaObjects(statement, expected, version);
            for (Map.Entry<String, Map<String, String>> table : expected.entrySet()) {
                checkColumns(connection, table.getKey(), table.getValue());
            }
            return version;
        } catch (SQLException e) {
            throw new DesktopFileException("Not a readable SQLite database: " + e.getMessage(), e);
        }
    }

    private static Map<String, Map<String, String>> expectedTables(int version) {
        Map<String, Map<String, String>> tables = new LinkedHashMap<>();
        tables.put("accounts", version >= 2 ? ACCOUNTS_V2 : ACCOUNTS_V1);
        tables.put("water_source_reports", SOURCE_REPORTS);
        if (version >= 2) {
            tables.put("water_purity_reports", PURITY_REPORTS);
            tables.put("security_log", SECURITY_LOG);
        }
        if (version >= 3) {
            tables.put("app_settings", APP_SETTINGS);
        }
        return tables;
    }

    private static void checkSchemaObjects(Statement statement, Map<String, Map<String, String>> expected,
                                           int version) throws SQLException {
        Set<String> found = new HashSet<>();
        int objects = 0;
        try (ResultSet rs = statement.executeQuery("SELECT type, name, tbl_name, upper(substr(coalesce(sql, ''), 1, 40))"
                + " FROM sqlite_schema")) {
            while (rs.next()) {
                if (++objects > MAX_SCHEMA_OBJECTS) {
                    throw notDesktop("it has far more tables and indexes than a desktop database");
                }
                String type = rs.getString(1);
                String name = rs.getString(2);
                String table = rs.getString(3);
                String sql = rs.getString(4);
                switch (type == null ? "" : type) {
                    case "table" -> {
                        if (expected.containsKey(name)) {
                            if (!sql.startsWith("CREATE TABLE")) {
                                throw notDesktop("its table " + ImportText.show(name) + " is not a plain table");
                            }
                            found.add(name);
                        } else if (!isSqliteInternal(name, version)) {
                            throw notDesktop("it has a table " + ImportText.show(name)
                                    + " that desktop databases do not have");
                        }
                    }
                    case "index", "trigger" -> {
                        if (!expected.containsKey(table)) {
                            throw notDesktop("it has an index or trigger on " + ImportText.show(table));
                        }
                    }
                    default -> throw notDesktop("it has a " + ImportText.show(type) + " (" + ImportText.show(name)
                            + "), which desktop databases do not have");
                }
            }
        }
        for (String table : expected.keySet()) {
            if (!found.contains(table)) {
                throw notDesktop("the table " + table + " of schema version " + version + " is missing");
            }
        }
    }

    private static boolean isSqliteInternal(String name, int version) {
        return (version >= 2 && "sqlite_sequence".equals(name)) || "sqlite_stat1".equals(name)
                || "sqlite_stat4".equals(name);
    }

    private static void checkColumns(Connection connection, String table, Map<String, String> expected)
            throws SQLException {
        Map<String, String> actual = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT name, upper(type), hidden FROM pragma_table_xinfo(?)")) {
            statement.setString(1, table);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    if (rs.getInt(3) != 0) {
                        throw notDesktop("its table " + table + " has a hidden or generated column");
                    }
                    if (actual.size() > expected.size()) {
                        break;
                    }
                    actual.put(rs.getString(1), rs.getString(2));
                }
            }
        }
        if (!actual.equals(expected)) {
            throw notDesktop("its table " + table + " does not have the columns of a desktop database");
        }
    }

    private static DesktopFileException notDesktop(String why) {
        return new DesktopFileException("Not a desktop app database: " + why);
    }

    private static Map<String, String> columns(String... definitions) {
        Map<String, String> columns = new LinkedHashMap<>();
        for (String definition : definitions) {
            String[] parts = definition.split(" ");
            columns.put(parts[0], parts[1]);
        }
        return Map.copyOf(columns);
    }

    private static Map<String, String> with(Map<String, String> columns, String definition) {
        Map<String, String> more = new HashMap<>(columns);
        String[] parts = definition.split(" ");
        more.put(parts[0], parts[1]);
        return Map.copyOf(more);
    }

    // ------------------------------------------------------------------ rows

    /**
     * Streams the account rows, in the file's order, each checked.
     *
     * @throws DesktopFileException if the table cannot be read to the end
     */
    public void accounts(Consumer<DesktopRow<DesktopAccount>> sink) {
        String sql = "SELECT " + String.join(", ", text("username_key", MAX_TEXT), text("username", MAX_TEXT),
                text("account_type", MAX_ENUM), text("password_hash", MAX_PASSWORD_HASH),
                text("first_name", MAX_TEXT), text("last_name", MAX_TEXT), text("email", MAX_TEXT),
                text("phone", MAX_TEXT), text("address", MAX_TEXT),
                version >= 2 ? number("banned") : "'integer', 0")
                + " FROM accounts";
        stream("accounts", sql, (values, row) -> {
            String key = null;
            String username = null;
            try {
                key = values.text("username key", MAX_TEXT);
                username = Validation.normalizeId(values.text("username", MAX_TEXT));
                if (!Validation.isValidId(username)) {
                    throw new Refused("username: " + Validation.MSG_INVALID_ID);
                }
                if (!Validation.isValidNewId(username)) {
                    throw new Refused("username: " + Validation.MSG_INVISIBLE_ID);
                }
                if (!key.equals(Validation.idKey(username))) {
                    throw new Refused("the username key does not match the username");
                }
                AccountType type = enumValue(AccountType.class, "account type", values.text("account type", MAX_ENUM));
                String hash = values.text("password hash", MAX_PASSWORD_HASH);
                if (PasswordHasher.iterationsOf(hash).isEmpty()) {
                    throw new Refused("the password hash is not one the server can check (" + PasswordHasher.ALGORITHM_ID
                            + " with " + PasswordHasher.MIN_ITERATIONS + " to " + PasswordHasher.MAX_ITERATIONS
                            + " iterations)");
                }
                String firstName = values.text("first name", MAX_TEXT);
                String lastName = values.text("last name", MAX_TEXT);
                String email = values.text("e-mail", MAX_TEXT);
                String profileError = Validation.validateProfile(firstName, lastName, email).orElse(null);
                if (profileError != null) {
                    throw new Refused(profileError);
                }
                String phone = plain("phone", values.text("phone", MAX_TEXT));
                String address = plain("address", values.text("address", MAX_TEXT));
                long banned = values.integer("banned");
                if (banned != 0 && banned != 1) {
                    throw new Refused("banned is neither 0 nor 1");
                }
                return new DesktopRow.Valid<>(new DesktopAccount(username, type, hash, firstName, lastName, email,
                        phone, address, banned == 1));
            } catch (Refused e) {
                String what = username != null ? ImportText.show(username)
                        : key != null ? ImportText.show(key) : "account row " + row;
                return new DesktopRow.Invalid<>(what, key, e.getMessage());
            }
        }, sink);
    }

    /**
     * Streams the water source reports in report number order, each checked.
     *
     * @throws DesktopFileException if the table cannot be read to the end
     */
    public void sourceReports(Consumer<DesktopRow<WaterSourceReport>> sink) {
        String sql = "SELECT " + String.join(", ", number("report_number"), text("reporter", MAX_TEXT),
                number("reported_at_ms"), number("latitude"), number("longitude"), text("water_type", MAX_ENUM),
                text("water_condition", MAX_ENUM))
                + " FROM water_source_reports ORDER BY report_number";
        int[] previous = {0};
        stream("water_source_reports", sql, (values, row) -> {
            Integer number = null;
            try {
                int n = reportNumber(values);
                number = n;
                notRepeated(n, previous);
                String reporter = reporter(values);
                Instant reportedAt = reportedAt(values);
                double latitude = values.real("latitude");
                double longitude = values.real("longitude");
                WaterSourceType type = enumValue(WaterSourceType.class, "water type",
                        values.text("water type", MAX_ENUM));
                WaterSourceCondition condition = enumValue(WaterSourceCondition.class, "water condition",
                        values.text("water condition", MAX_ENUM));
                return new DesktopRow.Valid<>(model(() -> new WaterSourceReport(n, reporter, reportedAt,
                        latitude, longitude, type, condition)));
            } catch (Refused e) {
                return new DesktopRow.Invalid<>(number != null ? "source report " + number : "source report row " + row,
                        null, e.getMessage());
            }
        }, sink);
    }

    /**
     * Streams the water purity reports in report number order, each checked (none in schema
     * version 1).
     *
     * @throws DesktopFileException if the table cannot be read to the end
     */
    public void purityReports(Consumer<DesktopRow<WaterPurityReport>> sink) {
        if (version < 2) {
            return;
        }
        String sql = "SELECT " + String.join(", ", number("report_number"), text("reporter", MAX_TEXT),
                number("reported_at_ms"), number("latitude"), number("longitude"),
                text("overall_condition", MAX_ENUM), number("virus_ppm"), number("contaminant_ppm"))
                + " FROM water_purity_reports ORDER BY report_number";
        int[] previous = {0};
        stream("water_purity_reports", sql, (values, row) -> {
            Integer number = null;
            try {
                int n = reportNumber(values);
                number = n;
                notRepeated(n, previous);
                String reporter = reporter(values);
                Instant reportedAt = reportedAt(values);
                double latitude = values.real("latitude");
                double longitude = values.real("longitude");
                WaterPurityCondition condition = enumValue(WaterPurityCondition.class, "overall condition",
                        values.text("overall condition", MAX_ENUM));
                double virus = values.real("virus PPM");
                double contaminant = values.real("contaminant PPM");
                return new DesktopRow.Valid<>(model(() -> new WaterPurityReport(n, reporter, reportedAt,
                        new GeoPoint(latitude, longitude), condition, virus, contaminant)));
            } catch (Refused e) {
                return new DesktopRow.Invalid<>(number != null ? "purity report " + number : "purity report row " + row,
                        null, e.getMessage());
            }
        }, sink);
    }

    private static int reportNumber(Values values) throws Refused, SQLException {
        long number = values.integer("report number");
        if (number < 1 || number > Integer.MAX_VALUE) {
            throw new Refused("the report number is out of range");
        }
        return (int) number;
    }

    /** Rows come in number order, so a repeated number follows the first one directly. */
    private static void notRepeated(int number, int[] previous) throws Refused {
        if (number == previous[0]) {
            throw new Refused("the report number appears twice");
        }
        previous[0] = number;
    }

    private static String reporter(Values values) throws Refused, SQLException {
        String reporter = Validation.normalizeId(values.text("reporter", MAX_TEXT));
        if (!Validation.isValidId(reporter)) {
            throw new Refused("reporter: " + Validation.MSG_INVALID_ID);
        }
        return reporter;
    }

    private Instant reportedAt(Values values) throws Refused, SQLException {
        long millis = values.integer("report time");
        Instant at = Instant.ofEpochMilli(millis);
        if (millis < 0 || at.isAfter(latest)) {
            throw new Refused("the report time is before 1970 or in the future");
        }
        return at;
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, String field, String name) throws Refused {
        for (E constant : type.getEnumConstants()) {
            if (constant.name().equals(name)) {
                return constant;
            }
        }
        throw new Refused(field + " " + ImportText.show(name) + " is not one of "
                + Arrays.stream(type.getEnumConstants()).map(Enum::name).collect(Collectors.joining(", ")));
    }

    private static String plain(String field, String value) throws Refused {
        for (int i = 0; i < value.length(); i++) {
            if (SecurityEvent.isLineBreaking(value.charAt(i))) {
                throw new Refused(field + " contains control characters");
            }
        }
        return value;
    }

    private interface ModelFactory<T> {
        T create();
    }

    /** The core's model rules (coordinates, PPM ranges, ...) as a refusal. */
    private static <T> T model(ModelFactory<T> factory) throws Refused {
        try {
            return factory.create();
        } catch (IllegalArgumentException e) {
            throw new Refused(e.getMessage());
        }
    }

    // ------------------------------------------------------------------ bounded reading

    /** Type, size and (only if small enough) the value of a text column. */
    private static String text(String column, int maxChars) {
        return "typeof(" + column + "), octet_length(" + column + "), CASE WHEN typeof(" + column + ") = 'text'"
                + " AND octet_length(" + column + ") <= " + (maxChars * MAX_BYTES_PER_CHAR) + " THEN " + column
                + " END";
    }

    /** Type and value of a numeric column. */
    private static String number(String column) {
        return "typeof(" + column + "), CASE WHEN typeof(" + column + ") IN ('integer', 'real') THEN " + column + " END";
    }

    private interface RowReader<T> {
        DesktopRow<T> read(Values values, long row) throws SQLException;
    }

    private <T> void stream(String table, String sql, RowReader<T> reader, Consumer<DesktopRow<T>> sink) {
        try (Statement statement = connection.createStatement()) {
            statement.setFetchSize(100);
            try (ResultSet rs = statement.executeQuery(sql)) {
                long row = 0;
                while (rs.next()) {
                    sink.accept(reader.read(new Values(rs), ++row));
                }
            }
        } catch (SQLException e) {
            throw new DesktopFileException("Could not read the table " + table + " to the end: " + e.getMessage(), e);
        }
    }

    /** The columns of one row, read left to right. */
    private static final class Values {
        private final ResultSet rs;
        private int column = 1;

        Values(ResultSet rs) {
            this.rs = rs;
        }

        String text(String field, int maxChars) throws Refused, SQLException {
            String type = rs.getString(column++);
            long bytes = rs.getLong(column++);
            String value = rs.getString(column++);
            if (!"text".equals(type)) {
                throw new Refused(field + " is " + describe(type) + " instead of text");
            }
            if (value == null || value.length() > maxChars) {
                throw new Refused(field + " is too long (" + bytes + " bytes; at most " + maxChars + " characters)");
            }
            return value;
        }

        long integer(String field) throws Refused, SQLException {
            String type = rs.getString(column++);
            if (!"integer".equals(type)) {
                column++;
                throw new Refused(field + " is " + describe(type) + " instead of a whole number");
            }
            return rs.getLong(column++);
        }

        double real(String field) throws Refused, SQLException {
            String type = rs.getString(column++);
            if (!"real".equals(type) && !"integer".equals(type)) {
                column++;
                throw new Refused(field + " is " + describe(type) + " instead of a number");
            }
            double value = rs.getDouble(column++);
            if (!Double.isFinite(value)) {
                throw new Refused(field + " is not a finite number");
            }
            return value;
        }

        private static String describe(String type) {
            return switch (type == null ? "" : type.toLowerCase(Locale.ROOT)) {
                case "null" -> "missing (NULL; a NaN is stored as NULL)";
                case "blob" -> "binary data";
                case "integer", "real" -> "a number";
                case "text" -> "text";
                default -> "of an unknown type";
            };
        }
    }

    /** A row check failed; the message is the reason shown in the report. */
    private static final class Refused extends Exception {
        Refused(String message) {
            super(message, null, false, false);
        }
    }

    @Override
    public void close() {
        closeQuietly(connection);
    }

    private static void closeQuietly(Connection connection) {
        try {
            connection.close();
        } catch (SQLException e) {
            // read-only: nothing to lose
        }
    }
}
