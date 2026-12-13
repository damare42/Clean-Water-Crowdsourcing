package server.persistence.jdbc;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import server.support.TestDatabase;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The two database roles (P4.6): the runtime role the server connects as cannot change or
 * delete security log rows by any route (UPDATE, DELETE, TRUNCATE, the retention switch,
 * dropping or disabling the triggers, altering or dropping the table, replacing the trigger
 * function, bypassing triggers, choosing the id), has exactly the table privileges the server's
 * SQL needs (and a former runtime role none), and
 * deletes old events only through {@code security_log_retain}, which only it (and the owner)
 * may call. The role tests need split-role mode ({@code CWC_TEST_DB_RUNTIME_USER}, or
 * Testcontainers); the start-up warning is checked in both modes.
 */
class DatabaseRolesIT {

    private static final String INSUFFICIENT_PRIVILEGE = "42501";

    private final JdbcClient owner = TestDatabase.jdbc();
    private final JdbcClient runtime = TestDatabase.runtimeJdbc();
    private final JdbcTemplate runtimeStatements = new JdbcTemplate(TestDatabase.runtimeDataSource());

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        owner.sql("insert into security_log (occurred_at, event_type, detail) values (:at, 'LOGIN_SUCCESS', 'old')")
                .param("at", Timestamp.from(Instant.now().minus(Duration.ofDays(400))))
                .update();
    }

    private int events() {
        return owner.sql("select count(*) from security_log").query(Integer.class).single();
    }

    /** Runs the statement as the runtime role, in a transaction of its own, and expects a refusal. */
    private void refused(String why, String... statements) {
        DataAccessException e = assertThrows(DataAccessException.class, () -> TestDatabase.runtimeTransactions()
                .executeWithoutResult(status -> {
                    for (String statement : statements) {
                        runtimeStatements.execute(statement);
                    }
                }), why);
        Throwable cause = e.getMostSpecificCause();
        assertTrue(cause instanceof SQLException sql && INSUFFICIENT_PRIVILEGE.equals(sql.getSQLState())
                        || String.valueOf(cause.getMessage()).contains("must be owner")
                        || String.valueOf(cause.getMessage()).contains("permission denied"),
                why + ": " + cause);
    }

    @Test
    void theRuntimeRoleCannotChangeOrDeleteSecurityLogRows() {
        assumeTrue(TestDatabase.split(), "split-role mode");
        refused("update", "update security_log set detail = 'changed'");
        refused("delete", "delete from security_log");
        refused("truncate", "truncate security_log");
        refused("the retention switch does not help",
                "select set_config('cwc.retention_job', 'on', true)", "delete from security_log");
        refused("disable the trigger", "alter table security_log disable trigger security_log_no_update_or_delete");
        refused("disable all triggers", "alter table security_log disable trigger all");
        refused("drop the trigger", "drop trigger security_log_no_update_or_delete on security_log");
        refused("drop the truncate trigger", "drop trigger security_log_no_truncate on security_log");
        refused("alter the table", "alter table security_log add column x int");
        refused("drop the table", "drop table security_log");
        refused("rename the table", "alter table security_log rename to old_log");
        refused("replace the trigger function", """
                create or replace function security_log_append_only() returns trigger language plpgsql
                as $$ begin return old; end; $$""");
        refused("replace the retention function", """
                create or replace function security_log_retain(cutoff timestamptz) returns bigint language sql
                as $$ select 0::bigint $$""");
        refused("create objects in the schema", "create table shadow (id int)");
        refused("bypass triggers as a replica", "set session_replication_role = replica");
        refused("choose the id (it shows the real order of insertion)", """
                insert into security_log (id, occurred_at, event_type, detail) overriding system value
                values (1, now() - interval '1 year', 'LOGIN_SUCCESS', 'back-dated')""");
        assertEquals(1, events(), "the old event is still there");

        // What it may do: append and read.
        runtime.sql("insert into security_log (event_type, detail) values ('LOGIN_SUCCESS', 'new')").update();
        assertEquals(2, runtime.sql("select count(*) from security_log").query(Integer.class).single());
    }

    @Test
    void retentionGoesThroughTheDefinerFunction() {
        assumeTrue(TestDatabase.split(), "split-role mode");
        Long deleted = TestDatabase.runtimeTransactions().execute(status -> {
            long count = runtime.sql("select security_log_retain(:cutoff)")
                    .param("cutoff", Timestamp.from(Instant.now().plus(Duration.ofDays(1))))
                    .query(Long.class).single();
            // The switch is off again inside the same transaction: still no direct delete.
            assertEquals("off", runtime.sql("select current_setting('cwc.retention_job', true)")
                    .query(String.class).single());
            return count;
        });
        assertEquals(1L, deleted, "the 400-day-old event, even with a future cutoff");
        assertEquals(0, events());
        refused("no direct delete after the function in the same transaction",
                "select security_log_retain(now())", "delete from security_log");
    }

    @Test
    void onlyTheOwnerAndTheRuntimeRoleMayCallTheRetentionFunction() {
        assumeTrue(TestDatabase.split(), "split-role mode");
        List<String> callers = owner.sql("""
                        select coalesce(nullif(a.grantee, 0)::regrole::text, 'PUBLIC')
                        from pg_proc p, aclexplode(p.proacl) a
                        where p.oid = 'security_log_retain(timestamptz)'::regprocedure
                          and a.privilege_type = 'EXECUTE'
                        order by 1""")
                .query(String.class).list();
        assertEquals(List.of(TestDatabase.ownerUser(), TestDatabase.runtimeUser()).stream().sorted().toList(),
                callers);
        assertTrue(owner.sql("""
                        select p.prosecdef and pg_get_userbyid(p.proowner) = :owner
                               and array_to_string(p.proconfig, ',') = 'search_path=pg_catalog, pg_temp'
                        from pg_proc p where p.oid = 'security_log_retain(timestamptz)'::regprocedure""")
                .param("owner", TestDatabase.ownerUser())
                .query(Boolean.class).single(), "SECURITY DEFINER, owned by the owner, search_path pinned");
    }

    @Test
    void theRuntimeRoleHasExactlyTheTablePrivilegesTheServerNeeds() {
        assumeTrue(TestDatabase.split(), "split-role mode");
        Map<String, String> granted = new TreeMap<>();
        owner.sql("""
                        select table_name, string_agg(privilege_type, ',' order by privilege_type) as privileges
                        from information_schema.role_table_grants
                        where grantee = :runtime group by table_name""")
                .param("runtime", TestDatabase.runtimeUser())
                .query((rs, n) -> granted.put(rs.getString("table_name"), rs.getString("privileges")))
                .list();
        Map<String, String> expected = new TreeMap<>(Map.of(
                "accounts", "INSERT,SELECT,UPDATE",
                "sessions", "DELETE,INSERT,SELECT,UPDATE",
                "revoked_sessions", "DELETE,INSERT,SELECT,UPDATE",
                "login_failures", "DELETE,INSERT,SELECT",
                "security_log", "SELECT",
                "source_reports", "INSERT,SELECT",
                "purity_reports", "INSERT,SELECT",
                "imports", "INSERT,SELECT",
                "app_settings", "DELETE,INSERT,SELECT,UPDATE",
                "flyway_schema_history", "SELECT"));
        assertEquals(expected, granted);
        // security_log: INSERT on every column but the identity column id.
        assertEquals(List.of("actor_id", "actor_name", "detail", "event_type", "ip", "occurred_at", "subject_id",
                        "subject_name"),
                owner.sql("""
                                select column_name from information_schema.column_privileges
                                where grantee = :runtime and table_name = 'security_log' and privilege_type = 'INSERT'
                                order by column_name""")
                        .param("runtime", TestDatabase.runtimeUser()).query(String.class).list());
        assertFalse(owner.sql("select has_schema_privilege(:runtime, current_schema(), 'CREATE')")
                .param("runtime", TestDatabase.runtimeUser()).query(Boolean.class).single(), "no CREATE");
        assertFalse(owner.sql("select has_table_privilege(:runtime, 'flyway_schema_history', 'INSERT, UPDATE, DELETE')")
                .param("runtime", TestDatabase.runtimeUser()).query(Boolean.class).single(),
                "the schema history is read-only for it");
    }

    /**
     * When CWC_DB_USER changes, the grants migration takes everything away from the former
     * runtime role, and leaves alone what the operator granted other roles. The predefined
     * roles pg_signal_backend (as a former runtime role) and pg_monitor (as a reporting role)
     * stand in for roles of their own, which the owner may not create.
     */
    @Test
    void aFormerRuntimeRoleLosesItsPrivileges() {
        assumeTrue(TestDatabase.split(), "split-role mode");
        String former = "pg_signal_backend";
        String reporting = "pg_monitor";
        try {
            owner.sql("grant select on accounts to " + reporting).update();
            migrateWithRuntimeRole(former);
            assertTrue(hasPrivilege(former, "security_log", "SELECT"), "the former role had the grants");
            assertFalse(hasPrivilege(TestDatabase.runtimeUser(), "accounts", "SELECT"),
                    "while it was the runtime role, the other one lost them");

            migrateWithRuntimeRole(TestDatabase.runtimeUser());
            for (String table : List.of("accounts", "sessions", "security_log", "app_settings",
                    "flyway_schema_history")) {
                assertFalse(hasPrivilege(former, table, "SELECT"), former + " still reads " + table);
            }
            assertFalse(owner.sql("select has_function_privilege(:role, 'security_log_retain(timestamptz)', 'EXECUTE')")
                    .param("role", former).query(Boolean.class).single());
            assertFalse(owner.sql("""
                            select exists (select 1 from information_schema.column_privileges
                                           where grantee = :role and table_name = 'security_log')""")
                    .param("role", former).query(Boolean.class).single(), "no column privileges left");
            assertTrue(hasPrivilege(TestDatabase.runtimeUser(), "security_log", "SELECT"));
            assertTrue(hasPrivilege(reporting, "accounts", "SELECT"), "the operator's own grant is kept");
        } finally {
            owner.sql("revoke all on accounts from " + reporting).update();
            migrateWithRuntimeRole(TestDatabase.runtimeUser());
        }
    }

    private boolean hasPrivilege(String role, String table, String privilege) {
        return owner.sql("select has_table_privilege(:role, :table, :privilege)")
                .param("role", role).param("table", table).param("privilege", privilege)
                .query(Boolean.class).single();
    }

    private static void migrateWithRuntimeRole(String role) {
        Flyway.configure().dataSource(TestDatabase.dataSource())
                .placeholders(Map.of(DatabaseRoles.RUNTIME_ROLE_PLACEHOLDER, role))
                .load().migrate();
    }

    @Test
    void theStartUpCheckWarnsOnlyAboutAPrivilegedRole() {
        List<String> ownerReasons = DatabaseRoles.check(owner);
        assertTrue(ownerReasons.stream().anyMatch(r -> r.contains("owns the security log")), ownerReasons::toString);
        Supplier<List<String>> runtimeReasons = () -> DatabaseRoles.check(runtime);
        if (TestDatabase.split()) {
            assertEquals(List.of(), runtimeReasons.get());
        } else {
            assertFalse(runtimeReasons.get().isEmpty(), "single-role mode: the runtime role is the owner");
        }
    }
}
