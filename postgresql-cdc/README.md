# PostgreSQL CDC (tPostgresqlCDCInput)

**tPostgresqlCDCInput** reads the inserts, updates and deletes committed in up to 10 PostgreSQL tables and passes them
to the job as rows, **one output link per table**. A run started by a schedule reads what is new and stops once nothing
has arrived for a while (30 seconds by default). PostgreSQL's own logical replication does the capturing (the
`pgoutput` plugin and a replication slot): no triggers, no change tables, nothing installed on the database server.

Package **ophiron-postgresql-cdc**; palette **Databases > PostgreSQL**. Needs Ophiron Web Studio 0.71.0 or later (links
with their own columns, Check CDC setup) and PostgreSQL 10 or later.

## On the database, once

| What | How |
| --- | --- |
| Logical replication | `ALTER SYSTEM SET wal_level = logical;` and restart PostgreSQL (Amazon RDS: `rds.logical_replication = 1`; Azure: `wal_level` in the server parameters) |
| The job's user | `ALTER ROLE <user> REPLICATION;` (RDS: `GRANT rds_replication TO <user>;`), `SELECT` on the tables, `CREATE` on the database (for the publication) |
| Disk safety (recommended) | `ALTER SYSTEM SET max_slot_wal_keep_size = '20GB';` (PostgreSQL 13 and later): PostgreSQL drops a slot that is not read rather than fill its disk |

**Check CDC setup** in the component's settings checks all of this with the component's connection and says what to run.

The component makes the rest itself at its first run: a **publication** and a **replication slot**, both named
`cdc_<project>_<job>_<component>` (lower case, at most 63 characters), or as the setting *Slot and publication name*
says. The slot is PostgreSQL's bookmark of how far the job has read; PostgreSQL keeps its log from there on.

## Settings

**Basic**

| Setting | Values | Default |
| --- | --- | --- |
| Use an existing connection | a tPostgresqlConnection of the job: its host, port, database, user and password are used (the component opens its own connections with them) | off |
| Host, Port, Database, Username, Password, Additional JDBC Parameters | as tPostgresqlInput's | port `"5432"` |
| PostgreSQL version | **15 and later**: PostgreSQL applies the filters; **10 to 14**: the job does | 15 and later |
| Tables | 1 to 10 rows: schema, table, filter condition. Each row is one output link, named after its table | one empty row |
| Start with | Initial copy only · Initial copy, then changes · Changes only | Initial copy, then changes |
| Stop after no changes for (seconds) | 5 to 3,600 | 30 |

**Advanced**

| Setting | Values | Default |
| --- | --- | --- |
| Stop after at most (minutes) | 1 to 1,440: a run that never gets quiet stops (at the end of a transaction) | 15 |
| Stop after at most N changes | a number, or empty for no limit (at the end of a transaction) | empty |
| Slot and publication name | a Java expression; empty: `cdc_<project>_<job>_<component>` | empty |
| Rows per fetch of the initial copy | a number | 10,000 |
| Before values | adds a `before_<column>` column per table column: the value before an update or delete (needs `REPLICA IDENTITY FULL`) | off |

Every text is a Java expression, so a context variable can set it per environment. The studio checks (Problems) for an
empty table list, more than 10 tables, a table twice (also across two components of a job), *Stop after no changes for*
out of range, and *Use an existing connection* without a connection.

## Output links

