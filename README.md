# Ophiron components

Ophiron's own components for [Ophiron Web Studio](https://github.com/XtreamData), each delivered as a **component
package** (`.tcp`): an administrator adds it in the Ops Center (**Components**), and its components are in every
designer's palette at once. Nothing in the studio is rebuilt, restarted or updated for a new or changed component.

| Folder | Package | Components | Latest |
| --- | --- | --- | --- |
| [parquet](parquet) | `ophiron-parquet` | Parquet Input (tFileInputParquet), Parquet Output (tFileOutputParquet): Apache Parquet files, decimals exact, on disk or on Amazon S3, Google Cloud Storage and Azure Data Lake Storage Gen2; folders and partitioned writes | 1.1.2 |
| [jsondoc](jsondoc) | `ophiron-jsondoc` | tJSONDocOpen, tJSONDocInput, tJSONDocOutput, tJSONDocSave, tJSONDocDiff and 4 more: JSON documents in a job (by Jan Lolling) | 17.1.2 |
| [postgresql-cdc](postgresql-cdc) | `ophiron-postgresql-cdc` | tPostgresqlCDCInput: the inserts, updates and deletes committed in up to 10 PostgreSQL tables (change data capture through logical replication), one output link per table; initial copy, a filter per table, PostgreSQL 10 and later | 1.0.0 |
| [samba](samba) | `ophiron-samba` | tSambaConnection, tSambaPut, tSambaGet, tSambaList, tSambaDelete, tSambaFileProperties: Windows and Samba shares (by bgunics-Talend) | 3.0.2 |

Two kinds of component live here:

- **Ophiron's own**, written with the [Talend Component Kit](https://talend.github.io/component-runtime/) (1.62.1, the
  version Talaxie Studio uses): a Maven project per component, with its tests (Parquet).
- **Components published by others** for Talaxie or Talend Studio (a `_java.xml` and templates per component), packaged
  from their source at a fixed commit, built with their own build when they have one (tJSONDoc), with Ophiron's fixes
  as patches next to them (Samba). Their authors' licences go in the packages.

Each component's folder has a README on how it is used.

## Installing a component

1. Open the component's latest release (**Releases**, tag `<component>-v<version>`, such as `parquet-v1.0.0`) and
   download its `.tcp` file.
2. In the Ops Center, **Components**, add the file. A newer version of the same package replaces the older one.

The packages were called talaxia-parquet, talaxia-jsondoc and talaxia-samba up to parquet 1.1.0, jsondoc 17.1.1 and
samba 3.0.1. A server that has one of those: remove it in **Components** first, then add the ophiron- package of the
same components. Jobs already built keep running meanwhile, and saved jobs need no change.

A package is made for the Talaxie Studio commit that Ophiron's build service uses (`talaxie-commit.txt`); a studio on
another commit refuses it. That commit changes only when Ophiron moves to a newer Talaxie base: the packages are then
made again from the same sources.

## Studio versions

Each component needs at least a studio version (some studio features, such as Read columns from file, came with a
studio release):

| Component | Needs Ophiron Web Studio |
| --- | --- |
| parquet 1.0.0, 1.0.1, 1.1.0, 1.1.1, 1.1.2 | 0.54.0 |
| postgresql-cdc 1.0.0 | 0.71.0 (outputs with their own columns per link, Check CDC setup) |
| jsondoc 17.1.0 | 0.54.1 |
| jsondoc 17.1.1 | 0.54.1 (its own palette folder from 0.54.2 to 0.64.x) |
| jsondoc 17.1.2 | 0.54.1 (its own palette folder from 0.65.0) |
| samba 3.0.0, 3.0.1, 3.0.2 | 0.53.0 (any studio with component packages and community components) |

## Making a package

Needs Java 17 or later, Maven and Python 3.

```sh
sh tools/fetch-templates.sh /tmp/talaxie          # Talaxie Studio's generic Component Kit templates, once
python3 tools/package.py parquet /tmp/talaxie dist  # runs the tests, writes dist/ophiron-parquet-<version>.tcp
```

A component's folder holds `package.json`, the package definition (see `tools/package.py`), and:

- for a Component Kit component, its Maven project: the definition gives the components' studio names (t + family +
  name, such as tFileInputParquet), their palette folder, icons and global variables (`returns`), and for an input
  that reads a file, the class that lists the file's columns (`columns`: the studio's **Read columns from file…**);
- for components published by others, the definition's `classic` section: their source and commit, which components,
  their licence file, libraries to carry (by URL and SHA-256) and the patches to apply (`tools/classic.py`);
- for Ophiron's own classic components (a `_java.xml` and templates, as PostgreSQL CDC), the same section with
  `"local": true`: the component's folder in this repository, and the build that adds its runtime jar.

## Releasing a component

