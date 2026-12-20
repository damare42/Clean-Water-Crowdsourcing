package server.persistence.jdbc;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Single- and split-role settings and where the migrations run (hermetic: Flyway is only
 * configured, never connected).
 */
class DatabaseRolesTest {

    private static final String URL = "jdbc:postgresql://db:5432/cwc";

    @Test
    void withoutAMigrationUserOneRoleDoesEverything() {
        DatabaseRoles roles = new DatabaseRoles(URL, "cwc", "", "");
        assertFalse(roles.split());
        FluentConfiguration configuration = Flyway.configure();
        roles.customize(configuration);
        // The grants migration sees that the runtime role is the owner itself and grants nothing.
        assertEquals("cwc", configuration.getPlaceholders().get(DatabaseRoles.RUNTIME_ROLE_PLACEHOLDER));
        assertFalse(roles.external());
        assertFalse(new DatabaseRoles(URL, "cwc", "cwc", "same").split(), "the same role twice is single-role mode");
    }

    @Test
    void withAMigrationUserFlywayConnectsAsItAndGrantsToTheRuntimeRole() {
        DatabaseRoles roles = new DatabaseRoles(URL, "cwc_app", "cwc_owner", "owner-password");
        assertTrue(roles.split());
        FluentConfiguration configuration = Flyway.configure().placeholders(java.util.Map.of("other", "kept"));
        roles.customize(configuration);
        assertEquals("cwc_app", configuration.getPlaceholders().get(DatabaseRoles.RUNTIME_ROLE_PLACEHOLDER));
        assertEquals("kept", configuration.getPlaceholders().get("other"));
        assertEquals("cwc_owner", configuration.getUser());
        assertEquals(URL, configuration.getUrl());
    }

    @Test
    void splitModeNeedsARuntimeUserAndAUrlWithoutCredentials() {
        IllegalStateException noUser = assertThrows(IllegalStateException.class,
                () -> new DatabaseRoles(URL, "", "cwc_owner", "x"));
        assertTrue(noUser.getMessage().contains("CWC_DB_USER"), noUser.getMessage());
        IllegalStateException credentials = assertThrows(IllegalStateException.class,
                () -> new DatabaseRoles(URL + "?sslmode=require&User=cwc_owner", "cwc_app", "cwc_owner", "x"));
        assertTrue(credentials.getMessage().contains("CWC_DB_URL"), credentials.getMessage());
        assertTrue(new DatabaseRoles(URL + "?sslmode=require", "cwc_app", "cwc_owner", "x").split());
    }

    @Test
    void externalMigrationsKeepTheMigrationCredentialsOutOfTheServer() {
        DatabaseRoles roles = new DatabaseRoles(URL, "cwc_app", "", "", "External");
        assertTrue(roles.external());
        assertFalse(roles.split());
        FluentConfiguration configuration = Flyway.configure();
        roles.customize(configuration);
        // The same placeholder as the migrate step's, so the grants migration's checksum matches.
        assertEquals("cwc_app", configuration.getPlaceholders().get(DatabaseRoles.RUNTIME_ROLE_PLACEHOLDER));
        assertEquals(null, configuration.getUser(), "Flyway keeps the server's own data source");

        IllegalStateException withOwner = assertThrows(IllegalStateException.class,
                () -> new DatabaseRoles(URL, "cwc_app", "cwc_owner", "owner-password", DatabaseRoles.EXTERNAL));
        assertTrue(withOwner.getMessage().contains("CWC_DB_MIGRATION_PASSWORD"), withOwner.getMessage());
        assertThrows(IllegalStateException.class,
                () -> new DatabaseRoles(URL, "cwc_app", "", "owner-password", DatabaseRoles.EXTERNAL));
        IllegalStateException unknown = assertThrows(IllegalStateException.class,
                () -> new DatabaseRoles(URL, "cwc_app", "", "", "later"));
        assertTrue(unknown.getMessage().contains("CWC_DB_MIGRATIONS"), unknown.getMessage());
        assertFalse(new DatabaseRoles(URL, "cwc_app", "cwc_owner", "x", " ").external(), "empty means on-start");
    }

    @Test
    void aFailedRuntimeGrantsMigrationIsNamedAsSuch() {
        List<String> problems = DatabaseRoles.problems(new MigrationInfo[]{
                migration("1", "baseline", MigrationState.SUCCESS),
                migration(null, "runtime grants", MigrationState.FAILED)});
        assertEquals(List.of("the runtime grants migration (runtime grants) failed"), problems);

        assertEquals(List.of("version 2 (reports) failed"), DatabaseRoles.problems(new MigrationInfo[]{
                migration("2", "reports", MigrationState.FAILED)}));
    }

    /**
     * A row of Flyway's migration info with only a version, a description and a state.
     */
    private static MigrationInfo migration(String version, String description, MigrationState state) {
        return (MigrationInfo) Proxy.newProxyInstance(MigrationInfo.class.getClassLoader(),
                new Class<?>[]{MigrationInfo.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getVersion" -> version == null ? null : MigrationVersion.fromVersion(version);
                    case "getDescription" -> description;
                    case "getState" -> state;
                    case "isChecksumMatching" -> true;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}
