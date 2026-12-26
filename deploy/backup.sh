#!/usr/bin/env bash
# Backs up the Clean Water Crowdsourcing database with pg_dump (custom format) and keeps the
# newest CWC_BACKUP_KEEP backups. Restoring: deploy/RESTORE.md.
#
# Connection: the usual libpq variables, PGHOST, PGPORT, PGDATABASE and PGUSER (the migration
# role, which owns the schema: the runtime role cannot read everything). The password never goes
# on a command line: use a ~/.pgpass or PGPASSFILE file (mode 0600), or CWC_BACKUP_PASSWORD_FILE,
# a file holding only the password (e.g. a Docker secret), which is turned into a private
# temporary PGPASSFILE. PGPASSWORD works too, but is visible to the same user's processes.
#
# Settings:
#   CWC_BACKUP_DIR   where the backups go (default: ./backups); created owner-only
#   CWC_BACKUP_KEEP  how many backups to keep (default: 14); older ones are deleted
#
# Example (pg_dump 16 on this machine):
#   PGHOST=localhost PGDATABASE=cwc PGUSER=cwc_owner PGPASSFILE=~/.pgpass-cwc \
#     CWC_BACKUP_DIR=/var/backups/cwc deploy/backup.sh
# With Docker Compose: "docker compose run --rm backup" in deploy/ runs this script in a
# container of the db service's PostgreSQL image and writes to deploy/backups (README, "Backups").
#
# Exit codes: 0 done, 1 the backup failed (nothing is rotated then), 2 wrong settings.
set -euo pipefail
umask 077

backup_dir="${CWC_BACKUP_DIR:-./backups}"
keep="${CWC_BACKUP_KEEP:-14}"
database="${PGDATABASE:-}"

fail() {
    echo "backup.sh: $1" >&2
    exit "${2:-1}"
}

[[ -n "$database" ]] || fail "set PGDATABASE (and PGHOST, PGUSER) to the database to back up" 2
[[ "$keep" =~ ^[1-9][0-9]*$ ]] || fail "CWC_BACKUP_KEEP must be a whole number of at least 1, not '$keep'" 2
command -v pg_dump >/dev/null || fail "pg_dump is not installed (use the PostgreSQL 16 client)" 2
command -v pg_restore >/dev/null || fail "pg_restore is not installed (use the PostgreSQL 16 client)" 2

temporary_files=()
cleanup() {
    if ((${#temporary_files[@]} > 0)); then
        rm -f -- "${temporary_files[@]}"
    fi
}
trap cleanup EXIT

if [[ -n "${CWC_BACKUP_PASSWORD_FILE:-}" ]]; then
    [[ -r "$CWC_BACKUP_PASSWORD_FILE" ]] || fail "cannot read CWC_BACKUP_PASSWORD_FILE ($CWC_BACKUP_PASSWORD_FILE)" 2
    passfile="$(mktemp)"
    temporary_files+=("$passfile")
    password="$(<"$CWC_BACKUP_PASSWORD_FILE")"
    # .pgpass format: host:port:database:user:password, with ':' and '\' escaped.
    password="${password//\\/\\\\}"
    password="${password//:/\\:}"
    printf '*:*:*:*:%s\n' "$password" >"$passfile"
    unset password
    export PGPASSFILE="$passfile"
fi

mkdir -p -- "$backup_dir"
chmod 700 -- "$backup_dir"

stamp="$(date -u +%Y%m%dT%H%M%SZ)"
name="cwc-${database}-${stamp}.dump"
target="$backup_dir/$name"
partial="$target.partial"
temporary_files+=("$partial")

# --format=custom: compressed, restored selectively with pg_restore. Owners and grants are kept,
# so a restore into a database with the same two roles needs no further grants.
pg_dump --format=custom --compress=6 --no-password --file="$partial" --dbname="$database" \
    || fail "pg_dump failed; the previous backups are kept"
# A backup that pg_restore cannot list is no backup.
pg_restore --list "$partial" >/dev/null || fail "the new backup cannot be read back; the previous backups are kept"
mv -- "$partial" "$target"
size="$(wc -c <"$target")"
echo "backup.sh: wrote $target ($size bytes)"

# Rotation: the names sort by time; keep the newest $keep of this database's backups.
listing="$(find "$backup_dir" -maxdepth 1 -type f -name "cwc-${database}-*.dump" -printf '%f\n')"
sorted="$(sort <<<"$listing")"
mapfile -t backups < <(grep -v '^$' <<<"$sorted" || true)
excess=$((${#backups[@]} - keep))
for ((i = 0; i < excess; i++)); do
    rm -f -- "${backup_dir:?}/${backups[i]}"
    echo "backup.sh: deleted the old backup ${backups[i]}"
done
