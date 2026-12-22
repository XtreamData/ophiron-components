#!/bin/sh
# Runs once, when a test server's volume is new: the user cdc, the database shop, and its tables (shop.sql).
set -e
psql -v ON_ERROR_STOP=1 -U postgres -d postgres <<'SQL'
CREATE ROLE cdc LOGIN REPLICATION PASSWORD 'cdc-test-pass';
CREATE DATABASE shop OWNER cdc;
SQL
psql -v ON_ERROR_STOP=1 -U cdc -d shop -f /cdc-sql/shop.sql
# The image lets replication connections in from inside the container only; a job reads changes over one, from the
# Job Engine: let them in from anywhere, with a password (read when the server starts after this script)
echo "host replication all all scram-sha-256" >> "$PGDATA/pg_hba.conf"
