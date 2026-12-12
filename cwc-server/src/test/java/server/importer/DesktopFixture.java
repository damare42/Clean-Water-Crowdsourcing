package server.importer;

import fxapp.AppContext;
import model.Account;
import model.AccountType;
import model.GeoPoint;
import model.WaterPurityCondition;
import model.WaterSourceCondition;
import model.WaterSourceType;
import model.geo.GeoConfig;
import model.persistence.DatabaseLocation;
import model.persistence.SqliteDatabase;
import model.security.PasswordHasher;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Desktop databases for the import tests, written by the desktop app's own code
 * ({@link AppContext} with its SQLite repositories and the core services), plus raw SQLite
 * files for the malformed cases.
 * <p>
 * The seeded database ({@link #seed}) holds, in schema version {@value SqliteDatabase#SCHEMA_VERSION}:
 * <ul>
 *     <li>{@code root}: the administrator (PBKDF2 with the desktop's default 210,000 iterations);</li>
 *     <li>{@code alice} (User), {@code bob} (Worker), {@code dave} (User, banned by root), all
 *         with 1,000 iterations, and {@code Carol} (Manager, 210,000 iterations);</li>
 *     <li>{@code erin} (User), deleted by root after filing a report, so her report has no
 *         account in the file;</li>
 *     <li>{@value #SOURCE_REPORTS} water source reports (alice 2, bob 1, dave 1, erin 1) and
 *         {@value #PURITY_REPORTS} purity reports (bob 2, Carol 1).</li>
 * </ul>
 */
public final class DesktopFixture {

    public static final String PASSWORD_ROOT = "rootpass1";
    public static final String PASSWORD_ALICE = "alicepass1";
    public static final String PASSWORD_BOB = "bobpass1";
    public static final String PASSWORD_CAROL = "carolpass1";
    public static final String PASSWORD_DAVE = "davepass1";
    /** Accounts in the seeded file (erin was deleted). */
    public static final int ACCOUNTS = 5;
    public static final int SOURCE_REPORTS = 5;
    public static final int PURITY_REPORTS = 3;
    /** When the first desktop event happened; later ones follow a minute apart. */
    public static final Instant START = Instant.parse("2026-01-15T09:00:00Z");

    private DesktopFixture() {
    }

    /**
     * Writes the seeded desktop database described above.
     */
    public static void seed(Path file) {
        TickingClock clock = new TickingClock(START);
        DatabaseLocation location = DatabaseLocation.file(file);
        // The administrator and Carol with the desktop's default iteration count.
        try (AppContext desktop = AppContext.open(location, new PasswordHasher(), clock, ZoneOffset.UTC,
                GeoConfig.off())) {
            desktop.getAuthService().createFirstAdministrator("root", "Root", "Admin", "root@example.org",
                    "root@example.org", PASSWORD_ROOT.toCharArray(), PASSWORD_ROOT.toCharArray());
            register(desktop, "Carol", AccountType.Manager, PASSWORD_CAROL);
        }
        try (AppContext desktop = AppContext.open(location, new PasswordHasher(PasswordHasher.MIN_ITERATIONS), clock,
                ZoneOffset.UTC, GeoConfig.off())) {
            Account alice = register(desktop, "alice", AccountType.User, PASSWORD_ALICE);
            Account bob = register(desktop, "bob", AccountType.Worker, PASSWORD_BOB);
            Account dave = register(desktop, "dave", AccountType.User, PASSWORD_DAVE);
            Account erin = register(desktop, "erin", AccountType.User, "erinpass1");
            Account carol = desktop.getAuthService().findAccount("Carol").orElseThrow();
            Account root = desktop.getAuthService().findAccount("root").orElseThrow();

            desktop.getReportService().submit(alice, 33.7756, -84.3963, WaterSourceType.Lake, WaterSourceCondition.Clear);
            desktop.getReportService().submit(alice, 33.78, -84.40, WaterSourceType.Well, WaterSourceCondition.Potable);
            desktop.getReportService().submit(bob, 48.8566, 2.3522, WaterSourceType.River, WaterSourceCondition.Muddy);
            desktop.getReportService().submit(erin, -33.8688, 151.2093, WaterSourceType.Spout,
                    WaterSourceCondition.Waste);
            desktop.getReportService().submit(dave, 0.0, 179.5, WaterSourceType.Oasis, WaterSourceCondition.Clear);
            desktop.getPurityReportService().submit(bob, new GeoPoint(48.8566, 2.3522), WaterPurityCondition.Unsafe,
                    120.5, 300);
            desktop.getPurityReportService().submit(bob, new GeoPoint(48.86, 2.35), WaterPurityCondition.Treatable,
                    10, 20.25);
            desktop.getPurityReportService().submit(carol, new GeoPoint(-1.5, -70.25), WaterPurityCondition.Safe, 0, 0);

            desktop.getAccountService().setBanned(root, "dave", true);
            desktop.getAccountService().deleteAccount(root, "erin");
        }
    }

    private static Account register(AppContext desktop, String id, AccountType type, String password) {
        String email = id.toLowerCase() + "@example.org";
        return desktop.getAuthService().register(id, type, capitalized(id), "Tester", email, email,
                password.toCharArray(), password.toCharArray());
    }

    private static String capitalized(String id) {
        return Character.toUpperCase(id.charAt(0)) + id.substring(1).toLowerCase();
    }

    /**
     * Writes an empty desktop database of an older schema version with the desktop's own
     * migration statements (the app itself always upgrades to the newest).
     */
    public static void emptyOfVersion(Path file, int version) {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + file); Statement s = c.createStatement()) {
            for (List<String> step : migrations().subList(0, version)) {
                for (String sql : step) {
                    s.execute(sql);
                }
            }
            s.execute("PRAGMA user_version = " + version);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<List<String>> migrations() {
        try {
            Field field = SqliteDatabase.class.getDeclaredField("MIGRATIONS");
            field.setAccessible(true);
            return (List<List<String>>) field.get(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Runs SQL on a file directly (for damaging fixtures), with CHECK constraints off.
     */
    public static void sql(Path file, String... statements) {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + file); Statement s = c.createStatement()) {
            s.execute("PRAGMA ignore_check_constraints = ON");
            for (String sql : statements) {
                s.execute(sql);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Writes a file with the desktop's tables and columns (schema version 3) but without any of
     * its constraints, so that any value can be stored: the shape of a hostile file.
     */
    public static void unconstrained(Path file) {
        sql(file,
                "CREATE TABLE accounts (username_key TEXT, username TEXT, account_type TEXT, password_hash TEXT,"
                        + " first_name TEXT, last_name TEXT, email TEXT, phone TEXT, address TEXT, banned INTEGER)",
                "CREATE TABLE water_source_reports (report_number INTEGER, reporter TEXT, reported_at_ms INTEGER,"
                        + " latitude REAL, longitude REAL, water_type TEXT, water_condition TEXT)",
                "CREATE TABLE water_purity_reports (report_number INTEGER, reporter TEXT, reported_at_ms INTEGER,"
                        + " latitude REAL, longitude REAL, overall_condition TEXT, virus_ppm REAL, contaminant_ppm REAL)",
                "CREATE TABLE security_log (event_id INTEGER, occurred_at_ms INTEGER, event_type TEXT, actor TEXT,"
                        + " subject TEXT, detail TEXT)",
                "CREATE TABLE app_settings (key TEXT, value TEXT)",
                "PRAGMA user_version = 3");
    }

    /** A valid account row for {@link #unconstrained} files (1,000 iterations, password "secret1"). */
    public static String accountRow(String username, String type) {
        String hash = new PasswordHasher(PasswordHasher.MIN_ITERATIONS).hash("secret1".toCharArray());
        return "INSERT INTO accounts VALUES ('" + username.toLowerCase() + "', '" + username + "', '" + type + "', '"
                + hash + "', 'First', 'Last', '" + username.toLowerCase() + "@example.org', '', '', 0)";
    }

    /** A clock that moves one minute on every reading, so desktop events get distinct times. */
    static final class TickingClock extends Clock {
        private final AtomicReference<Instant> now;

        TickingClock(Instant start) {
            now = new AtomicReference<>(start);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.getAndUpdate(t -> t.plus(Duration.ofMinutes(1)));
        }
    }
}
