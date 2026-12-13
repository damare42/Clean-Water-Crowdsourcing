package server;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import server.persistence.jdbc.DatabaseRoles;
import server.support.TestDatabase;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Migrations as a separate step (P4.6): the {@code migrate} command migrates as the migration
 * role and exits; a server with {@code CWC_DB_MIGRATIONS=external} has no migration
 * credentials, refuses to start while the schema is missing or behind, and starts once the
 * command has run. Each test works in a schema of its own in the test database, so the shared
 * schema is untouched.
 */
@ExtendWith(OutputCaptureExtension.class)
class MigrateCommandIT {

    private static final String SCHEMA = "cwc_migrate_it";

    private final JdbcClient owner = TestDatabase.jdbc();

    @BeforeEach
    void freshSchema() {
        dropSchema();
        owner.sql("create schema " + SCHEMA).update();
    }

    @AfterEach
    void dropSchema() {
        owner.sql("drop schema if exists " + SCHEMA + " cascade").update();
    }

    /** The migrate step's settings: the runtime role's name, the migration role's credentials. */
    private static Map<String, String> migrateSettings() {
        Map<String, String> settings = new LinkedHashMap<>(TestDatabase.serverProperties());
        settings.put("spring.datasource.url", url());
        settings.put("spring.flyway.default-schema", SCHEMA);
        if (TestDatabase.split()) {
            // The migrate step never needs the runtime role's password.
            settings.put("spring.datasource.password", "");
        }
        return settings;
    }

    /** The server's settings with external migrations: no migration credentials at all. */
    private static Map<String, String> serverSettings() {
        Map<String, String> settings = new LinkedHashMap<>(TestDatabase.serverProperties());
        settings.put("spring.datasource.url", url());
        settings.put("spring.flyway.default-schema", SCHEMA);
        settings.put("cwc.db.migration-user", "");
        settings.put("cwc.db.migration-password", "");
        settings.put("cwc.db.migrations", DatabaseRoles.EXTERNAL);
        return settings;
    }

    private static String url() {
        String base = TestDatabase.baseUrl();
        return base + (base.contains("?") ? "&" : "?") + "currentSchema=" + SCHEMA;
    }

    private static ConfigurableApplicationContext startServer() {
        SpringApplication app = new SpringApplication(ServerApplication.class);
        app.setWebApplicationType(WebApplicationType.NONE);
        return app.run(serverSettings().entrySet().stream()
                .map(e -> "--" + e.getKey() + "=" + e.getValue())
                .toArray(String[]::new));
    }

    private static String refusal() {
        RuntimeException e = assertThrows(RuntimeException.class, () -> startServer().close());
        Throwable cause = e;
        while (cause.getCause() != null && !(cause instanceof IllegalStateException)) {
            cause = cause.getCause();
        }
        return String.valueOf(cause.getMessage());
    }

    /** Runs the command with the settings as system properties, as the environment would give them. */
    private static int withSettings(Map<String, String> settings, IntSupplier command) {
        Map<String, String> previous = new HashMap<>();
        settings.forEach((name, value) -> {
            previous.put(name, System.getProperty(name));
            System.setProperty(name, value);
        });
        try {
            return command.getAsInt();
        } finally {
            previous.forEach((name, value) -> {
                if (value == null) {
                    System.clearProperty(name);
                } else {
                    System.setProperty(name, value);
                }
            });
        }
    }

    private String latestVersion() {
        return owner.sql("select max(version::int)::text from " + SCHEMA + ".flyway_schema_history"
                        + " where success and version is not null")
                .query(String.class).single();
    }

    @Test
    void theServerWaitsForTheMigrateCommand(CapturedOutput output) {
        String empty = refusal();
        assertTrue(empty.contains("does not match this server") && empty.contains("version 1 ")
                && empty.contains("run the migrate command"), empty);

        assertEquals(0, withSettings(migrateSettings(), () -> ServerApplication.migrate(List.of())));
        String version = latestVersion();
        assertTrue(output.getAll().contains("Migrations done: the database schema is at version " + version),
                output::getAll);
        if (TestDatabase.split()) {
            assertTrue(output.getAll().contains("Database roles: migrations as " + TestDatabase.ownerUser()),
                    output::getAll);
            assertEquals(TestDatabase.ownerUser(), owner.sql(
                            "select pg_get_userbyid(relowner) from pg_class where oid = to_regclass(:table)")
                    .param("table", SCHEMA + ".security_log").query(String.class).single());
        }

        try (ConfigurableApplicationContext server = startServer()) {
            assertTrue(server.getBean(DatabaseRoles.class).external());
            assertFalse(server.getBean(DatabaseRoles.class).split(), "no migration role in the server");
        }
        assertTrue(output.getAll().contains("Database schema at version " + version
                + "; migrations run separately"), output::getAll);

        // The migrate command again: nothing to do.
        assertEquals(0, withSettings(migrateSettings(), () -> ServerApplication.migrate(List.of())));

        // A schema behind the server (as after upgrading the server without running migrate).
        TestDatabase.transactions().executeWithoutResult(status -> owner
                .sql("delete from " + SCHEMA + ".flyway_schema_history where version = :version")
                .param("version", version).update());
        String behind = refusal();
        assertTrue(behind.contains("version " + version + " ") && behind.contains("is not applied"), behind);
    }

