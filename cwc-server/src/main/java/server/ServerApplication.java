package server;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import server.cli.CreateAdminCommand;
import server.cli.ImportSqliteCommand;
import server.cli.PasswordSource;
import server.persistence.jdbc.DatabaseRoles;
import server.persistence.jdbc.JdbcPersistenceConfiguration;

import java.io.Console;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * The Clean Water Crowdsourcing server: a JSON API under {@code /api/v1} backed by
 * PostgreSQL.
 * <pre>
 *   java -jar cwc-server.jar                                   start the server
 *   java -jar cwc-server.jar create-admin --id admin --email a@example.org   create the first administrator
 *   java -jar cwc-server.jar import-sqlite cwc.db --dry-run                    import a desktop database
 *   java -jar cwc-server.jar migrate                                           migrate the schema and exit
 * </pre>
 * Spring Boot's generated default user is switched off: the only accounts are the
 * application's own.
 */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class ServerApplication {

    /** Environment variable naming a file with the administrator password for create-admin. */
    public static final String ADMIN_PASSWORD_FILE = "CWC_ADMIN_PASSWORD_FILE";

    /** The command that only migrates the schema (for {@code CWC_DB_MIGRATIONS=external}). */
    public static final String MIGRATE = "migrate";

    private static final Logger LOGGER = LoggerFactory.getLogger(ServerApplication.class);

    /**
     * Starts the web server, or runs a command given as the first argument.
     *
     * @param args Spring Boot arguments, or {@code create-admin}, {@code import-sqlite} or
     *             {@code migrate} and its options
     */
    public static void main(String[] args) {
        if (args.length > 0 && MIGRATE.equals(args[0])) {
            System.exit(migrate(Arrays.asList(args).subList(1, args.length)));
        }
        if (args.length > 0 && CreateAdminCommand.NAME.equals(args[0])) {
            System.exit(createAdmin(Arrays.asList(args).subList(1, args.length)));
        }
        if (args.length > 0 && ImportSqliteCommand.NAME.equals(args[0])) {
            System.exit(importSqlite(Arrays.asList(args).subList(1, args.length)));
        }
        SpringApplication.run(ServerApplication.class, args);
    }

    /**
     * Runs {@code create-admin} without starting the web server (the database schema is
     * created or upgraded first, as at server start).
     *
     * @return the exit code
     */
    static int createAdmin(List<String> args) {
        SpringApplication app = new SpringApplication(ServerApplication.class);
        app.setWebApplicationType(WebApplicationType.NONE);
        try (ConfigurableApplicationContext context = app.run()) {
            return context.getBean(CreateAdminCommand.class).run(args, passwordSource());
        }
    }

    /**
     * Runs {@code import-sqlite} without starting the web server (the database schema is
     * created or upgraded first, as at server start).
     *
     * @return the exit code
     */
    static int importSqlite(List<String> args) {
        SpringApplication app = new SpringApplication(ServerApplication.class);
        app.setWebApplicationType(WebApplicationType.NONE);
        // The driver's messages leave out the server's detail (e.g. "Failing row contains (...)"), which
        // quotes row data. The command prints no driver message anyway (ImportSqliteCommand.describeFailure).
        app.setDefaultProperties(Map.of("spring.datasource.hikari.data-source-properties.logServerErrorDetail", "false"));
        try (ConfigurableApplicationContext context = app.run()) {
            return context.getBean(ImportSqliteCommand.class).run(args);
        }
    }

    /**
     * Runs {@code migrate}: applies the migrations as the migration role (or the single role)
     * and exits, without starting the web server or connecting as the runtime role. Used before
     * starting a server with {@code CWC_DB_MIGRATIONS=external}, whatever that setting says here.
     *
     * @return the exit code: 0 migrated (or nothing to do), 2 wrong arguments; a failed
     *         migration ends the JVM with an exception (exit code 1)
     */
    static int migrate(List<String> args) {
        if (!args.isEmpty()) {
            LOGGER.error("migrate takes no arguments (settings come from the environment, as for the server)");
            return 2;
        }
        SpringApplication app = new SpringApplication(ServerApplication.class);
        app.setWebApplicationType(WebApplicationType.NONE);
        // Command-line properties outrank the environment: this process migrates, whatever
        // CWC_DB_MIGRATIONS says, and skips the runtime role's start-up check.
        try (ConfigurableApplicationContext context = app.run(
                "--cwc.db.migrations=" + DatabaseRoles.ON_START,
                "--" + JdbcPersistenceConfiguration.MIGRATE_ONLY + "=true")) {
            MigrationInfo current = context.getBean(Flyway.class).info().current();
            LOGGER.info("Migrations done: the database schema is at version {}",
                    current == null || current.getVersion() == null ? "(none)" : current.getVersion());
            return 0;
        }
    }

    private static PasswordSource passwordSource() {
        String file = System.getenv(ADMIN_PASSWORD_FILE);
        if (file != null && !file.isBlank()) {
            return PasswordSource.file(Path.of(file));
        }
        Console console = System.console();
        if (console != null && isTerminal(console)) {
            return PasswordSource.console(console);
        }
        return PasswordSource.firstLine(new InputStreamReader(System.in, StandardCharsets.UTF_8));
    }

    /**
     * Since Java 22 {@code System.console()} also exists when stdin is piped; only a real
     * terminal is asked twice without echo.
     */
    private static boolean isTerminal(Console console) {
        try {
            return (Boolean) Console.class.getMethod("isTerminal").invoke(console);
        } catch (ReflectiveOperationException e) {
            return true; // Java 17 to 21: a console exists only on a terminal
        }
    }
}