Draw a link from the component to a target: the studio offers one link per table of the list that has none yet, named
after the table (`orders`, `order_lines`). In the settings, under the table list, each table shows its link and has
**Guess schema** (the table's columns from the database) and **Edit schema…**. Each link's columns are:

| Column | Type | Holds |
| --- | --- | --- |
| cdc_operation | String | `COPY` (initial copy), `INSERT`, `UPDATE` or `DELETE` |
| cdc_commit_time | Date | when the transaction committed (for COPY: when the copy started) |
| cdc_transaction | Long | PostgreSQL's transaction id: the rows of one transaction share it (empty for COPY) |
| cdc_position | String | the place of the transaction's commit in PostgreSQL's log (LSN, `0/16B3748`): increases in commit order |
| cdc_table | String | `schema.table` |
| the table's columns | as in the database | after the change; for DELETE the key columns only (every column with `REPLICA IDENTITY FULL`) |

A link's schema may leave out table columns; a column that is not in the table stops the run at its start.

- **Order.** All links run in one subjob; rows leave in commit order across tables, and a transaction is never split
  between two runs.
- **Bookmark.** The slot's bookmark moves only when the whole subjob has ended without error: the component and every
  component its rows went through. A run that fails moves nothing: the next run reads the same changes again.
- **At least once.** A run that failed after its targets wrote some rows gives those changes again. Write on the key:
  a tMap per link with two outputs, `upsert` (filter `!"DELETE".equals(row.cdc_operation)`, target *Insert or update*)
  and `delete` (filter `"DELETE".equals(row.cdc_operation)`, target *Delete*). A repeat is then harmless.

## Start options and filters

| Start with | First run | Later runs | Slot |
| --- | --- | --- | --- |
| Initial copy only | copies the matching rows | copy again (a full reload each run) | none |
| Initial copy, then changes | makes the slot, copies the rows as they were at that moment (the slot's snapshot), then reads the changes from that moment: no gap, nothing twice | read changes | yes |
| Changes only | makes the slot; reads changes from that moment | read changes | yes |

A copy that fails is started again by the next run, from a new slot.

A **filter** is the part after `WHERE`, in PostgreSQL's SQL: `posting_date >= '2022-01-01' AND region = 'SE'`. It
limits the initial copy and every change after it. A row updated **into** the filter arrives as `INSERT`, a row updated
**out of** it as `DELETE`, so a target always holds exactly the matching rows.

- What a filter may use (PostgreSQL's rules for publication filters, followed with both settings): the table's own
  columns, constants, built-in operators and immutable functions. Not: subqueries, other tables, functions defined in the
  database, and functions whose result changes (`now()`): a fixed start date, not a moving window.
- Updates and deletes must send the columns the filter uses: they do when the columns are in the primary key, or when
  the table has `REPLICA IDENTITY FULL` (`ALTER TABLE sales.orders REPLICA IDENTITY FULL;`). With **10 to 14** every
  filtered table needs `REPLICA IDENTITY FULL`.
- **15 and later**: the publication carries the filters, only matching changes are sent. **10 to 14**: every change is
  sent, and the job asks PostgreSQL whether each old and new row matches (the same SQL, so the same result).
- Changing the table list or a filter after the job has run changes the publication at the next run. Rows that match
  now but did not before were never copied: the studio says so and offers **Start again from an initial copy** (the next
  run makes a new slot and copies again).

TRUNCATE is not passed on. Changes to a table's structure (new columns) are not rows: use Guess schema again.

## Check CDC setup and the version check

**Check CDC setup…** (under the table list) connects from the studio's build service with the component's connection,
for the context chosen, and checks in order: Sign in, Version, Logical replication, Rights, Free slots, Tables, Filters,
Replica identity, Disk safety, Slot. Each line says OK, a warning or an error, and gives the statement to run. When the
version setting does not fit the server it offers **Use 10 to 14** (or **Use 15 and later**). **Create publication and
slot now** (with *Changes only*) makes both at once, so the first run reads from that moment.

Each run checks again when it starts, since another environment can mean another server: a run set to 15 and later on
a PostgreSQL 14 server stops before it reads or makes anything, with return code 1 and

    PostgreSQL CDC: the server db-prod:5432 is PostgreSQL 14.10; tPostgresqlCDCInput_1 is set to 15 and later. Set it to 10 to 14.

A newer server than the setting is fine. Missing rights, logical replication or replica identity stop a run the same
way, at its start.

## What a run reports

At its end a run writes one line to its log, and one for the Ops Center:

    PostgreSQL CDC tPostgresqlCDCInput_1: 7 changes read (shop.orders 6, shop.order_lines 1); stopped: no changes for 30 seconds; the slot was 2 kB behind at the start.
    OPHIRON-CDC {"component":"tPostgresqlCDCInput_1","server":"db:5432","database":"shop","slot":"cdc_...","behindBytes":2152,"copied":0,"inserts":4,"updates":1,"deletes":2,"tables":{...},"stopped":"no changes for 30 seconds","confirmed":"0/1724EA0"}

Global variables: `NB_LINE`, `NB_COPY`, `NB_INSERT`, `NB_UPDATE`, `NB_DELETE`, `STOP_REASON`, `SLOT_NAME`.

## The slot: plan for it

While a slot exists, PostgreSQL keeps its log from the slot's bookmark on. If the CDC job stops running (a paused
schedule, failing runs, a deleted job), the log grows until the database's disk is full, unless
`max_slot_wal_keep_size` limits it (PostgreSQL then drops the slot; the job starts again from its start option). Run the
job on a schedule, and remove the slot of a job you no longer use:

    SELECT pg_drop_replication_slot('cdc_...'); DROP PUBLICATION cdc_...;

The same job deployed in two environments that use the same database must have two slot names (a context variable in
*Slot and publication name*).

## Samples

The project **Ophiron Samples** (`tools/samples` of the studio) has a folder **09_cdc**: `cdc01_orders_to_dwh`
(upserts and deletes into warehouse tables), `cdc02_tables_to_csv` (a CSV file per table and run, with a filter),
`cdc03_tables_to_parquet` (a Parquet file per table and run) and `cdc04_make_changes`.

## Testing

- **Try it yourself:** [test-kit](test-kit) starts PostgreSQL 16 and 14 servers in Docker, set up for change data
  capture, with test tables and a script that makes changes (`./cdc-test.sh start`, `./cdc-test.sh changes`).

- `mvn package` runs the runtime's tests; those that need PostgreSQL run when `OPHIRON_CDC_TEST_SERVERS` names servers
  (`127.0.0.1:5516,127.0.0.1:5514`: each with a database `shop` owned by a user `cdc`, password `cdcpass`, REPLICATION,
  and `wal_level = logical`).
- `checks/postgresql_cdc.py` builds and runs jobs through a studio against PostgreSQL 15-or-later and 10-to-14 servers:
  every start option with and without a filter (the rows replayed equal the source), filter moves, a run failing
  half-way, the quiet stop, change and time limits, 10 tables in commit order, the version check and Check CDC setup.

## Licence

Elastic License 2.0, Copyright 2026 Panton Data ([LICENSE](LICENSE)). The PostgreSQL JDBC driver the jobs use
(42.6.0, BSD-2-Clause) is downloaded by the build service, not carried in the package.
