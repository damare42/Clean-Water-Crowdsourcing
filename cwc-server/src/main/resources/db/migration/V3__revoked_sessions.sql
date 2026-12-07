-- Version 3: why sessions were ended by the server.
--
-- When a ban, a delete, a password change (the other sessions) or an administrator ends
-- sessions, their token hashes are kept here with the reason, so that the next request with
-- such a token gets a 401 that says why (e.g. the ban message) instead of a bare "log in".
-- Only the SHA-256 hash is stored, as in sessions. Rows are pruned after 30 days, the
-- longest a session can last anyway.
create table revoked_sessions (
    token_hash bytea       primary key check (length(token_hash) = 32),
    account_id uuid        not null,
    reason     text        not null check (reason in ('banned', 'deleted', 'password_changed', 'signed_out')),
    revoked_at timestamptz not null
);
create index revoked_sessions_account on revoked_sessions (account_id);
create index revoked_sessions_time on revoked_sessions (revoked_at);
