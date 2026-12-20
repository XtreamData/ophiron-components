# Parquet components: changes

## 1.1.2 (2026-12-20)

- Licence: ophiron-parquet is now under the **Elastic License 2.0** (Copyright 2026 Panton Data), like Ophiron itself
  and every component Panton Data makes; it was under the Apache License 2.0. The package carries the licence
  (`licenses/ophiron-parquet-LICENSE`). The components are unchanged. Version 1.1.1 and earlier stay under the Apache
  License 2.0 they were released with.

## 1.1.1 (2026-12-19)

- Renamed to **ophiron-parquet** (was talaxia-parquet): Ophiron is Talaxia's new name. The components themselves are
  unchanged; their Java package is now com.pantondata.ophiron.components.parquet. Three defaults that said talaxia now
  say ophiron: the AWS session name of an assumed role (seen in CloudTrail), the Google project when the credentials
  name none, and the schema name inside new Parquet files (files written before read as they did).
- To update a server that has talaxia-parquet: in the Ops Center, **Components**, remove talaxia-parquet, then add
  ophiron-parquet (both carry the same components, so only one may be installed). Jobs already built keep running
  meanwhile, and saved jobs need no change.

## 1.1.0 (2026-12-05)

- **Cloud storage.** A **Location** setting: Local (the default: jobs made with 1.0.x run unchanged), **Amazon S3** (and
  S3-compatible storage at another endpoint, with path-style access), **Google Cloud Storage** and **Azure Data Lake
  Storage Gen2** (through the Blob API). Sign-in: access key, the Job Engine's default credentials or an assumed role
  (S3); a service-account key file or JSON, or default credentials (GCS); account key, SAS token, service principal or
  default credentials (Azure). Reads fetch only the parts of a file they need; writes upload in 8 MB parts, and a file
  appears only when it is complete. If the file exists works on every Location.
- **Folders.** Parquet Input reads one file or every Parquet file in a folder: file name mask, subfolders, names starting
  with _ or . skipped, `name=value` partition folders as columns (a file's own value comes first), and a **Partition
  filter** that skips other folders without listing them.
- **Partitioned writes.** Parquet Output writes one file or a folder partitioned by columns (the columns stay in the
  files too): rows per file (1,000,000), most partitions open at once (100), existing data added to, replaced per
  partition once every new file is complete, or refused; part files with names no other run makes; on an error the
  run's files are deleted.
- `NB_FILE` (files read or written); `FILE_NAME` is the folder of a partitioned write.
- The package carries the three clouds' SDKs: about 70 MB (was 27 MB). Needs Talaxia Web Studio 0.54.0, as before.

## 1.0.1 (2026-12-04)

- New icons, in the style of the other file components: a page with a blue PARQ label; Parquet Input with a purple
  arrow out of the file (read), Parquet Output with a green arrow into it (write). Nothing else changes: jobs need no
  change.

## 1.0.0 (2026-12-04)

- Parquet Input (tFileInputParquet) and Parquet Output (tFileOutputParquet): Apache Parquet files with exact decimals,
  DATE for date-only columns, INT96 and every Parquet type read, nested columns as JSON, numbered files when the file
  exists, Read columns from file. Needs Talaxia Web Studio 0.54.0.
