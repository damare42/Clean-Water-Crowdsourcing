#!/bin/bash
# Runs once, when the postgres container starts with an empty data volume (the image runs every
# script in /docker-entrypoint-initdb.d as the superuser). Creates the two roles of the README's
# "Database roles" and the database, owned by the migration role. The tables and grants come
# from the migrations (the migrate service).
#
# Passwords are read from Docker secrets (deploy/secrets) and handed to psql through its
# environment (\getenv), then quoted by psql (:'name'), so they never appear in a command line
# or in the logs.
set -euo pipefail

# Set by deploy/compose.yaml (and POSTGRES_USER by the image).
: "${POSTGRES_USER:?}" "${CWC_DB_NAME:?}" "${CWC_DB_MIGRATION_USER:?}" "${CWC_DB_USER:?}"

read_secret() {
    local file="${CWC_SECRETS_DIR:-/run/secrets}/$1"
    if [[ ! -f "$file" || ! -s "$file" ]]; then
        echo "10-roles.sh: the secret $1 is missing or empty (deploy/secrets/$1, README \"Run your own server\")" >&2
        exit 1
    fi
    local value
    value="$(<"$file")"
    if (( ${#value} < 16 )); then
        echo "10-roles.sh: the secret $1 is shorter than 16 characters" >&2
        exit 1
    fi
    printf '%s' "$value"
}

migration_password="$(read_secret db_migration_password)"
runtime_password="$(read_secret db_password)"

CWC_INIT_MIGRATION_PASSWORD="$migration_password" CWC_INIT_RUNTIME_PASSWORD="$runtime_password" \
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres \
    -v db_name="$CWC_DB_NAME" \
    -v migration_user="$CWC_DB_MIGRATION_USER" \
    -v runtime_user="$CWC_DB_USER" <<'SQL'
\getenv migration_password CWC_INIT_MIGRATION_PASSWORD
\getenv runtime_password CWC_INIT_RUNTIME_PASSWORD
-- Plain login roles: no superuser, no CREATEDB, no CREATEROLE, no replication.
create role :"migration_user" login password :'migration_password';
create role :"runtime_user" login password :'runtime_password';
create database :"db_name" owner :"migration_user";
-- Only the two roles may connect to the application's database.
revoke all on database :"db_name" from public;
grant connect, temporary on database :"db_name" to :"migration_user";
grant connect on database :"db_name" to :"runtime_user";
SQL

echo "10-roles.sh: created the roles $CWC_DB_MIGRATION_USER (owner) and $CWC_DB_USER (runtime) and the database $CWC_DB_NAME"
