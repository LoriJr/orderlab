#!/usr/bin/env bash
set -Eeuo pipefail

: "${NOTIFICATION_DB_PASSWORD}"

psql \
  --username "$POSTGRES_USER" \
  --dbname "$POSTGRES_DB" \
  --set=ON_ERROR_STOP=1 \
  --set=notification_password="$NOTIFICATION_DB_PASSWORD" <<'SQL'
CREATE USER notification_service
    WITH PASSWORD :'notification_password';
SQL
