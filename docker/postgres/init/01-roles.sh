#!/usr/bin/env bash
# Runs once, when the PostgreSQL container initialises an empty data directory
# (the official postgres image executes /docker-entrypoint-initdb.d/*).
# Used by Testcontainers now, and by docker-compose later.
#
# Creates two roles:
#   trueledger_owner: owns the database and schema and runs Flyway migrations (DDL).
#   trueledger_app:   used by the running application. Gets only the table
#                     privileges granted in Flyway migration V3 (least privilege).
#
# Passwords come from environment variables so that no secret is committed.
set -euo pipefail

: "${TRUELEDGER_OWNER_PASSWORD:?TRUELEDGER_OWNER_PASSWORD must be set}"
: "${TRUELEDGER_APP_PASSWORD:?TRUELEDGER_APP_PASSWORD must be set}"

# psql variables (:'name' = quoted literal, :"name" = quoted identifier) are used
# instead of shell interpolation, so a password containing quotes cannot break the SQL.
psql -v ON_ERROR_STOP=1 \
     --username "$POSTGRES_USER" \
     --dbname "$POSTGRES_DB" \
     -v db="$POSTGRES_DB" \
     -v owner_pw="$TRUELEDGER_OWNER_PASSWORD" \
     -v app_pw="$TRUELEDGER_APP_PASSWORD" <<'EOSQL'
CREATE ROLE trueledger_owner LOGIN PASSWORD :'owner_pw';
CREATE ROLE trueledger_app   LOGIN PASSWORD :'app_pw';

-- Making trueledger_owner the database owner also makes it the owner of the
-- "public" schema (PostgreSQL 15+: public is owned by pg_database_owner),
-- so migrations can create tables without a superuser.
ALTER DATABASE :"db" OWNER TO trueledger_owner;

-- By default every role may connect to every database. Only our roles should.
REVOKE ALL ON DATABASE :"db" FROM PUBLIC;
GRANT CONNECT ON DATABASE :"db" TO trueledger_app;
EOSQL
