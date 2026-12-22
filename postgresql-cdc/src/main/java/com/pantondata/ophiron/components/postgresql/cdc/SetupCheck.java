// Copyright 2026 Panton Data. Licensed under the Elastic License 2.0.
package com.pantondata.ophiron.components.postgresql.cdc;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * Check CDC setup: everything a run needs, checked in order from the studio's build service, each line OK, a warning
 * or an error with what to do. With "create", makes the publication and the slot at once (Create publication and slot
 * now), so that the first run starts reading at once.
 *
 * <p>Called with plain collections, so the build service needs no class of this package:
 * {@code check(Map.of("host", ..., "port", ..., "database", ..., "user", ..., "password", ..., "properties", ...,
 * "version", "15", "startWith", "COPY_THEN_CHANGES", "beforeValues", "false", "slot", "cdc_...", "copyGeneration", "",
 * "tables", List.of(Map.of("schema", "public", "table", "orders", "filter", "..."))), false)}.
 * Each line: check, status (ok, warning, error, info), message, fix (a statement to run, or empty), and for the
 * version line "set" (PG_VERSION=V10 or V15) and "setLabel" when the other setting fits the server.
 */
public final class SetupCheck {

    private SetupCheck() {}

    /**
     * The studio's build service calls this with: url, user, password, project, job, component, params (the
     * component's settings by name: PG_VERSION, START_WITH, BEFORE_VALUES, SLOT_NAME, COPY_GENERATION, evaluated for
     * the context) and tables (the TABLES rows: SCHEMA, TABLE, FILTER). The plain keys of the class comment (version,
     * startWith, ..., tables with schema, table, filter) are read too.
     */
    @SuppressWarnings("unchecked")
    public static List<Map<String, String>> check(Map<String, Object> in, boolean create) {
        Map<String, Object> p = in.get("params") instanceof Map ? (Map<String, Object>) in.get("params") : Map.of();
        String version = p.containsKey("PG_VERSION") ? ("V10".equals(str(p, "PG_VERSION")) ? "10" : "15") : str(in, "version");
        String start = p.containsKey("START_WITH") ? str(p, "START_WITH") : str(in, "startWith");
        String before = p.containsKey("BEFORE_VALUES") ? str(p, "BEFORE_VALUES") : str(in, "beforeValues");
        String slotName = p.containsKey("SLOT_NAME") ? str(p, "SLOT_NAME") : str(in, "slot");
        String generation = p.containsKey("COPY_GENERATION") ? str(p, "COPY_GENERATION") : str(in, "copyGeneration");
        CdcSettings s = new CdcSettings();
        if (!str(in, "url").isEmpty()) s.jdbcUrl(str(in, "url"), str(in, "user"), str(in, "password"));
        else s.connection(str(in, "host"), str(in, "port"), str(in, "database"), str(in, "user"), str(in, "password"), str(in, "properties"));
        s.names(str(in, "project"), str(in, "job").isEmpty() ? "job" : str(in, "job"), str(in, "component").isEmpty() ? "tPostgresqlCDCInput" : str(in, "component"))
                .version(version)
                .startWith(start.isEmpty() ? "COPY_THEN_CHANGES" : start)
                .beforeValues("true".equals(before))
                .slotName(slotName)
                .copyGeneration(generation);
        for (Map<String, String> t : (List<Map<String, String>>) in.getOrDefault("tables", List.of())) {
            s.table(cell(t, "SCHEMA", "schema"), cell(t, "TABLE", "table"), cell(t, "FILTER", "filter"), new String[0], true);
        }
        List<Map<String, String>> out = new ArrayList<>();
        new Run(s, out).go(create);
        return out;
    }

    private static String cell(Map<String, String> row, String name, String old) {
        String v = row.containsKey(name) ? row.get(name) : row.get(old);
        return v == null ? "" : v;
    }

    private static String str(Map<String, Object> in, String k) {
        Object v = in.get(k);
        return v == null ? "" : v.toString();
    }

    private static final class Run {
        final CdcSettings s;
        final List<Map<String, String>> out;
        final String slot;

        Run(CdcSettings s, List<Map<String, String>> out) {
            this.s = s;
            this.out = out;
            this.slot = s.slot();
        }

        /** A button on the line that sets the version setting (the studio applies set: PARAM=VALUE). */
        void use(Map<String, String> l, String value, String label) {
            l.put("set", "PG_VERSION=" + value);
            l.put("setLabel", label);
        }

        Map<String, String> line(String check, String status, String message, String fix) {
            Map<String, String> l = new LinkedHashMap<>();
            l.put("check", check);
            l.put("status", status);
            l.put("message", message);
            l.put("fix", fix == null ? "" : fix);
            out.add(l);
            return l;
        }

