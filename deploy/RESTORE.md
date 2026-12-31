# Restoring a backup

Backups come from [`backup.sh`](backup.sh): `pg_dump` custom-format files named
`cwc-<database>-<UTC time>.dump`. A backup holds the tables, the data, the security log, the
migration history, the retention function and the runtime role's grants. It does **not** hold
the roles themselves (roles belong to the whole PostgreSQL cluster) or the passwords.

The steps below restore into an **empty** database with the same two roles. They were run as
a drill against a local PostgreSQL 16 cluster (see docs/PHASE4_PLAN.md, P4.6 notes).

The names below are the defaults of `deploy/compose.yaml`: database `cwc`, migration role
`cwc_owner`, runtime role `cwc_app`. Use yours if you changed them; the role names must be the
same as when the backup was made, because the grants in the backup name them.

Run the `docker compose` commands in the `deploy` directory, next to `compose.yaml` and your
`.env`.

## 1. Stop the server

Nothing may write while you restore:

```sh
docker compose stop server caddy    # or stop the java process
```

## 2. An empty database with the two roles

As the PostgreSQL superuser. With Docker Compose:
`docker compose exec db psql -U postgres`; otherwise
`sudo -u postgres psql`.

If the roles do not exist yet (a new server or cluster), create them first, with the
passwords the server will use. With Docker Compose they are the files in `deploy/secrets`,
which the `db` container sees under `/run/secrets`:

```sql
\set owner_password `cat /run/secrets/db_migration_password`
\set app_password `cat /run/secrets/db_password`
create role cwc_owner login password :'owner_password';
create role cwc_app login password :'app_password';
```

Without Docker, export the two passwords as `CWC_DB_MIGRATION_PASSWORD` and `CWC_DB_PASSWORD`
and use `\getenv owner_password CWC_DB_MIGRATION_PASSWORD` and
`\getenv app_password CWC_DB_PASSWORD` in place of the two `\set` lines. Either way the
passwords never appear in a command line or the shell history. Or create the roles without a
password and type them with `\password cwc_owner` and `\password cwc_app`.

Then replace the database with an empty one, owned by the migration role, that only the two
roles may connect to:

```sql
drop database if exists cwc;          -- the damaged or old database; skip on a new cluster
create database cwc owner cwc_owner;
revoke all on database cwc from public;
grant connect, temporary on database cwc to cwc_owner;
grant connect on database cwc to cwc_app;
```

To try a backup without touching the live database, create e.g. `cwc_restore_test` instead
and point a second server at it.

## 3. Restore as the migration role

`pg_restore` from PostgreSQL 16 (the same major version as the server, or newer). The password
comes from a `.pgpass` file (mode 0600) or `PGPASSFILE`, never from the command line:

```sh
pg_restore --exit-on-error --single-transaction --no-password \
  -h localhost -U cwc_owner -d cwc cwc-cwc-20260101T031700Z.dump
```

With Docker Compose, copy the file into the database container and restore there. `backups/`
belongs to root and is private (mode 0700), so the copy needs `sudo`:

```sh
sudo docker compose cp backups/cwc-cwc-20260101T031700Z.dump db:/tmp/restore.dump
docker compose exec db sh -c \
  'PGPASSWORD="$(cat /run/secrets/db_migration_password)" pg_restore --exit-on-error --single-transaction \
     -h localhost -U cwc_owner -d cwc /tmp/restore.dump; status=$?; rm -f /tmp/restore.dump; exit $status'
```

The copy in the container is removed whether `pg_restore` worked or not; the command still
fails if it failed.

`--single-transaction` makes it all or nothing. Owners and the runtime role's grants are
restored with the tables, so nothing else needs granting.

## 4. Migrate, start the server and check

```sh
docker compose up -d
```

This runs the `migrate` service first (it applies newer migrations if the backup is older than
the server, and otherwise has nothing to do), then the server. Without Docker, run
`java -jar cwc-server.jar migrate` with the migration role's settings, then the server with
`CWC_DB_MIGRATIONS=external` ([README, "Database roles"](../README.md#database-roles)).

The migrate log (`docker compose logs migrate`) must say `Database roles: migrations as
cwc_owner, the server as cwc_app` and `Migrations done: the database schema is at version …`;
the server's log `Database schema at version …; migrations run separately`, with no warning
about the database role. Then:

1. The server container is `healthy` (`docker compose ps`), and
   `curl -fsS https://<your domain>/api/v1/auth/csrf` answers with a token.
2. Sign in with the desktop app (server mode) as a known user: the reports from before the
   backup are listed.
3. Sign in as an administrator: the **Security log** page shows the events up to the backup.
4. The runtime role still cannot change the security log:
   `docker compose exec db psql -U cwc_app -d cwc -c 'delete from security_log'` (or
   `psql -h localhost -U cwc_app -d cwc ...`) must fail with
   `permission denied for table security_log`.

Sessions and anything written after the backup are gone: everyone signs in again.
