# Parquet components

**Parquet Input** (tFileInputParquet) and **Parquet Output** (tFileOutputParquet) read and write Apache Parquet files,
the column file format of Spark, Snowflake exports, pandas and most data lakes, on the Job Engine's disk or on cloud
storage: **Amazon S3** (and S3-compatible storage), **Google Cloud Storage** and **Azure Data Lake Storage Gen2**. They
read one file or every Parquet file in a folder, and write one file or a folder partitioned by columns. They are
Ophiron's own components, written with the Talend Component Kit (1.62.1), in the component package **ophiron-parquet**.
In the palette under Files > Parquet.

They replace the Talaxie Parquet plugin (`talaxieParquet` 0.0.5), which could not write decimals and read them as empty
values. Needs Ophiron Web Studio 0.54.0 or later (Read columns from file…).

| Component | Does | Global variables |
| --- | --- | --- |
| tFileOutputParquet | Writes its input rows to a Parquet file, or to a partitioned folder | `NB_LINE`, `FILE_NAME` (the file, or the folder), `NB_FILE` (files written) |
| tFileInputParquet | Reads a Parquet file's rows, or those of every Parquet file in a folder, into the schema's columns | `NB_LINE`, `NB_FILE` (files read) |

The settings show only what the chosen Location, sign-in and Read or Write mode need. A job made with 1.0.x has no
Location: it is Local, and runs unchanged.

## Location

| Location | Place settings | Optional |
| --- | --- | --- |
| Local (the Job Engine's disk) | File name: the file, or the folder (a local disk or a folder mounted there) | |
| Amazon S3 | Bucket, Region, Path | **Endpoint** and **Path-style access**, for S3-compatible storage (MinIO, SeaweedFS, Ceph, Cloudflare R2, Wasabi) |
| Google Cloud Storage | Bucket, Path | Endpoint (an emulator or a private endpoint) |
| Azure Data Lake Storage Gen2 | Account, Container, Path | Endpoint (default `https://<account>.blob.core.windows.net`; Azurite, sovereign clouds) |

Every setting is a Java expression (context variables, Ctrl+Space). The Path is the file or the folder in the bucket or
container (`orders/2025/sales.parquet`, `orders/`), without a leading `/`. An empty Region is the Job Engine's default
region, else us-east-1. Azure is reached through the Blob API, which every ADLS Gen2 account also serves, so plain
storage accounts work too. Files show as `s3://bucket/...`, `gs://bucket/...` and
`abfss://container@account.dfs.core.windows.net/...` in messages and in `FILE_NAME`.

**Sign-in.** Secrets are password settings: encrypted in the job, masked in the log. Jobs share credentials through
context variables.

| Location | Sign-in | Settings |
| --- | --- | --- |
| Amazon S3 | Access key | Access key ID, Secret access key, Session token (optional) |
| Amazon S3 | Default credentials of the Job Engine | the AWS default chain: environment variables, profile, container or instance role |
| Amazon S3 | Assume a role | Role ARN, External ID (optional), Session name; assumed with the Job Engine's default credentials |
| Google Cloud Storage | Service-account key | Key file (a path on the Job Engine), or Key JSON (password setting) |
| Google Cloud Storage | Default credentials of the Job Engine | Application Default Credentials (`GOOGLE_APPLICATION_CREDENTIALS`, the metadata server) |
| Azure Data Lake Storage Gen2 | Account key, SAS token, Service principal (Tenant ID, Client ID, Client secret) | |
| Azure Data Lake Storage Gen2 | Default credentials of the Job Engine | managed identity, environment variables, Azure CLI |

On cloud storage nothing is staged on the Job Engine's disk: reads fetch only the parts of a file they need (its footer,
then the columns read), and writes upload the file in 8 MB parts as rows come in.

## Parquet Output

**Write** is *One file* (the default) or *Partitioned folder*.

**One file:**

- **If the file exists**: *Keep it, write a numbered new file* (the default): sales.parquet stays, the new file is
  sales_1.parquet, then sales_2.parquet...; *Delete it and write a new one*; or *Stop with an error*. The same on
  every Location.
- On the Job Engine's disk the file is made when the job starts, so with no rows it holds the columns only; if the job
  stops on an error, the file holds the rows written before it. On cloud storage the file appears only when it is
  complete; a job that stops on an error leaves no file (a replaced file stays as it was).
- **Create the folder if it does not exist** (Local, on by default).

**Partitioned folder:** the File name (Local) or Path is a folder.

| Setting | Default | |
| --- | --- | --- |
| Partition columns | none | Schema columns, in order: each makes a folder level, `country=SE/year=2025/`. They stay in the files too, so a file read on its own still has every column |
| Rows per file | 1,000,000 | A new part file after this many rows in one partition (0: no limit) |
| Most partitions open at once | 100 | Beyond it, the least recently used partition's file is completed; its next rows go to a new part file |
| Existing data | Add new files | *Add new files* beside the old ones, *Replace the partitions written*, or *Stop with an error* when the folder holds any file |

- Part files are named `part-<date and time>-<random>-<n>.parquet`: adding files never overwrites one.
- *Replace the partitions written* deletes the older files of the partition folders this run wrote to, only after every
  file of the run is complete. Other partitions are not touched.
- On an error, the files of the run are deleted (as far as the storage allows) and the data that was there stays.
- Folder names: the column's text; dates as `yyyy-MM-dd` (or the column's pattern when it has a time); an empty value
  as `__HIVE_DEFAULT_PARTITION__`; `/ \ = % : * ? " < > |`, `# ' { [ ] ^` and control characters as `%XX`, as Hive does.
