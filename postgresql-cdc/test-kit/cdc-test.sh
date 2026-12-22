#!/bin/sh
# Test servers for tPostgresqlCDCInput: PostgreSQL 16 and 14 set up for change data capture, with test tables.
#
#   ./cdc-test.sh start [--plain]     start them (--plain: also a PostgreSQL 16 without logical replication)
#   ./cdc-test.sh info                the settings to type in the component
#   ./cdc-test.sh changes [pg16|pg14] one round of inserts, updates and deletes (default: both servers)
#   ./cdc-test.sh status  [pg16|pg14] the slots and publications, and how far behind each slot is
#   ./cdc-test.sh psql    [pg16|pg14] a psql prompt on the database shop, as cdc
#   ./cdc-test.sh reset   [pg16|pg14] the test tables as new, every slot and publication removed
#   ./cdc-test.sh stop                stop them (the data stays)
#   ./cdc-test.sh remove              stop them and delete their data
#
# Needs Docker with the compose plugin. Run it on the machine of the studio (or of a Job Engine). When the studio's
# Docker network (ophiron) is there, the servers join it, so a Job Engine in Docker reaches them by name.
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
cd "$HERE"
COMPOSE="docker compose -f $HERE/compose.yml"
PASS=cdc-test-pass

servers() {
  case "${1:-all}" in
    pg16) echo cdc-pg16 ;;
    pg14) echo cdc-pg14 ;;
    all) echo cdc-pg16 cdc-pg14 ;;
    *) echo "Which server? pg16 or pg14" >&2; exit 2 ;;
  esac
}

sql() { # sql <container> <psql arguments...>: as cdc, on shop
  c=$1; shift
  docker exec -i -e PGPASSWORD=$PASS "$c" psql -q -X -v ON_ERROR_STOP=1 -U cdc -d shop "$@"
}

host_ip() {
  ip=$(hostname -I 2>/dev/null | awk '{print $1}')
  [ -n "$ip" ] && echo "$ip" || echo "<this machine's address>"
}

info() {
  ip=$(host_ip)
  joined=no
  docker network inspect ophiron >/dev/null 2>&1 && joined=yes
  cat <<EOF

tPostgresqlCDCInput settings
  Database: "shop"   Username: "cdc"   Password: "$PASS"
  Tables (schema "sales"): customers, products, orders, order_lines, notes  (no_key: to see a Check CDC setup error)
  A filter to try on orders: posting_date >= '2022-01-01' AND region = 'SE'

                       PostgreSQL version   Host (Job Engine in Docker here)   Host (anywhere else)
  PostgreSQL 16        15 and later         "cdc-pg16", Port "5432"            "$ip", Port "${CDC_PG16_PORT:-55416}"
  PostgreSQL 14        10 to 14             "cdc-pg14", Port "5432"            "$ip", Port "${CDC_PG14_PORT:-55414}"
EOF
  if docker ps --format '{{.Names}}' | grep -qx cdc-pg16-plain; then
    echo "  PostgreSQL 16, no logical replication: \"cdc-pg16-plain\" / \"$ip\" port ${CDC_PLAIN_PORT:-55417} (Check CDC setup shows the error)"
  fi
  [ $joined = no ] && echo "
  (The studio's network ophiron is not on this machine: use the host's address and port.)"
  cat <<EOF

  Same server, two jobs: give each its own Slot and publication name (Advanced settings), or leave it empty
  (cdc_<project>_<job>_<component>).
  Try: Check CDC setup..., run the job (Initial copy, then changes), ./cdc-test.sh changes, run it again,
       ./cdc-test.sh status to see the slot move.
EOF
}

cmd=${1:-help}
[ $# -gt 0 ] && shift
case "$cmd" in
  start)
    profile=""
    [ "${1:-}" = "--plain" ] && profile="--profile plain"
    $COMPOSE $profile up -d --wait
    if docker network inspect ophiron >/dev/null 2>&1; then
      for c in cdc-pg16 cdc-pg14 $( [ -n "$profile" ] && echo cdc-pg16-plain ); do
        docker network connect ophiron "$c" 2>/dev/null || true
      done
    fi
    for c in cdc-pg16 cdc-pg14; do
      v=$(sql "$c" -At -c "SELECT current_setting('server_version') || ', wal_level ' || current_setting('wal_level')")
      echo "$c: PostgreSQL $v"
    done
    info
    ;;
  info)
    info
    ;;
  changes)
    for c in $(servers "${1:-all}"); do
      echo "== $c"
      sql "$c" -f /cdc-sql/changes.sql 2>&1 | sed 's/^psql:[^:]*:[0-9]*: NOTICE:  /  /'
    done
    ;;
  status)
    for c in $(servers "${1:-all}"); do
      echo "== $c"
      sql "$c" -P pager=off -c "SELECT slot_name, active, confirmed_flush_lsn,
               pg_size_pretty(pg_wal_lsn_diff(pg_current_wal_lsn(), confirmed_flush_lsn)) AS behind
             FROM pg_replication_slots ORDER BY slot_name" \
        -c "SELECT p.pubname, obj_description(p.oid, 'pg_publication') AS state,
               (SELECT string_agg(schemaname || '.' || tablename, ', ') FROM pg_publication_tables t WHERE t.pubname = p.pubname) AS tables
             FROM pg_publication p ORDER BY 1"
    done
    ;;
  psql)
    c=$(servers "${1:-pg16}")
    docker exec -it -e PGPASSWORD=$PASS "$c" psql -U cdc -d shop
    ;;
  reset)
    for c in $(servers "${1:-all}"); do
      echo "== $c: the test tables as new; slots and publications removed"
      sql "$c" -c "SELECT pg_drop_replication_slot(slot_name) FROM pg_replication_slots WHERE NOT active" >/dev/null
      sql "$c" -At -c "SELECT 'DROP PUBLICATION ' || quote_ident(pubname) || ';' FROM pg_publication" | sql "$c"
      sql "$c" -f /cdc-sql/shop.sql
    done
    ;;
  stop)
    $COMPOSE --profile plain stop
    ;;
  remove)
    $COMPOSE --profile plain down -v
    ;;
  *)
    sed -n '2,13p' "$0" | sed 's/^# \{0,1\}//'
    ;;
esac
