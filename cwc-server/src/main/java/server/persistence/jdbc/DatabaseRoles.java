package server.persistence.jdbc;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationInfoService;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * The two database roles (P4.6). In production the schema belongs to a <b>migration role</b>
 * ({@code CWC_DB_MIGRATION_USER} / {@code CWC_DB_MIGRATION_PASSWORD}) that runs Flyway, and the
 * server connects as a <b>runtime role</b> ({@code CWC_DB_USER} / {@code CWC_DB_PASSWORD}) that
 * only has the privileges granted in {@code R__runtime_grants.sql}: in particular only
 * {@code INSERT} and {@code SELECT} on the security log, whose old events it deletes through
 * the {@code security_log_retain} function. Without a migration user the server runs with one
 * role for both (local development, the default tests) and {@link #check} warns at start-up.
 * <p>
 * Where the migrations run ({@code CWC_DB_MIGRATIONS}): {@code on-start} (the default) runs them
 * when the server or a command starts, so that process holds the migration role's password.
 * {@code external} runs none: a separate step ({@code java -jar cwc-server.jar migrate}, the
 * Compose {@code migrate} service) does, and the server, which then must not be given the
 * migration role's credentials, only checks at start-up that the schema is up to date and
 * refuses to start otherwise. Then code running in the server cannot reach the owner's
 * privileges at all.
 */
public final class DatabaseRoles implements FlywayConfigurationCustomizer, FlywayMigrationStrategy {

    private static final Logger LOGGER = LoggerFactory.getLogger(DatabaseRoles.class);

    /** The Flyway placeholder naming the runtime role in {@code R__runtime_grants.sql}. */
    public static final String RUNTIME_ROLE_PLACEHOLDER = "runtimeRole";

    /** {@code cwc.db.migrations}: the server (or command) migrates when it starts. */
    public static final String ON_START = "on-start";

    /** {@code cwc.db.migrations}: a separate migrate step migrates; the server only checks. */
    public static final String EXTERNAL = "external";

    private final String url;
    private final String runtimeUser;
    private final String migrationUser;
    private final String migrationPassword;
    private final boolean external;

    /** Migrations on start (see {@link #DatabaseRoles(String, String, String, String, String)}). */
    public DatabaseRoles(String url, String runtimeUser, String migrationUser, String migrationPassword) {
        this(url, runtimeUser, migrationUser, migrationPassword, ON_START);
    }

    /**
     * @param url               the JDBC URL ({@code spring.datasource.url})
     * @param runtimeUser       the server's role ({@code spring.datasource.username}), may be empty
     * @param migrationUser     the schema owner running Flyway, empty for single-role mode
     * @param migrationPassword its password
     * @param migrations        {@link #ON_START} or {@link #EXTERNAL}
     */
    public DatabaseRoles(String url, String runtimeUser, String migrationUser, String migrationPassword,
                         String migrations) {
        this.url = Objects.requireNonNullElse(url, "");
        this.runtimeUser = Objects.requireNonNullElse(runtimeUser, "").strip();
        this.migrationUser = Objects.requireNonNullElse(migrationUser, "").strip();
        this.migrationPassword = Objects.requireNonNullElse(migrationPassword, "");
        String mode = Objects.requireNonNullElse(migrations, "").strip().toLowerCase(Locale.ROOT);
        if (mode.isEmpty()) {
            mode = ON_START;
        }
        if (!mode.equals(ON_START) && !mode.equals(EXTERNAL)) {
            throw new IllegalStateException("CWC_DB_MIGRATIONS must be " + ON_START + " or " + EXTERNAL + ", not '"
                    + migrations + "'");
        }
        this.external = mode.equals(EXTERNAL);
        if (external && (!this.migrationUser.isEmpty() || !this.migrationPassword.isEmpty())) {
            throw new IllegalStateException("CWC_DB_MIGRATIONS=external: a separate migrate step runs the migrations, "
                    + "so this process must not have the migration role's credentials. Remove "
                    + "CWC_DB_MIGRATION_USER and CWC_DB_MIGRATION_PASSWORD from its settings.");
        }
        if (split()) {
            if (this.runtimeUser.isEmpty()) {
                throw new IllegalStateException("CWC_DB_MIGRATION_USER is set, so CWC_DB_USER must name the runtime "
                        + "role the server connects as");
            }
            if (hasCredentialParameter(this.url)) {
                throw new IllegalStateException("With CWC_DB_MIGRATION_USER set, CWC_DB_URL must not contain user or "
                        + "password parameters: they would override both roles' credentials");
            }
        }
    }

    /** Reads the settings from the environment (see {@code application.properties}). */
    public static DatabaseRoles from(Environment environment) {
        return new DatabaseRoles(environment.getProperty("spring.datasource.url", ""),
                environment.getProperty("spring.datasource.username", ""),
                environment.getProperty("cwc.db.migration-user", ""),
                environment.getProperty("cwc.db.migration-password", ""),
                environment.getProperty("cwc.db.migrations", ON_START));
    }

    /**
     * @return whether a separate migration role runs Flyway
     */
    public boolean split() {
        return !migrationUser.isEmpty() && !migrationUser.equals(runtimeUser);
    }

    /**
     * @return whether a separate migrate step runs the migrations ({@code CWC_DB_MIGRATIONS=external})
     */
    public boolean external() {
        return external;
    }

    /**
     * Flyway connects as the migration role in split mode. The runtime role's name goes to the
     * grants migration in every mode (when it is the owner itself, the migration grants
     * nothing), so that the migrate step and a server checking the schema see the same checksum.
     */
    @Override
    public void customize(FluentConfiguration configuration) {
        Map<String, String> placeholders = new HashMap<>(configuration.getPlaceholders());
        placeholders.put(RUNTIME_ROLE_PLACEHOLDER, runtimeUser);
        if (split()) {
            configuration.dataSource(url, migrationUser, migrationPassword);
            LOGGER.info("Database roles: migrations as {}, the server as {}", migrationUser, runtimeUser);
        }
        configuration.placeholders(placeholders);
    }

    /**
     * Migrates, or with {@code CWC_DB_MIGRATIONS=external} only checks that nothing is left to
     * migrate (see {@link #verify}).
     */
    @Override
    public void migrate(Flyway flyway) {
        if (external) {
            verify(flyway);
        } else {
            flyway.migrate();
        }
    }

    /**
     * Refuses to start unless the database's schema history matches this server: every
     * versioned migration it knows applied successfully and unchanged (same checksum), none
     * left out (a deleted history row shows as ignored), nothing in the history that it does
     * not know below its own latest version, and the runtime grants as this version writes
     * them. Newer migrations from a newer server are fine if they succeeded. Reads Flyway's
     * schema history table, on which the runtime role has SELECT.
     *
     * @throws IllegalStateException with every problem found
     */
    public static void verify(Flyway flyway) {
        MigrationInfoService info;
        try {
            info = flyway.info();
        } catch (FlywayException e) {
            throw new IllegalStateException("CWC_DB_MIGRATIONS=external: cannot read the database's schema history ("
                    + e.getMessage() + "). Run the migrate command first (java -jar cwc-server.jar migrate, or the "
                    + "migrate service of deploy/compose.yaml).", e);
        }
        List<String> problems = problems(info.all());
        if (!problems.isEmpty()) {
            throw new IllegalStateException("The database schema does not match this server: "
                    + String.join("; ", problems) + ". This server runs no migrations (CWC_DB_MIGRATIONS=external): "
                    + "run the migrate command of this same version first (java -jar cwc-server.jar migrate with the "
                    + "migration role's settings, or the migrate service of deploy/compose.yaml).");
        }
        MigrationInfo current = info.current();
        LOGGER.info("Database schema at version {}; migrations run separately (CWC_DB_MIGRATIONS=external)",
                current == null || current.getVersion() == null ? "(none)" : current.getVersion());
    }

    /**
     * @param migrations Flyway's view of the known and the applied migrations
     * @return what does not match, in order; the runtime grants at most once
     */
    static List<String> problems(MigrationInfo[] migrations) {
        List<String> problems = new ArrayList<>();
        boolean grantsDiffer = false;
        for (MigrationInfo migration : migrations) {
            MigrationState state = migration.getState();
            if (state.isFailed()) {
                problems.add(describe(migration) + " failed");
            } else if (migration.getVersion() == null) {
                // A repeatable migration (the runtime grants): not applied yet, or applied with a
                // different file or runtime role name than this server's.
                grantsDiffer |= state == MigrationState.PENDING || state == MigrationState.OUTDATED;
            } else if (state == MigrationState.PENDING || state == MigrationState.IGNORED
                    || state == MigrationState.DELETED || state == MigrationState.UNDONE) {
                problems.add(describe(migration) + " is not applied");
            } else if (state == MigrationState.MISSING_SUCCESS) {
                problems.add(describe(migration) + " is in the database's history but unknown to this server");
            } else if (state.isApplied() && state.isResolved() && !migration.isChecksumMatching()) {
                problems.add(describe(migration) + " was applied from a different file (checksum "
                        + migration.getAppliedChecksum() + ", this server's " + migration.getResolvedChecksum() + ")");
            }
        }
        if (grantsDiffer) {
            problems.add("the runtime grants differ from this version's (R__runtime_grants.sql, for CWC_DB_USER "
                    + "as given to migrate)");
        }
        return problems;
    }

    private static String describe(MigrationInfo migration) {
        if (migration.getVersion() == null) {
            // A repeatable migration: the runtime grants (R__runtime_grants.sql) are the only one.
            return "the runtime grants migration (" + migration.getDescription() + ")";
        }
        return "version " + migration.getVersion() + " (" + migration.getDescription() + ")";
    }

    /**
     * Warns if the role the server connects as can change or delete security log rows (it owns
     * the table, is a member of its owner, is a superuser, or has UPDATE, DELETE or TRUNCATE on
     * it): then the log's append-only triggers only stop accidents. Never fails the start.
     *
     * @return the reasons found, empty if the role is restricted as it should be
     */
    public static List<String> check(JdbcClient jdbc) {
        List<String> reasons = new ArrayList<>();
        try {
            jdbc.sql("""
                            select current_user as role,
                                   r.rolsuper as superuser,
                                   pg_has_role(current_user, c.relowner, 'USAGE') as owner,
                                   has_table_privilege(c.oid, 'UPDATE') or has_table_privilege(c.oid, 'DELETE')
                                       or has_table_privilege(c.oid, 'TRUNCATE') as can_change
                            from pg_class c, pg_roles r
                            where c.oid = to_regclass('security_log') and r.rolname = current_user""")
                    .query((rs, n) -> {
                        if (rs.getBoolean("superuser")) {
                            reasons.add("it is a superuser");
                        }
                        if (rs.getBoolean("owner")) {
                            reasons.add("it owns the security log (or is a member of its owner)");
                        }
                        if (rs.getBoolean("can_change")) {
                            reasons.add("it has UPDATE, DELETE or TRUNCATE on the security log");
                        }
                        return rs.getString("role");
                    })
                    .optional()
                    .ifPresent(role -> {
                        if (!reasons.isEmpty()) {
                            LOGGER.warn("The database role {} can change or delete security log events ({}), so the "
                                    + "log's append-only protection only stops accidents. Fine for local development; "
                                    + "in production set CWC_DB_MIGRATION_USER and CWC_DB_MIGRATION_PASSWORD to the "
                                    + "schema owner and CWC_DB_USER to a separate runtime role (README, \"Database "
                                    + "roles\").", role, String.join("; ", reasons));
                        }
                    });
        } catch (RuntimeException e) {
            LOGGER.debug("Could not check the database role's privileges", e);
        }
        return reasons;
    }

    private static boolean hasCredentialParameter(String url) {
        int query = url.indexOf('?');
        if (query < 0) {
            return false;
        }
        for (String parameter : url.substring(query + 1).split("&")) {
            String name = parameter.split("=", 2)[0].strip().toLowerCase(java.util.Locale.ROOT);
            if (name.equals("user") || name.equals("password")) {
                return true;
            }
        }
        return false;
    }
}