    /** A fresh schema, migrated by the migrate command. */
    private void migrated() {
        freshSchema();
        assertEquals(0, withSettings(migrateSettings(), () -> ServerApplication.migrate(List.of())));
    }

    private void history(String sql) {
        owner.sql(sql.replace("history", SCHEMA + ".flyway_schema_history")).update();
    }

    @Test
    void theServerRefusesAHistoryThatDoesNotMatchButAcceptsNewerMigrations() {
        // A row deleted from the middle of the history: Flyway calls version 4 "ignored".
        migrated();
        history("delete from history where version = '4'");
        String deleted = refusal();
        assertTrue(deleted.contains("version 4 (") && deleted.contains("is not applied"), deleted);

        // A versioned migration applied from a different file.
        migrated();
        history("update history set checksum = checksum + 1 where version = '2'");
        String changed = refusal();
        assertTrue(changed.contains("version 2 (") && changed.contains("applied from a different file"), changed);

        // A version in the history that this server does not know, below its latest one.
        migrated();
        history("""
                insert into history (installed_rank, version, description, type, script, checksum, installed_by,
                                     execution_time, success)
                select max(installed_rank) + 1, '1.5', 'removed', 'SQL', 'V1.5__removed.sql', 1, current_user, 0, true
                from history""");
        String unknown = refusal();
        assertTrue(unknown.contains("version 1.5 (removed) is in the database's history but unknown"), unknown);

        // Runtime grants from another version (or for another CWC_DB_USER): said once.
        migrated();
        history("""
                update history set checksum = checksum + 1
                where version is null and installed_rank = (select max(installed_rank) from history
                                                             where version is null)""");
        String grants = refusal();
        assertEquals(1, grants.split("the runtime grants differ from this version's", -1).length - 1, grants);
        assertFalse(grants.matches("(?s).*version \\d.*"), grants);

        // A newer migration that succeeded (a newer server migrated; this one rolled back): fine.
        migrated();
        history("""
                insert into history (installed_rank, version, description, type, script, checksum, installed_by,
                                     execution_time, success)
                select max(installed_rank) + 1, '999', 'from a newer server', 'SQL', 'V999__newer.sql', 1, current_user,
                       0, true
                from history""");
        try (ConfigurableApplicationContext server = startServer()) {
            assertTrue(server.getBean(DatabaseRoles.class).external());
        }
        // But not one that failed.
        history("update history set success = false where version = '999'");
        String failed = refusal();
        assertTrue(failed.contains("version 999 (from a newer server) failed"), failed);
    }

    @Test
    void theServerRefusesMigrationCredentialsWithExternalMigrations() {
        Map<String, String> settings = serverSettings();
        settings.put("cwc.db.migration-user", "cwc_owner");
        settings.put("cwc.db.migration-password", "secret-owner-password");
        SpringApplication app = new SpringApplication(ServerApplication.class);
        app.setWebApplicationType(WebApplicationType.NONE);
        RuntimeException e = assertThrows(RuntimeException.class, () -> app.run(settings.entrySet().stream()
                .map(s -> "--" + s.getKey() + "=" + s.getValue()).toArray(String[]::new)).close());
        Throwable cause = e;
        while (cause.getCause() != null && !(cause instanceof IllegalStateException)) {
            cause = cause.getCause();
        }
        assertTrue(String.valueOf(cause.getMessage()).contains("must not have the migration role's credentials"),
                String.valueOf(cause.getMessage()));
    }

    @Test
    void migrateTakesNoArguments() {
        assertEquals(2, ServerApplication.migrate(List.of("--now")));
    }
}
