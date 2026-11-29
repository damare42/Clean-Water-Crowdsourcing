-- Clean Water Crowdsourcing server schema, version 1: accounts, sessions, login failures,
-- the security log and settings. PostgreSQL 16; gen_random_uuid() is built in (no extension).

-- Accounts. The id is stable: reports (V2) link to it, and a username can be registered
-- again after its account was deleted. Deletes are soft: deleted_at is set, the personal
-- fields and the password hash are cleared, and the username is free again.
create table accounts (
    id            uuid        primary key default gen_random_uuid(),
    -- The username as entered (the Java code checks the rules: at least 2 characters, no spaces).
    username      text        not null check (length(username) between 2 and 200),
    -- The lookup key: the username in lower case (Java's Locale.ROOT rules). PostgreSQL's
    -- lower() can differ outside ASCII, so the database checks it only for ASCII usernames.
    username_key  text        not null check (username ~ '[^\x01-\x7f]' or username_key = lower(username)),
    account_type  text        not null check (account_type in ('User', 'Worker', 'Manager', 'Admin')),
    -- The same PBKDF2 format as the desktop app (pbkdf2-sha256$...), so imported accounts keep
    -- their passwords. Null only for deleted accounts.
    password_hash text        check (length(password_hash) between 1 and 1000),
    first_name    text        not null default '' check (length(first_name) <= 200),
    last_name     text        not null default '' check (length(last_name) <= 200),
    email         text        not null default '' check (length(email) <= 200),
    phone         text        not null default '' check (length(phone) <= 200),
    address       text        not null default '' check (length(address) <= 200),
    banned        boolean     not null default false,
    created_at    timestamptz not null default now(),
    deleted_at    timestamptz,
    check (deleted_at is not null or password_hash is not null),
    check (deleted_at is null or (password_hash is null and first_name = '' and last_name = ''
                                  and email = '' and phone = '' and address = ''))
);
create unique index accounts_username_key_active on accounts (username_key) where deleted_at is null;
create index accounts_type_active on accounts (account_type) where deleted_at is null;

-- Sessions: only the SHA-256 hash of the 256-bit random token is stored.
create table sessions (
    id           uuid        primary key default gen_random_uuid(),
    token_hash   bytea       not null unique check (length(token_hash) = 32),
    account_id   uuid        not null references accounts (id) on delete cascade,
    client       text        not null check (client in ('web', 'desktop')),
    created_at   timestamptz not null,
    last_seen_at timestamptz not null,
    expires_at   timestamptz not null,
    ip           inet,
    user_agent   text        not null default '' check (length(user_agent) <= 256),
    check (last_seen_at >= created_at and expires_at > created_at)
);
create index sessions_account on sessions (account_id);
create index sessions_expires on sessions (expires_at);

-- Failed logins by attempted (normalized) username, for the lockout policy. Each row is also
-- in security_log; this table only keeps the last day and is pruned daily.
create table login_failures (
    username_key text        not null check (length(username_key) <= 200),
    occurred_at  timestamptz not null
);
create index login_failures_key_time on login_failures (username_key, occurred_at);
create index login_failures_time on login_failures (occurred_at);

-- The security log: append-only. Event types are the core's SecurityEventType names plus the
-- server's ServerEventType names. actor_name/subject_name are the text the event was written
-- with; actor_id/subject_id link to the account when there was one (no foreign key: the log
-- outlives accounts and must never be changed by a delete).
create table security_log (
    id           bigint      generated always as identity primary key,
    occurred_at  timestamptz not null default now(),
    event_type   text        not null check (event_type in (
                     'LOGIN_SUCCESS', 'LOGIN_FAILURE', 'LOGIN_LOCKED', 'REGISTRATION', 'ADMIN_CREATED',
                     'ACCOUNT_BANNED', 'ACCOUNT_UNBANNED', 'ACCOUNT_DELETED', 'PERMISSION_DENIED',
                     'PASSWORD_CHANGED', 'SESSION_REVOKED', 'RATE_LIMITED', 'IMPORTED')),
    actor_id     uuid,
    actor_name   text        not null default '' check (length(actor_name) <= 200),
    subject_id   uuid,
    subject_name text        not null default '' check (length(subject_name) <= 200),
    ip           inet,
    detail       text        not null default '' check (length(detail) <= 200)
);
create index security_log_type_subject_time on security_log (event_type, subject_name, occurred_at);
create index security_log_occurred on security_log (occurred_at);

-- Rows can never be updated. They can only be deleted (or the table truncated) by the
-- retention job, which runs "set local cwc.retention_job = 'on'" in its own transaction.
create function security_log_append_only() returns trigger
    language plpgsql as $$
begin
    if tg_op in ('DELETE', 'TRUNCATE') and coalesce(current_setting('cwc.retention_job', true), '') = 'on' then
        if tg_op = 'DELETE' then
            return old;
        end if;
        return null;
    end if;
    raise exception 'security_log is append-only (% refused)', tg_op
        using errcode = 'insufficient_privilege';
end;
$$;
create trigger security_log_no_update_or_delete
    before update or delete on security_log
    for each row execute function security_log_append_only();
create trigger security_log_no_truncate
    before truncate on security_log
    for each statement execute function security_log_append_only();

-- Settings of this server (key/value).
create table app_settings (
    key   text primary key check (key ~ '\S' and length(key) <= 200),
    value text not null
);
