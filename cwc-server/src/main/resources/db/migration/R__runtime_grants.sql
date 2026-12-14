-- The runtime role's privileges (P4.6). A repeatable migration: Flyway runs it again whenever
-- this file or the runtimeRole placeholder changes, after the versioned migrations. Every new
-- table must be added here, with exactly the privileges the server's SQL needs.
--
-- Roles are cluster-wide, so they are not created here: the operator (or deploy/postgres-init)
-- creates the migration role, which owns the database and runs Flyway, and the runtime role,
-- which the server connects as. ${runtimeRole} is the runtime role's name, set by the server
-- (server.persistence.jdbc.DatabaseRoles) from CWC_DB_USER. When the server runs with a
-- single role (no CWC_DB_MIGRATION_USER, e.g. for local development) the runtime role is the
-- owner itself and nothing is granted or revoked; the server then logs a warning at start-up.
--
-- A former runtime role (CWC_DB_USER changed) loses everything: any role other than the owner,
-- the new runtime role and superusers that may execute security_log_retain was given its
-- privileges here, because EXECUTE on that function is revoked from PUBLIC and granted by this
-- file only. Roles the operator granted something else (e.g. SELECT for reports) keep it.
--
-- What the runtime role gets:
--   accounts                         SELECT, INSERT, UPDATE (deletes are soft: an UPDATE)
--   sessions                         SELECT, INSERT, UPDATE, DELETE
--   revoked_sessions                 SELECT, INSERT, UPDATE (upsert), DELETE (pruning)
--   login_failures                   SELECT, INSERT, DELETE (pruning)
--   security_log                     SELECT, and INSERT on every column but id: no UPDATE,
--                                    DELETE or TRUNCATE, and no "overriding system value",
--                                    so the id always shows the real order of insertion
--   source_reports, purity_reports   SELECT, INSERT
--   imports                          SELECT, INSERT
--   app_settings                     SELECT, INSERT, UPDATE, DELETE
--   security_log_retain(timestamptz) EXECUTE (the only way to delete old log events)
--   the schema                       USAGE only (no CREATE)
--   Flyway's schema history table    SELECT, so that a server with CWC_DB_MIGRATIONS=external
--                                    can check the schema version at start-up
-- Identity columns (security_log.id, imports.id) need no grant on their sequences; advisory
-- locks need none either.
do $grants$
declare
    runtime text := '${runtimeRole}';
    schema_name text := '${flyway:defaultSchema}';
    history text := '${flyway:table}';
    former text;
    revoked text[] := '{}';
begin
    if runtime = '' or runtime = current_user then
        raise notice 'Single-role mode: no grants for a separate runtime role';
        return;
    end if;
    if not exists (select 1 from pg_roles where rolname = runtime) then
        raise exception 'The runtime role "%" does not exist: create it first (see the README, "Database roles")', runtime;
    end if;

    -- Start from nothing, for the new runtime role (so that a privilege removed from this file is
    -- taken away again) and for every former one.
    for former in
        select r.rolname
        from pg_proc p
             cross join lateral aclexplode(p.proacl) a
             join pg_roles r on r.oid = a.grantee
        where p.oid = format('%I.security_log_retain(timestamptz)', schema_name)::regprocedure
          and a.privilege_type = 'EXECUTE'
          and a.grantee <> p.proowner
          and r.rolname not in (current_user, runtime)
          and not r.rolsuper
    loop
        raise notice 'Revoking the privileges of the former runtime role "%"', former;
        revoked := revoked || former;
    end loop;
    foreach former in array revoked || runtime loop
        execute format('revoke all on all tables in schema %I from %I', schema_name, former);
        execute format('revoke all on all sequences in schema %I from %I', schema_name, former);
        execute format('revoke all on all functions in schema %I from %I', schema_name, former);
        execute format('revoke all on schema %I from %I', schema_name, former);
    end loop;

    execute format('grant usage on schema %I to %I', schema_name, runtime);
    execute format('grant select, insert, update on %I.accounts to %I', schema_name, runtime);
    execute format('grant select, insert, update, delete on %I.sessions to %I', schema_name, runtime);
    execute format('grant select, insert, update, delete on %I.revoked_sessions to %I', schema_name, runtime);
    execute format('grant select, insert, delete on %I.login_failures to %I', schema_name, runtime);
    execute format('grant select, insert (occurred_at, event_type, actor_id, actor_name, subject_id, subject_name, '
                   'ip, detail) on %I.security_log to %I', schema_name, runtime);
    execute format('grant select, insert on %I.source_reports to %I', schema_name, runtime);
    execute format('grant select, insert on %I.purity_reports to %I', schema_name, runtime);
    execute format('grant select, insert on %I.imports to %I', schema_name, runtime);
    execute format('grant select, insert, update, delete on %I.app_settings to %I', schema_name, runtime);
    execute format('grant execute on function %I.security_log_retain(timestamptz) to %I', schema_name, runtime);
    execute format('grant select on %I.%I to %I', schema_name, history, runtime);
end
$grants$;