        void go(boolean create) {
            Connection c;
            try {
                PgCdcReader.loadDriver();
                Properties p = new Properties();
                if (!s.user.isEmpty()) p.setProperty("user", s.user);
                p.setProperty("password", s.password);
                p.setProperty("connectTimeout", "15");
                p.setProperty("ApplicationName", "Ophiron Check CDC setup");
                c = DriverManager.getConnection(s.url(), p);
            } catch (SQLException e) {
                line("Sign in", "error", e.getMessage(), null);
                return;
            }
            try (Connection con = c) {
                line("Sign in", "ok", "Signed in to " + s.server() + " as " + s.user + ".", null);
                if (!checks(con)) return;
                if (create) createNow(con);
            } catch (SQLException e) {
                line("Check", "error", e.getMessage(), null);
            }
        }

        /** False when a check stops the rest (the version, or no logical replication for a later slot check). */
        boolean checks(Connection c) throws SQLException {
            int num = Catalog.versionNum(c);
            String text = Catalog.versionText(c);
            boolean changes = s.startWith != CdcSettings.StartWith.COPY_ONLY;
            if (num < 100000) {
                line("Version", "error", "PostgreSQL 10 or later is needed for logical replication; the server is PostgreSQL " + text + ".", null);
                return false;
            }
            if (s.version.equals("15") && num < 150000) {
                use(line("Version", "error", "The server is PostgreSQL " + text + ": its publications cannot filter rows.", null), "V10", "Use 10 to 14");
                return false;
            }
            if (s.version.equals("10") && num >= 150000) {
                use(line("Version", "ok", "PostgreSQL " + text + ". 15 and later lets PostgreSQL apply the filters.", null), "V15", "Use 15 and later");
            } else {
                line("Version", "ok", "PostgreSQL " + text + ".", null);
            }
            boolean inPublication = s.version.equals("15") && num >= 150000;

            if (changes) {
                String wal = Catalog.scalar(c, "SHOW wal_level");
                if ("logical".equals(wal)) line("Logical replication", "ok", "wal_level is logical.", null);
                else line("Logical replication", "error", "wal_level is " + wal + ". Run this and restart PostgreSQL (on a managed service, set its parameter, such as rds.logical_replication):",
                        "ALTER SYSTEM SET wal_level = logical;");
            }

            List<String> rights = new ArrayList<>();
            List<String> fixes = new ArrayList<>();
            if (changes && !Catalog.canReplicate(c)) {
                rights.add("REPLICATION");
                fixes.add("ALTER ROLE " + Sql.ident(s.user) + " REPLICATION;  -- on Amazon RDS: GRANT rds_replication TO " + Sql.ident(s.user) + ";");
            }
            if (changes && !Catalog.canCreateOnDatabase(c) && !Catalog.publicationExists(c, slot)) {
                rights.add("CREATE on the database");
                fixes.add("GRANT CREATE ON DATABASE " + Sql.ident(s.database) + " TO " + Sql.ident(s.user) + ";");
            }
            List<Catalog.TableInfo> infos = new ArrayList<>();
            for (CdcSettings.Table t : s.tables) {
                Catalog.TableInfo i = t.name.isEmpty() ? new Catalog.TableInfo() : Catalog.table(c, t.schema, t.name);
                infos.add(i);
                if (i.exists && !i.canSelect) {
                    rights.add("SELECT on " + t.qualified());
                    fixes.add("GRANT SELECT ON " + t.quoted() + " TO " + Sql.ident(s.user) + ";");
                }
            }
            if (rights.isEmpty()) line("Rights", "ok", s.user + " has the rights a run needs.", null);
            else line("Rights", "error", s.user + " lacks " + String.join(", ", rights) + ".", String.join("\n", fixes));

            if (changes) {
                int used = Integer.parseInt(Catalog.scalar(c, "SELECT count(*)::text FROM pg_replication_slots"));
                int max = Integer.parseInt(Catalog.scalar(c, "SHOW max_replication_slots"));
                int senders = Integer.parseInt(Catalog.scalar(c, "SHOW max_wal_senders"));
                int active = Integer.parseInt(Catalog.scalar(c, "SELECT count(*)::text FROM pg_stat_replication"));
                boolean mine = Catalog.slotExists(c, slot);
                if (!mine && used >= max) line("Free slots", "error", used + " of " + max + " replication slots are used.", "ALTER SYSTEM SET max_replication_slots = " + (max + 10) + ";  -- then restart PostgreSQL");
                else if (active >= senders) line("Free slots", "error", active + " of " + senders + " WAL senders are busy.", "ALTER SYSTEM SET max_wal_senders = " + (senders + 10) + ";  -- then restart PostgreSQL");
                else line("Free slots", "ok", used + " of " + max + " replication slots used, " + active + " of " + senders + " WAL senders busy.", null);
            }

            List<String> missing = new ArrayList<>();
            List<String> tableFixes = new ArrayList<>();
            List<String> notes = new ArrayList<>();
            for (int i = 0; i < s.tables.size(); i++) {
                CdcSettings.Table t = s.tables.get(i);
                Catalog.TableInfo info = infos.get(i);
                if (t.name.isEmpty()) missing.add("row " + (i + 1) + " has no table name");
                else if (!info.exists) missing.add(t.qualified() + " does not exist");
                else if (changes && info.identity.isEmpty()) {
                    missing.add(t.qualified() + " has no primary key or replica identity");
                    tableFixes.add("ALTER TABLE " + t.quoted() + " REPLICA IDENTITY FULL;  -- or add a primary key");
                } else notes.add(t.qualified());
            }
            if (s.tables.isEmpty()) line("Tables", "error", "The table list is empty.", null);
            else if (missing.isEmpty()) line("Tables", "ok", String.join(", ", notes) + ".", null);
            else line("Tables", "error", String.join("; ", missing) + ".", String.join("\n", tableFixes));

            List<String> filterProblems = new ArrayList<>();
            int filters = 0;
            for (int i = 0; i < s.tables.size(); i++) {
                CdcSettings.Table t = s.tables.get(i);
                if (t.filter == null || !infos.get(i).exists) continue;
                filters++;
                String err = Catalog.filterError(c, t);
                if (err != null) {
                    filterProblems.add(t.qualified() + ": " + err);
                    continue;
                }
                String rule = Catalog.filterRuleBroken(c, t);
                if (rule != null) filterProblems.add(t.qualified() + ": " + rule);
            }
            if (filters > 0) {
                if (filterProblems.isEmpty()) line("Filters", "ok", filters + (filters == 1 ? " filter is" : " filters are") + " valid. "
                        + (inPublication ? "Applied by PostgreSQL." : "Applied by the job: every change is sent, the job keeps the matching ones."), null);
                else line("Filters", "error", String.join("; ", filterProblems), null);
            }

            if (changes) {
                List<String> need = new ArrayList<>();
                List<String> fullFixes = new ArrayList<>();
                for (int i = 0; i < s.tables.size(); i++) {
                    CdcSettings.Table t = s.tables.get(i);
                    Catalog.TableInfo info = infos.get(i);
                    if (!info.exists || info.replicaIdentity == 'f') continue;
                    String why = null;
                    if (s.beforeValues) why = "Before values";
                    else if (t.filter != null && !inPublication) why = "its filter (applied by the job)";
                    else if (t.filter != null) {
                        List<String> used = Sql.columnsUsed(t.filter, new ArrayList<>(info.columns.keySet()));
                        used.removeAll(info.identity);
                        if (!used.isEmpty()) why = "its filter uses " + String.join(", ", used);
                    }
                    if (why != null) {
                        need.add(t.qualified() + " (" + why + ")");
                        fullFixes.add("ALTER TABLE " + t.quoted() + " REPLICA IDENTITY FULL;");
                    }
                }
                if (s.beforeValues || filters > 0) {
                    if (need.isEmpty()) line("Replica identity", "ok", "Updates and deletes send the columns the run needs.", null);
                    else line("Replica identity", "error", "Updates and deletes do not send what " + String.join(", ", need) + " need.", String.join("\n", fullFixes));
                }

                if (num >= 130000) {
                    String keep = Catalog.scalar(c, "SHOW max_slot_wal_keep_size");
                    if (keep == null || keep.equals("-1")) line("Disk safety", "warning", "max_slot_wal_keep_size is not set: a slot that is not read keeps the log until the disk is full. Set a limit the disk can hold, for example:",
                            "ALTER SYSTEM SET max_slot_wal_keep_size = '20GB';  -- then SELECT pg_reload_conf();");
                    else line("Disk safety", "ok", "max_slot_wal_keep_size is " + keep + ".", null);
                } else {
                    line("Disk safety", "warning", "PostgreSQL " + text + " cannot limit what a slot keeps (max_slot_wal_keep_size came in 13): watch the slot in the Ops Center.", null);
                }

                if (Catalog.slotExists(c, slot)) {
                    long behind = Catalog.slotBehindBytes(c, slot);
                    line("Slot", "ok", "The slot " + slot + " exists, " + Catalog.humanBytes(Math.max(behind, 0)) + " behind.", null);
                } else {
                    line("Slot", "info", "The slot " + slot + " does not exist yet: the first run makes it, or Create publication and slot now.", null).put("create", "true");
                }
            }
            return true;
        }

        /** Makes the publication and the slot; the first run then reads changes from now on (and copies, if chosen). */
        void createNow(Connection c) {
            boolean errors = out.stream().anyMatch(l -> "error".equals(l.get("status")));
            if (errors) {
                line("Create", "error", "Correct the errors above first.", null);
                return;
            }
            if (s.startWith == CdcSettings.StartWith.COPY_THEN_CHANGES) {
                // the copy must read the tables at the slot's moment: that needs the run itself
                line("Create", "info", "With Initial copy, then changes, the first run makes the slot itself, so that its copy and the changes meet.", null);
                return;
            }
            CdcSettings copy = s;
            try {
                PgCdcReader r = new PgCdcReader(copy);
                r.start();
                r.finish(false);
                line("Create", "ok", "Made the publication and the slot " + slot + ". The first run reads the changes from now on.", null);
            } catch (Exception e) {
                line("Create", "error", e.getMessage(), null);
            }
            try (Statement st = c.createStatement()) {
                st.execute("SELECT 1");
            } catch (SQLException ignored) {
                // nothing
            }
        }
    }
}
