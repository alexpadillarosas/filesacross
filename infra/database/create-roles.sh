#!/bin/sh
# Creates the two database roles. Used by development, by the tests and later by production.
# Safe to run again: it then only sets the passwords and rights.
#
#   filesacross_migrator  changes the structure and owns everything in it
#   filesacross_app       used by the running server: owns nothing and can't skip row-level security
#
# Needs: POSTGRES_USER and POSTGRES_DB (an administrator and the database),
#        FILESACROSS_MIGRATION_DB_PASSWORD and FILESACROSS_DB_PASSWORD.
set -eu

: "${FILESACROSS_MIGRATION_DB_PASSWORD:?is missing}"
: "${FILESACROSS_DB_PASSWORD:?is missing}"

# psql reads the passwords from the environment, so that they never appear in a list of processes.
export FILESACROSS_MIGRATION_DB_PASSWORD FILESACROSS_DB_PASSWORD

psql --no-psqlrc --quiet --set ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" <<'SQL'
\getenv migrator_password FILESACROSS_MIGRATION_DB_PASSWORD
\getenv app_password FILESACROSS_DB_PASSWORD

-- Keep the passwords below out of the server's own log.
SET log_statement = 'none';
SET log_min_error_statement = 'panic';

SELECT 'CREATE ROLE filesacross_migrator' WHERE to_regrole('filesacross_migrator') IS NULL \gexec
SELECT 'CREATE ROLE filesacross_app' WHERE to_regrole('filesacross_app') IS NULL \gexec

ALTER ROLE filesacross_migrator LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS
  PASSWORD :'migrator_password';
ALTER ROLE filesacross_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS
  PASSWORD :'app_password';

REVOKE ALL ON DATABASE :"DBNAME" FROM PUBLIC;
GRANT CONNECT, CREATE ON DATABASE :"DBNAME" TO filesacross_migrator;
GRANT CONNECT ON DATABASE :"DBNAME" TO filesacross_app;
REVOKE ALL ON SCHEMA public FROM PUBLIC;

ALTER DATABASE :"DBNAME" SET timezone TO 'UTC';
SQL
