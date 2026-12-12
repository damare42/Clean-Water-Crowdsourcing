package server.support;

import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * The PostgreSQL 16 database of the integration tests (-Pit), chosen in this order:
 * <ol>
 *     <li>{@code CWC_TEST_DB_URL} (environment) or {@code -Dcwc.test.db.url}: a JDBC URL with
 *         user and password, e.g. {@code jdbc:postgresql://localhost:5432/cwc_test?user=cwc_test&password=test};</li>
 *     <li>a Testcontainers {@code postgres:16} container, if a Docker daemon is available;</li>
 *     <li>otherwise the tests fail with a message saying how to provide one.</li>
 * </ol>
 * The database is migrated with the server's Flyway scripts. Tests empty it with
 * {@link #reset()}; never point this at a database whose data you want to keep.
 */
public final class TestDatabase {

    private static String url;
    private static DataSource dataSource;

    private TestDatabase() {
    }

    /**
     * @return the JDBC URL (with credentials)
     */
    public static synchronized String url() {
        if (url == null) {
            String configured = System.getenv("CWC_TEST_DB_URL");
            if (configured == null || configured.isBlank()) {
                configured = System.getProperty("cwc.test.db.url");
            }
            if (configured != null && !configured.isBlank()) {
                url = configured.strip();
            } else if (dockerAvailable()) {
                PostgreSQLContainer container = new PostgreSQLContainer("postgres:16");
                container.start();
                Runtime.getRuntime().addShutdownHook(new Thread(container::stop));
                url = container.getJdbcUrl() + (container.getJdbcUrl().contains("?") ? "&" : "?")
                        + "user=" + container.getUsername() + "&password=" + container.getPassword();
            } else {
                throw new IllegalStateException("The integration tests need PostgreSQL 16: set CWC_TEST_DB_URL "
                        + "(e.g. jdbc:postgresql://localhost:5432/cwc_test?user=cwc_test&password=test; see the "
                        + "README, \"Server\") or start a Docker daemon for Testcontainers.");
            }
        }
        return url;
    }

    private static boolean dockerAvailable() {
        try {
            return DockerClientFactory.instance().isDockerAvailable();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * @return a data source for the test database, migrated to the latest schema
     */
    public static synchronized DataSource dataSource() {
        if (dataSource == null) {
            DriverManagerDataSource ds = new DriverManagerDataSource(url());
            ds.setDriverClassName("org.postgresql.Driver");
            Flyway.configure().dataSource(ds).load().migrate();
            dataSource = ds;
        }
        return dataSource;
    }

    public static JdbcClient jdbc() {
        return JdbcClient.create(dataSource());
    }

    public static TransactionTemplate transactions() {
        return new TransactionTemplate(new DataSourceTransactionManager(dataSource()));
    }

    /**
     * Deletes all rows, including the append-only security log (as the retention job may).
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
}
