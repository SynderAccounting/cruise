#!/bin/sh
# The quickstart's cruise-secrets service (docker/quickstart/docker-compose.yml): the database password, made before the
# database's first start, which reads it from the same volume (POSTGRES_PASSWORD_FILE). The backend reads it there too
# (scripts/quickstart-entrypoint.sh). Run as root, it leaves the file readable by root and by the database's user alone.
#
# Once made, the password stays: the database keeps the one it started with. DB_PASSWORD, when given, is the password of a
# database made from now on. A database made before this service existed was made with the old default, cruise: that is
# what the file gets for it, so the backend still opens it - set DB_PASSWORD and change it in the database to replace it.
set -eu

secrets_dir=${CRUISE_SECRETS_DIR:-/run/cruise-secrets}
pg_data=${CRUISE_PG_DATA:-/pgdata}
# The postgres image's user.
pg_uid=${CRUISE_PG_UID:-999}

mkdir -p "$secrets_dir"
chmod 755 "$secrets_dir"
file="$secrets_dir/db-password"

if [ ! -s "$file" ]; then
    if [ -n "${DB_PASSWORD:-}" ]; then
        password=$DB_PASSWORD
        echo "The database password is the DB_PASSWORD given"
    elif find "$pg_data" -maxdepth 3 -name PG_VERSION 2>/dev/null | grep -q .; then
        password=cruise
        echo "The database was made before the password was generated: it keeps the old default. Set DB_PASSWORD, and change it in the database, to replace it."
    else
        password=$(head -c 24 /dev/urandom | base64 | tr -d '\n/+=')
        echo "Made the database password and kept it in the cruise_secrets volume"
    fi
    (umask 077 && printf '%s' "$password" >"$file.tmp" && mv "$file.tmp" "$file")
fi
chown "$pg_uid" "$file"
chmod 400 "$file"
