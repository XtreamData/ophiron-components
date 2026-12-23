# Changelog: ophiron-postgresql-cdc

## 1.0.0 (2026-12-22)

First version: **tPostgresqlCDCInput**, change data capture from PostgreSQL 10 and later through logical replication
(`pgoutput`, a publication and a replication slot per component).

- Up to 10 tables per component, one output link per table with its own columns: five CDC columns (`cdc_operation`,
  `cdc_commit_time`, `cdc_transaction`, `cdc_position`, `cdc_table`) and the table's; optional `before_` values.
- Start with: Initial copy only, Initial copy then changes (the copy reads the slot's snapshot: no gap, nothing twice),
  or Changes only.
- A filter per table, for the copy and every change; rows updated into or out of it arrive as INSERT or DELETE.
  PostgreSQL version setting: 15 and later (the publication filters) or 10 to 14 (the job filters, asking PostgreSQL).
- A run stops after N quiet seconds (30), at most M minutes (15) or K changes, always at the end of a transaction. The
  slot's bookmark moves only when the whole subjob succeeded: delivery at least once.
- Every run checks the server's version and setup before it reads or makes anything.
- Check CDC setup (with Ophiron Web Studio 0.71.0 and later): the checks of a run's start, from the studio, with the
  statements to run; Create publication and slot now.
- A report line per run (`OPHIRON-CDC {...}`) for the Ops Center.
- Describes itself to the studio (the spec's `cdc` entry, `META-INF/ophiron/cdc-check`), following the contract for
  CDC components in the repository's README: the studio holds nothing PostgreSQL-specific.