- Rows need not be sorted by the partition columns.
- **Memory:** each open partition's file keeps up to one row group in memory (Row group size, 128 MB by default)
  before writing it out. For many partitions with many rows each, lower **Most partitions open at once** or **Row group
  size**, or give the job more memory (its JVM arguments).

Advanced settings: **Timestamp unit** (milliseconds or microseconds), **Decimals with more digits** (stop, or round
half up to the column's Precision), **Row group size**, **Page size** and **Use dictionary encoding**.

## Parquet Input

**Read** is *One file* (the default) or *Every Parquet file in a folder*.

- **File name** (Local) or **Path**: the file, or the folder. **Read columns from file…**, next to Local's File name,
  reads the file's columns (from its footer, on the server) and shows them with their Parquet type and the Ophiron type
  each becomes; tick the ones wanted, then **Add to the schema** or **Replace the schema**. The file must be in the Job
  Engine's folder (`/files`). Each read is in the studio's audit trail (*file.columns*). For cloud files, type the
  columns or read them from a local copy.
- Columns are found in the file by name (the column's *DB column* name when it has one, so a file column such as
  `Job Name` can be read into `Job_Name`); the case of the name does not matter when only one column matches.
- **Missing columns**: a schema column the file does not have stops the job (the message lists the file's columns),
  or is given an empty value.
- Advanced settings, **Nested columns**: a list, a map or a structure stops the job, or is read as JSON text into a
  String column (`["a","b"]`, `{"x":1,"y":"one"}`).

**Every Parquet file in a folder:**

- **File name mask** (default `*.parquet`; `*` any characters, `?` one) and **Include subfolders** (on by default).
  Names starting with `_` or `.` are always skipped, as Spark does (`_SUCCESS`, `_temporary/`, `.crc` files).
- Files are read in path order; each file's rows keep their order. The Missing columns rule applies to each file.
- **Partition folders as columns** (on by default): a `name=value` folder on a file's path fills the schema column of
  that name, converted to its type (dates as `yyyy-MM-dd`, or the column's pattern); `__HIVE_DEFAULT_PARTITION__` is an
  empty value. A file that holds the column itself keeps its own value.
- **Partition filter**: rows of a Column and its Values, separated by commas (`country` → `"SE,NO"`, `year` →
  `context.year`). A `name=value` folder is read only when its value is one of its row's values, and rows of different
  columns must all match. Folders that do not match are skipped without listing the files in them; a file with no folder
  for a filtered column is skipped. Empty: every folder.
- A folder with no matching file: zero rows. A folder that does not exist (on cloud storage: nothing under its Path):
  the job stops.

## Types

| Ophiron column | Written as | Read from |
| --- | --- | --- |
| String, Character | STRING | STRING, ENUM, JSON, UUID; BINARY with no type is read as UTF-8 text |
| Integer, Short, Byte | INT32 (INT16, INT8) | INT32, INT8, INT16, unsigned INT8 and INT16 |
| Long | INT64 | INT64, INT32, unsigned INT32 |
| Float, Double | FLOAT, DOUBLE | FLOAT, DOUBLE, and the other numbers |
| Boolean | BOOLEAN | BOOLEAN |
| **BigDecimal** | **DECIMAL(Length, Precision)**: stored as INT32 up to 9 digits, INT64 up to 18, else a fixed-length binary. An empty Length is 38, an empty Precision 10 | **every DECIMAL** (INT32, INT64, BINARY or fixed), exactly; unsigned INT64 |
| Date | **DATE** when the column's date pattern has no time (`"yyyy-MM-dd"`), else **TIMESTAMP** in UTC | DATE, TIMESTAMP (ms, µs, ns; UTC or local), INT96 (Hive, Impala, older Spark) |
| byte[] | BINARY | BINARY, fixed-length binary |

A date-only value stays the same day in every tool (4 December is 4 December), whatever the time zone of the job.
Read columns from file gives date-only columns the pattern `"yyyy-MM-dd"` and timestamps `"yyyy-MM-dd HH:mm:ss"`.

**Nothing is lost silently.** A value that does not fit its column stops the job with a message that names the row and
the column: a decimal with more digits than the column's Length, or more after the point than its Precision (unless
rounding is chosen); a number too big for an Integer; text read into a number column. Object, List and Document columns
cannot be written or read.

## Libraries and tests

The package carries Apache Parquet 1.15.2 and the few Hadoop classes it needs, the AWS SDK for Java 2 (S3, STS, with the
JDK's URL connection), Google Cloud Storage (its JSON API; the gRPC transport is left out) and the Azure Storage Blob and
Identity libraries (with the JDK's HTTP client): 118 files, about 70 MB. Each Job Engine downloads them once and keeps
them in its cache. Hadoop's cloud connectors (S3A, ABFS) are not used.

- Unit tests (`src/test`, run by `tools/package.py` and CI): types, foreign files, folders and partitions on disk.
- `CloudTest`: S3, GCS and ADLS against local stand-ins (moto for S3 and STS, gcp-storage-emulator, Azurite), each
  skipped when its stand-in is not running; CI starts them.
- End-to-end checks against a running studio: `checks/parquet.py`, with `PARQUET_CHECK_CLOUDS=s3,gcs,adls` for the cloud
  Locations (see the script).

Only a real account confirms what the stand-ins cannot: AWS instance and container roles, the AWS STS service and
virtual-hosted bucket addressing; Google's sign-in itself and Application Default Credentials; Azure service principals,
managed identities and ADLS Gen2 accounts with a hierarchical namespace.

## Licence

ophiron-parquet is licensed under the [Elastic License 2.0](LICENSE), Copyright 2026 Panton Data (from version 1.1.2;
1.1.1 and earlier were released under the Apache License 2.0). The libraries it carries keep their own licences.
