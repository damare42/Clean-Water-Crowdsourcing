package server.persistence.jdbc;

import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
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
 */
public final class DatabaseRoles implements FlywayConfigurationCustomizer {

    private static final Logger LOGGER = LoggerFactory.getLogger(DatabaseRoles.class);

    /** The Flyway placeholder naming the runtime role in {@code R__runtime_grants.sql}. */
    public static final String RUNTIME_ROLE_PLACEHOLDER = "runtimeRole";

    private final String url;
    private final String runtimeUser;
    private final String migrationUser;
    private final String migrationPassword;

    /**
     * @param url               the JDBC URL ({@code spring.datasource.url})
     * @param runtimeUser       the server's role ({@code spring.datasource.username}), may be empty
     * @param migrationUser     the schema owner running Flyway, empty for single-role mode
     * @param migrationPassword its password
     */
    public DatabaseRoles(String url, String runtimeUser, String migrationUser, String migrationPassword) {
        this.url = Objects.requireNonNullElse(url, "");
        this.runtimeUser = Objects.requireNonNullElse(runtimeUser, "").strip();
        this.migrationUser = Objects.requireNonNullElse(migrationUser, "").strip();
        this.migrationPassword = Objects.requireNonNullElse(migrationPassword, "");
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
                environment.getProperty("cwc.db.migration-password", ""));
    }

    /**
     * @return whether a separate migration role runs Flyway
     */
    public boolean split() {
        return !migrationUser.isEmpty() && !migrationUser.equals(runtimeUser);
    }

    /**
     * Flyway connects as the migration role in split mode, and the runtime role's name goes to
     * the grants migration (empty in single-role mode: nothing to grant).
     */
    @Override
    public void customize(FluentConfiguration configuration) {
        Map<String, String> placeholders = new HashMap<>(configuration.getPlaceholders());
        if (split()) {
            configuration.dataSource(url, migrationUser, migrationPassword);
            placeholders.put(RUNTIME_ROLE_PLACEHOLDER, runtimeUser);
            LOGGER.info("Database roles: migrations as {}, the server as {}", migrationUser, runtimeUser);
        } else {
            placeholders.put(RUNTIME_ROLE_PLACEHOLDER, "");
        }
        configuration.placeholders(placeholders);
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
