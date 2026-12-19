# Talend Exchange components: what could come here

A review of every component in the [Talend Exchange archive](https://github.com/TalendExchange/Components) (Talend's
read-only copy of exchange.talend.com, exported in May 2023): 645 entries from 205 authors, each rated for whether it
could become a component package in this repository.

| File | What it holds |
| --- | --- |
| `talend-exchange-components.xlsx` | The review: sheet **Components** (one row per entry), **Summary** (counts by verdict and category, as formulas) and **How to read** (the verdicts and columns explained) |
| `talend-exchange-components.csv` | The Components sheet as CSV, so changes show in a diff |

Reviewed on 19 December 2026. The newest package of every entry was downloaded and opened (590 packages; the others
hold only documents or nothing). The verdicts come from each entry's readme, the package's contents and its licence
files, and, where the readme or the author names one, the licence of the author's own source repository. **None of
these components has been built or run here yet.**

## Verdicts

| Verdict | Entries | Meaning |
| --- | --- | --- |
| Use as is (package) | 24 | Open licence (Apache 2.0, MIT, BSD…) and built for Talend 7.x/8.x: package it like Samba and tJSONDoc, then run its checks |
| Use after modernizing | 13 | Open licence, but built for an old Talend and Java: update its libraries, rebuild for Java 21, test |
| Recode in Ophiron | 235 | Worth having, but the code cannot be shipped: no licence from the author, GPL, or the API it calls has changed. A new component of our own, using the old one only as a description of the behaviour, or the author's licence first |
| Already covered | 135 | Talaxie, an existing package here, or planned work already does this |
| Not useful | 152 | The service is gone, it needs a desktop or a Windows-only driver, it belongs to Talend Studio or TAC, it is a Hadoop add-on, or it is a paid closed product |
| Older copy | 82 | The archive lists the same component again; the row named in "Why this verdict" is the one rated |
| Not a component | 4 | Sample job or empty entry |

High priority: tFileExcel suite, tSQLScriptParser, tGoogleSheet, tHashRow, tRabbitMQPublisher and
tRabbitMQSubscriber (use as is); unpivot (tUnpivotRow), Elasticsearch and an Apache Tika extractor (recode in Ophiron).

## Licences

The archive has no licence of its own: under the Talend Exchange terms each contributor keeps ownership and chooses the
licence. A component without one is not used here. Packages built from components published by others keep their
authors' licences, as the existing ones do.
