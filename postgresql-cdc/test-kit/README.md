# CDC test kit: PostgreSQL servers to try tPostgresqlCDCInput

Two PostgreSQL servers in Docker, set up for change data capture, with test tables and a script that makes changes.
Run it on the machine of the studio, or of a Job Engine. Needs Docker with the compose plugin.

| Server | PostgreSQL version setting | From a Job Engine in Docker on this machine | From anywhere else |
| --- | --- | --- | --- |
| PostgreSQL 16 | 15 and later | host `cdc-pg16`, port `5432` | this machine's address, port `55416` |
| PostgreSQL 14 | 10 to 14 | host `cdc-pg14`, port `5432` | this machine's address, port `55414` |
| PostgreSQL 16 without logical replication (`start --plain`) | (any) | host `cdc-pg16-plain`, port `5432` | port `55417` |

Each has the database `shop`, the user `cdc` (password `cdc-test-pass`, with REPLICATION) and, in the schema
`sales`: `customers` (40 rows), `products` (14), `orders` (120, REPLICA IDENTITY FULL so that filters on any column
work), `order_lines` (about 240), `notes` (large values kept apart) and `no_key` (no primary key: Check CDC setup
says what to do). The servers run with `wal_level=logical` and `max_slot_wal_keep_size=2GB`. When the studio's
Docker network `ophiron` is on the machine, the servers join it.

## Steps

```sh
cd postgresql-cdc/test-kit
./cdc-test.sh start           # the servers, and the settings to type
```

1. In the Ops Center (**Components**), add the package `ophiron-postgresql-cdc` (it needs the studio with links that
   have their own columns, 0.71.0 or the branch `postgresql-cdc`).
2. Make a job: **tPostgresqlCDCInput** (Databases > PostgreSQL) with the settings `./cdc-test.sh info` shows.
   Tables: schema `"sales"`, tables `"orders"` and `"order_lines"`; on orders try the filter
   `"posting_date >= '2022-01-01' AND region = 'SE'"`.
3. **Check CDC setup…**: everything OK except *Disk safety*. Try `no_key`, a filter with `now()`, the setting
   *15 and later* on PostgreSQL 14 (it offers *Use 10 to 14*), and `start --plain` for a server without logical
   replication.
4. Draw a link per table to a target (tLogRow, a CSV file, a database), **Guess schema** on each.
5. Run the job: the first run copies (`cdc_operation` COPY) and stops 30 seconds after the last change.
6. `./cdc-test.sh changes`: one round of inserts, updates and deletes; it prints what it did. Run the job again: it
   gives exactly those changes (an order moved into the filter as INSERT, one moved out of it as DELETE). Run it once
   more: nothing.
7. `./cdc-test.sh status`: the slot, how far behind it is, and the publication. Stop running the job, make changes:
   *behind* grows.

## Commands

| Command | Does |
| --- | --- |
| `start [--plain]` | starts the servers (and the one without logical replication) and shows `info` |
| `info` | the settings to type in the component |
| `changes [pg16\|pg14]` | one round of changes (default both servers) |
| `status [pg16\|pg14]` | slots, how far behind, publications |
| `psql [pg16\|pg14]` | a psql prompt on `shop` as `cdc` |
| `reset [pg16\|pg14]` | the test tables as new; every slot and publication not in use removed (start the job again from its start option) |
| `stop` | stops the servers; the data stays |
| `remove` | stops them and deletes their data |

The ports can be changed with `CDC_PG16_PORT`, `CDC_PG14_PORT` and `CDC_PLAIN_PORT`. These are test servers: the
passwords are fixed and public. Do not leave them reachable from outside your network.
