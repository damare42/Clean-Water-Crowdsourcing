-- P4.5: desktop databases imported with import-sqlite. One row per committed import (a dry run
-- rolls its row back with everything else). The same file (by SHA-256) may appear more than
-- once only if it was imported again with --force; the command checks that under an advisory
-- lock, so the hash is deliberately not unique here.
create table imports (
    id          bigint      generated always as identity primary key,
    file_sha256 text        not null check (file_sha256 ~ '^[0-9a-f]{64}$'),
    -- The file's name without its directory, as the operator gave it.
    file_name   text        not null default '' check (length(file_name) <= 200),
    imported_at timestamptz not null,
    -- The command-line options, e.g. "--on-conflict=rename --include-admins".
    options     text        not null check (length(options) <= 200),
    forced      boolean     not null,
    -- The counts of the import report (no usernames, e-mail addresses or hashes).
    summary     jsonb       not null
);
create index imports_file_sha256 on imports (file_sha256);
