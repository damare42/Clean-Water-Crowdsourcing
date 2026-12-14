-- Version 5 (P4.6): the security log's retention as a SECURITY DEFINER function.
--
-- In production the server runs as a runtime role that may only INSERT into and SELECT from
-- security_log (see R__runtime_grants.sql); this migration and every table belong to the
-- migration role, which runs Flyway. The runtime role deletes old events only through this
-- function, which runs with the rights of its owner (the migration role):
--   * the cutoff is clamped: events younger than 30 days are never deleted, whatever the
--     caller passes (a future cutoff included), so a misused runtime role cannot empty the log;
--   * search_path is pinned, and the table is named with its schema;
--   * the append-only trigger's switch (cwc.retention_job) is turned on for the delete only and
--     off again before returning (an error rolls back the whole transaction, switch included);
--   * EXECUTE is revoked from PUBLIC and granted to the runtime role only (R__runtime_grants.sql).
-- It returns how many events were deleted.
create function security_log_retain(cutoff timestamptz) returns bigint
    language plpgsql
    security definer
    set search_path = pg_catalog, pg_temp
as $$
declare
    deleted bigint;
begin
    if cutoff is null then
        raise exception 'security_log_retain: the cutoff must not be null' using errcode = 'null_value_not_allowed';
    end if;
    perform set_config('cwc.retention_job', 'on', true);
    delete from "${flyway:defaultSchema}".security_log
    where occurred_at < least(cutoff, now() - interval '30 days');
    get diagnostics deleted = row_count;
    perform set_config('cwc.retention_job', 'off', true);
    return deleted;
end;
$$;

revoke all on function security_log_retain(timestamptz) from public;

comment on function security_log_retain(timestamptz) is
    'The security log''s retention: deletes events older than the cutoff, never younger than 30 days.';