1. Raise the version in the component's `pom.xml` and `package.json`.
2. Check it against a running studio of the current version: install the package and run the component's check jobs,
   for example `TALAXIA_PASSWORD=... python3 checks/parquet.py dist/talaxia-parquet-1.0.0.tcp` (see `checks/studio.py`
   for the settings; the Samba checks also need an SMB share, see `checks/samba.py`). One script per component:
   `checks/parquet.py`, `checks/samba.py`, `checks/jsondoc.py`, `checks/postgresql_cdc.py` (which also needs PostgreSQL servers). The checks write and read real files through jobs, also with errors, and read other tools' files.
3. Publish a release with the tag `<component>-v<version>`: the Release workflow runs the tests again, makes the package
   and attaches it to the release.

When a new studio version comes out, the checks of every component are run against it.

## Layout

```
parquet/                 the Parquet components: Maven project, package.json, tests (src/test)
postgresql-cdc/          PostgreSQL CDC: the component's folder (components/), its runtime (Maven project), tests
samba/                   the Samba components: package.json (their source and commit), patches/
jsondoc/                 the tJSONDoc components: package.json (their source, commit and build)
checks/                  end-to-end checks against a running studio (studio.py: the client; one script per component)
docs/talend-exchange/    review of the Talend Exchange archive's 645 components: which could become packages here
tools/package.py         makes a component's package
tools/tck.py             a Component Kit package's files, and the studio specs from the component's catalog
tools/classic.py         a package of classic components: their folders, libraries, licence, patches
tools/classic_catalog.py the studio specs of classic components, from their _java.xml
tools/tck-catalog/       the catalog of a Component Kit plugin, as the build service reads it
tools/runtime.txt        the Component Kit runtime jobs need
tools/fetch-templates.sh Talaxie Studio's generic Component Kit templates, which every package carries
talaxie-commit.txt       the Talaxie Studio commit of Ophiron's build service
```

## Licence

The components Panton Data makes (today [parquet](parquet) and [postgresql-cdc](postgresql-cdc), and those to come), the tools and the checks are under the
[Elastic License 2.0](LICENSE), Copyright 2026 Panton Data, like Ophiron itself. Each such component has its own
`LICENSE`, which its package carries (`licenses/<package id>-LICENSE`).

Components published by others stay under their authors' licences: [samba](samba) (bgunics-Talend) and
[jsondoc](jsondoc) (Jan Lolling) are under the Apache License 2.0, and their packages carry it; Ophiron's patches to
the Samba components (samba/patches) are under the Apache License 2.0 too. The packages also carry third-party
libraries (Apache Parquet, Apache Hadoop and others), each under its own licence. See [NOTICE](NOTICE).

Versions released before 2026-12-20 (parquet 1.1.1 and earlier) were published under the Apache License 2.0 and stay
under it.

## A CDC component for another database

The studio has no code for any one database's change data capture: a CDC component package (as
[postgresql-cdc](postgresql-cdc)) brings everything database-specific, so a new database (SQL Server, Oracle, MySQL)
is a new package and needs no studio release, as long as it keeps this contract (Ophiron Web Studio 0.71.0 and later):

- **Spec** (package.json, `classic`): the component in `schemaPerLink` (each output link has its own columns), and a
  `cdc` entry for it: `database` (its name in the studio's words), `connectionComponent` (for *Use an existing
  connection*), `notes` (texts under the table list, each with optional `when` settings, the first match shown),
  `filterExample`, `createLabel` (the button that makes the bookmark at once) and `bookmark` (`name`, and `remove`: the
  statement that removes it, with `{name}`, for the Ops Center).
- **Settings**: `TABLES` with the items `SCHEMA`, `TABLE`, `FILTER` and `LINK` (`SHOW_IF="false"`: the studio fills
  it with the link's name), at most 10 rows; `USE_EXISTING_CONNECTION` and `CONNECTION`; `START_WITH`
  (`COPY_ONLY`, `COPY_THEN_CHANGES`, `CHANGES_ONLY`); `IDLE_SECONDS`; `COPY_GENERATION` (hidden: a new value starts
  again from an initial copy). Anything else is the package's own.
- **Output columns**: `cdc_operation`, `cdc_commit_time`, `cdc_transaction`, `cdc_position`, `cdc_table`, then the
  table's columns (and `before_` ones, when the package offers Before values).
- **Check CDC setup**: the runtime jar names its check class in `META-INF/ophiron/cdc-check`. The class has
  `public static List<Map<String, String>> check(Map<String, Object> in, boolean create)`; the build service gives it
  `url`, `user`, `password`, `project`, `job`, `component`, `params` (every setting, evaluated for the context) and
  `tables` (the `TABLES` rows). Each line returned: `check`, `status` (`ok`, `warning`, `error`, `info`), `message`,
  `fix`, and optionally `set` (`PARAM=VALUE`) with `setLabel` (a button that changes a setting), or `create` (`true`:
  offer `createLabel`).
- **Run report**: one log line `OPHIRON-CDC {json}` per run with `component`, `server`, `database`, `slot` (the
  bookmark's name), `behindBytes`, `copied`, `inserts`, `updates`, `deletes`, `tables`, `stopped`, `confirmed`: what
  the Ops Center reads.

