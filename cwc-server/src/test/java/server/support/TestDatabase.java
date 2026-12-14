package server.support;

import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import server.persistence.jdbc.DatabaseRoles;

import javax.sql.DataSource;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * The PostgreSQL 16 database of the integration tests (-Pit), chosen in this order:
 * <ol>
 *     <li>{@code CWC_TEST_DB_URL} (environment) or {@code -Dcwc.test.db.url}: a JDBC URL with
 *         user and password, e.g. {@code jdbc:postgresql://localhost:5432/cwc_test?user=cwc_test&password=test};</li>
 *     <li>a Testcontainers {@code postgres:16} container, if a Docker daemon is available;</li>
 *     <li>otherwise the tests fail with a message saying how to provide one.</li>
 * </ol>
 * The URL's user owns the schema and runs the migrations. <b>Split-role mode</b>, as in
 * production: with {@code CWC_TEST_DB_RUNTIME_USER} and {@code CWC_TEST_DB_RUNTIME_PASSWORD}
 * (or {@code -Dcwc.test.db.runtime-user} / {@code -password}) naming a second role, the server
 * under test and the repositories connect as that runtime role, which only has the grants of
 * {@code R__runtime_grants.sql}; the Testcontainers database always runs in split mode (it
 * creates the roles itself). Without them one role does everything (single-role mode).
 * <p>
 * The database is migrated with the server's Flyway scripts. Tests empty it with
 * {@link #reset()}; never point this at a database whose data you want to keep.
 */
public final class TestDatabase {

    private static String url;
    private static String runtimeUser;
    private static String runtimePassword;
    private static DataSource dataSource;
    private static DataSource runtimeDataSource;

    private TestDatabase() {
    }

    /**
     * @return the JDBC URL with the owner's (migration role's) credentials
     */
    public static synchronized String url() {
        if (url == null) {
            String configured = setting("CWC_TEST_DB_URL", "cwc.test.db.url");
            if (configured != null) {
                url = configured;
                runtimeUser = setting("CWC_TEST_DB_RUNTIME_USER", "cwc.test.db.runtime-user");
                runtimePassword = setting("CWC_TEST_DB_RUNTIME_PASSWORD", "cwc.test.db.runtime-password");
            } else if (dockerAvailable()) {
                startContainer();
            } else {
                throw new IllegalStateException("The integration tests need PostgreSQL 16: set CWC_TEST_DB_URL "
                        + "(e.g. jdbc:postgresql://localhost:5432/cwc_test?user=cwc_test&password=test; see the "
                        + "README, \"Server\") or start a Docker daemon for Testcontainers.");
            }
            if (runtimeUser != null && runtimeUser.equals(parameter(url, "user"))) {
                runtimeUser = null;
            }
        }
        return url;
    }

    /** The container's superuser creates an owner and a runtime role, as an operator would. */
    private static void startContainer() {
        PostgreSQLContainer container = new PostgreSQLContainer("postgres:16");
        container.start();
        Runtime.getRuntime().addShutdownHook(new Thread(container::stop));
        String base = container.getJdbcUrl();
        String superUrl = base + (base.contains("?") ? "&" : "?") + "user=" + container.getUsername()
                + "&password=" + container.getPassword();
        try (Connection c = new DriverManagerDataSource(superUrl).getConnection(); Statement s = c.createStatement()) {
            s.execute("create role cwc_owner login password 'cwc_owner'");
            s.execute("create role cwc_runtime login password 'cwc_runtime'");
            s.execute("create database cwc_split owner cwc_owner");
        } catch (SQLException e) {
            throw new IllegalStateException("Could not create the test roles", e);
        }
        String splitBase = base.replaceFirst("/[^/?]+(\\?|$)", "/cwc_split$1");
        url = splitBase + (splitBase.contains("?") ? "&" : "?") + "user=cwc_owner&password=cwc_owner";
        runtimeUser = "cwc_runtime";
        runtimePassword = "cwc_runtime";
    }

    private static String setting(String environment, String property) {
        String value = System.getenv(environment);
        if (value == null || value.isBlank()) {
            value = System.getProperty(property);
        }
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static boolean dockerAvailable() {
        try {
            return DockerClientFactory.instance().isDockerAvailable();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * @return whether the server under test runs as a separate, restricted runtime role
     */
    public static synchronized boolean split() {
        url();
        return runtimeUser != null;
    }

    /**
     * @return the URL without user and password parameters
     */
    public static String baseUrl() {
        String full = url();
        int query = full.indexOf('?');
        if (query < 0) {
            return full;
        }
        List<String> kept = new ArrayList<>();
        for (String parameter : full.substring(query + 1).split("&")) {
            String name = parameter.split("=", 2)[0].toLowerCase(Locale.ROOT);
            if (!name.equals("user") && !name.equals("password") && !parameter.isEmpty()) {
                kept.add(parameter);
            }
        }
        return full.substring(0, query) + (kept.isEmpty() ? "" : "?" + String.join("&", kept));
    }

    /** The owner (migration role). */
    public static String ownerUser() {
        return parameter(url(), "user");
    }

    public static String ownerPassword() {
        return parameter(url(), "password");
    }

    /** The role the server under test connects as: the runtime role, or the owner in single-role mode. */
    public static String runtimeUser() {
        return split() ? runtimeUser : ownerUser();
    }

    public static String runtimePassword() {
        return split() ? runtimePassword : ownerPassword();
    }

    /**
     * @return the JDBC URL with the runtime role's credentials
     */
    public static String runtimeUrl() {
        String base = baseUrl();
        return base + (base.contains("?") ? "&" : "?") + "user=" + encode(runtimeUser())
                + "&password=" + encode(runtimePassword());
    }

    /**
     * The Spring properties for a server (or command) under test: it connects as the runtime
     * role and, in split mode, migrates as the owner.
     */
    public static Map<String, String> serverProperties() {
        Map<String, String> properties = new LinkedHashMap<>();
        properties.put("spring.datasource.url", baseUrl());
        properties.put("spring.datasource.username", runtimeUser());
        properties.put("spring.datasource.password", runtimePassword());
        properties.put("cwc.db.migration-user", split() ? ownerUser() : "");
        properties.put("cwc.db.migration-password", split() ? ownerPassword() : "");
        return properties;
    }

    /** Registers {@link #serverProperties()} for a {@code @SpringBootTest}. */
    public static void register(DynamicPropertyRegistry registry) {
        for (String name : serverProperties().keySet()) {
            registry.add(name, () -> serverProperties().get(name));
        }
    }

    /**
     * @return a data source for the test database as the owner, migrated to the latest schema
     *         (for fixtures and checks that the runtime role may not do)
     */
    public static synchronized DataSource dataSource() {
        if (dataSource == null) {
            DriverManagerDataSource ds = new DriverManagerDataSource(url());
            ds.setDriverClassName("org.postgresql.Driver");
            Flyway.configure().dataSource(ds)
                    // As the server sets it (DatabaseRoles#customize): the runtime role in both modes.
                    .placeholders(Map.of(DatabaseRoles.RUNTIME_ROLE_PLACEHOLDER,
                            Objects.requireNonNullElse(runtimeUser(), "")))
                    .load().migrate();
            dataSource = ds;
        }
        return dataSource;
    }

    /**
     * @return a data source connecting as the runtime role (the owner in single-role mode)
     */
    public static synchronized DataSource runtimeDataSource() {
        if (runtimeDataSource == null) {
            dataSource();
            DriverManagerDataSource ds = new DriverManagerDataSource(runtimeUrl());
            ds.setDriverClassName("org.postgresql.Driver");
            runtimeDataSource = ds;
        }
        return runtimeDataSource;
    }

    /** As the owner. */
    public static JdbcClient jdbc() {
        return JdbcClient.create(dataSource());
    }

    /** As the owner. */
    public static TransactionTemplate transactions() {
        return new TransactionTemplate(new DataSourceTransactionManager(dataSource()));
    }

    /** As the runtime role: what the server's repositories use. */
    public static JdbcClient runtimeJdbc() {
        return JdbcClient.create(runtimeDataSource());
    }

    /** As the runtime role, for repositories built on {@link #runtimeJdbc()}. */
    public static TransactionTemplate runtimeTransactions() {
        return new TransactionTemplate(new DataSourceTransactionManager(runtimeDataSource()));
    }

    /**
     * Deletes all rows, including the append-only security log (as the owner, which may).
     */
    public static void reset() {
        try (Connection c = dataSource().getConnection(); Statement s = c.createStatement()) {
            c.setAutoCommit(false);
            s.execute("set local cwc.retention_job = 'on'");
            s.execute("truncate imports, source_reports, purity_reports, revoked_sessions, sessions, login_failures,"
                    + " app_settings,"
                    + " security_log,"
                    + " accounts");
            c.commit();
        } catch (SQLException e) {
            throw new IllegalStateException("Could not empty the test database", e);
        }
    }

    private static String parameter(String jdbcUrl, String name) {
        int query = jdbcUrl.indexOf('?');
        if (query < 0) {
            return null;
        }
        for (String parameter : jdbcUrl.substring(query + 1).split("&")) {
            String[] pair = parameter.split("=", 2);
            if (pair[0].equalsIgnoreCase(name)) {
                return pair.length > 1 ? URLDecoder.decode(pair[1], StandardCharsets.UTF_8) : "";
            }
        }
        return null;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }
}
