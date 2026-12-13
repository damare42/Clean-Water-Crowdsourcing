-- The runtime role's privileges (P4.6). A repeatable migration: Flyway runs it again whenever
-- this file or the runtimeRole placeholder changes, after the versioned migrations. Every new
-- table must be added here, with exactly the privileges the server's SQL needs.
--
-- Roles are cluster-wide, so they are not created here: the operator (or deploy/postgres-init)
-- creates the migration role, which owns the database and runs Flyway, and the runtime role,
-- which the server connects as. ${runtimeRole} is the runtime role's name, set by the server
-- (server.persistence.jdbc.DatabaseRoles) from CWC_DB_USER. When the server runs with a
-- single role (no CWC_DB_MIGRATION_USER, e.g. for local development) the runtime role is the
-- owner itself and nothing is granted; the server then logs a warning at start-up.
--
-- What the runtime role gets:
--   accounts                         SELECT, INSERT, UPDATE (deletes are soft: an UPDATE)
--   sessions                         SELECT, INSERT, UPDATE, DELETE
--   revoked_sessions                 SELECT, INSERT, UPDATE (upsert), DELETE (pruning)
--   login_failures                   SELECT, INSERT, DELETE (pruning)
--   security_log                     SELECT, INSERT only: no UPDATE, DELETE or TRUNCATE
--   source_reports, purity_reports   SELECT, INSERT
--   imports                          SELECT, INSERT
--   app_settings                     SELECT, INSERT, UPDATE, DELETE
--   security_log_retain(timestamptz) EXECUTE (the only way to delete old log events)
--   the schema                       USAGE only (no CREATE)
-- Identity columns (security_log.id, imports.id) need no grant on their sequences; advisory
-- locks need none either. flyway_schema_history is not granted at all.
do $grants$
declare
    runtime text := '${runtimeRole}';
    schema_name text := '${flyway:defaultSchema}';
begin
    if runtime = '' or runtime = current_user then
        raise notice 'Single-role mode: no grants for a separate runtime role';
        return;
    end if;
    if not exists (select 1 from pg_roles where rolname = runtime) then
        raise exception 'The runtime role "%" does not exist: create it first (see the README, "Database roles")', runtime;
    end if;

    -- Start from nothing, so that a privilege removed from this file is taken away again.
    execute format('revoke all on all tables in schema %I from %I', schema_name, runtime);
    execute format('revoke all on all sequences in schema %I from %I', schema_name, runtime);
    execute format('revoke all on all functions in schema %I from %I', schema_name, runtime);
    execute format('revoke all on schema %I from %I', schema_name, runtime);

    execute format('grant usage on schema %I to %I', schema_name, runtime);
    execute format('grant select, insert, update on %I.accounts to %I', schema_name, runtime);
    execute format('grant select, insert, update, delete on %I.sessions to %I', schema_name, runtime);
    execute format('grant select, insert, update, delete on %I.revoked_sessions to %I', schema_name, runtime);
    execute format('grant select, insert, delete on %I.login_failures to %I', schema_name, runtime);
    execute format('grant select, insert on %I.security_log to %I', schema_name, runtime);
    execute format('grant select, insert on %I.source_reports to %I', schema_name, runtime);
    execute format('grant select, insert on %I.purity_reports to %I', schema_name, runtime);
    execute format('grant select, insert on %I.imports to %I', schema_name, runtime);
    execute format('grant select, insert, update, delete on %I.app_settings to %I', schema_name, runtime);
    execute format('grant execute on function %I.security_log_retain(timestamptz) to %I', schema_name, runtime);
end
$grants$;
