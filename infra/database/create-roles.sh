#!/bin/sh
# Creates the five database roles. Used by development, by the tests and by production.
# Safe to run again: it then only sets the passwords and rights.
#
#   filesacross_migrator  changes the structure and owns everything in it
#   filesacross_app       used by the running server: owns nothing and can't skip row-level security
#   filesacross_disposal  used once a day by the command that deletes what was never signed. It can read
#                         no detail of a patient, and can delete nothing that was signed
#   filesacross_lookup    owns the few functions that find a practice. Nobody can sign in with it
#   filesacross_support   owns the few functions with which the Super Admin looks at one request. They
#                         can read the name of a patient, so they have a role of their own. Nobody can
#                         sign in with it
#
# Needs: POSTGRES_USER and POSTGRES_DB (an administrator and the database),
#        FILESACROSS_MIGRATION_DB_PASSWORD, FILESACROSS_DB_PASSWORD and
#        FILESACROSS_DISPOSAL_DB_PASSWORD.
set -eu

: "${FILESACROSS_MIGRATION_DB_PASSWORD:?is missing}"
: "${FILESACROSS_DB_PASSWORD:?is missing}"
: "${FILESACROSS_DISPOSAL_DB_PASSWORD:?is missing}"

# psql reads the passwords from the environment, so that they never appear in a list of processes.
export FILESACROSS_MIGRATION_DB_PASSWORD FILESACROSS_DB_PASSWORD FILESACROSS_DISPOSAL_DB_PASSWORD

psql --no-psqlrc --quiet --set ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" <<'SQL'
\getenv migrator_password FILESACROSS_MIGRATION_DB_PASSWORD
\getenv app_password FILESACROSS_DB_PASSWORD
\getenv disposal_password FILESACROSS_DISPOSAL_DB_PASSWORD

-- Keep the passwords below out of the server's own log.
SET log_statement = 'none';
SET log_min_error_statement = 'panic';

SELECT 'CREATE ROLE filesacross_migrator' WHERE to_regrole('filesacross_migrator') IS NULL \gexec
SELECT 'CREATE ROLE filesacross_app' WHERE to_regrole('filesacross_app') IS NULL \gexec
SELECT 'CREATE ROLE filesacross_disposal' WHERE to_regrole('filesacross_disposal') IS NULL \gexec
SELECT 'CREATE ROLE filesacross_lookup' WHERE to_regrole('filesacross_lookup') IS NULL \gexec
SELECT 'CREATE ROLE filesacross_support' WHERE to_regrole('filesacross_support') IS NULL \gexec

ALTER ROLE filesacross_migrator LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS
  PASSWORD :'migrator_password';
ALTER ROLE filesacross_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS
  PASSWORD :'app_password';
ALTER ROLE filesacross_disposal LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS
  PASSWORD :'disposal_password';
ALTER ROLE filesacross_lookup NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS
  PASSWORD NULL;
ALTER ROLE filesacross_support NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS
  PASSWORD NULL;
-- Lets a migration give them a function. Without INHERIT, what they may see stays out of reach.
GRANT filesacross_lookup TO filesacross_migrator WITH INHERIT FALSE, SET TRUE, ADMIN FALSE;
GRANT filesacross_support TO filesacross_migrator WITH INHERIT FALSE, SET TRUE, ADMIN FALSE;

REVOKE ALL ON DATABASE :"DBNAME" FROM PUBLIC;
GRANT CONNECT, CREATE ON DATABASE :"DBNAME" TO filesacross_migrator;
GRANT CONNECT ON DATABASE :"DBNAME" TO filesacross_app, filesacross_disposal;
REVOKE ALL ON SCHEMA public FROM PUBLIC;

ALTER DATABASE :"DBNAME" SET timezone TO 'UTC';
SQL
