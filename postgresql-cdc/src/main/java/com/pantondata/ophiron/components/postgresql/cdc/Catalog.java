// Copyright 2026 Panton Data. Licensed under the Elastic License 2.0.
package com.pantondata.ophiron.components.postgresql.cdc;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** What the database says about the server, the user and the tables: shared by a run's start and Check CDC setup. */
final class Catalog {

    /** One table of the list, as the database has it. */
    static final class TableInfo {
        boolean exists;
        /** column name → its type as format_type writes it (integer, character varying(20), numeric(10,2)...). */
        final Map<String, String> columns = new LinkedHashMap<>();
        final List<String> primaryKey = new ArrayList<>();
        /** The columns a delete or an update sends as its old row: the replica identity's. */
        final List<String> identity = new ArrayList<>();
        /** d (default: the primary key), f (full), i (an index), n (nothing). */
        char replicaIdentity = 'd';
        boolean canSelect;
    }

    private Catalog() {}

    static int versionNum(Connection c) throws SQLException {
        return Integer.parseInt(scalar(c, "SHOW server_version_num"));
    }

    /** 14.10, 16.15 (the part before any space). */
    static String versionText(Connection c) throws SQLException {
        return scalar(c, "SHOW server_version").split(" ")[0];
    }

    static String scalar(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) {
            return r.next() ? r.getString(1) : null;
        }
    }

    static String scalar(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement s = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) s.setObject(i + 1, args[i]);
            try (ResultSet r = s.executeQuery()) {
                return r.next() ? r.getString(1) : null;
            }
        }
    }

    /** The user may stream changes: REPLICATION, superuser, or (Amazon RDS) a member of rds_replication. */
    static boolean canReplicate(Connection c) throws SQLException {
        String r = scalar(c, "SELECT (rolreplication OR rolsuper OR EXISTS (SELECT 1 FROM pg_roles g WHERE g.rolname = 'rds_replication'"
                + " AND pg_has_role(current_user, g.oid, 'MEMBER')))::text FROM pg_roles WHERE rolname = current_user");
        return "true".equals(r);
    }

    static boolean canCreateOnDatabase(Connection c) throws SQLException {
        return "true".equals(scalar(c, "SELECT has_database_privilege(current_database(), 'CREATE')::text"));
    }

    static TableInfo table(Connection c, String schema, String name) throws SQLException {
        TableInfo t = new TableInfo();
        String oid = scalar(c, "SELECT c.oid::text FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace"
                + " WHERE n.nspname = ? AND c.relname = ? AND c.relkind IN ('r', 'p')", schema, name);
        if (oid == null) return t;
        t.exists = true;
        long id = Long.parseLong(oid);
        t.replicaIdentity = scalar(c, "SELECT relreplident::text FROM pg_class WHERE oid = ?", id).charAt(0);
        t.canSelect = "true".equals(scalar(c, "SELECT has_table_privilege(?::oid, 'SELECT')::text", id));
        try (PreparedStatement s = c.prepareStatement("SELECT attname, format_type(atttypid, atttypmod) FROM pg_attribute"
                + " WHERE attrelid = ? AND attnum > 0 AND NOT attisdropped ORDER BY attnum")) {
            s.setLong(1, id);
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) t.columns.put(r.getString(1), r.getString(2));
            }
        }
        t.primaryKey.addAll(indexColumns(c, id, "indisprimary"));
        switch (t.replicaIdentity) {
            case 'f': t.identity.addAll(t.columns.keySet()); break;
            case 'i': t.identity.addAll(indexColumns(c, id, "indisreplident")); break;
            case 'd': t.identity.addAll(t.primaryKey); break;
            default: break;
        }
        return t;
    }

    private static List<String> indexColumns(Connection c, long table, String flag) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement s = c.prepareStatement("SELECT a.attname FROM pg_index i JOIN pg_attribute a ON a.attrelid = i.indrelid"
                + " AND a.attnum = ANY(i.indkey) WHERE i.indrelid = ? AND i." + flag + " ORDER BY array_position(i.indkey, a.attnum)")) {
            s.setLong(1, table);
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) out.add(r.getString(1));
            }
        }
        return out;
    }

    /** The database's message when the filter is not valid SQL for the table, else null. */
    static String filterError(Connection c, CdcSettings.Table t) {
        try (Statement s = c.createStatement()) {
            s.execute("EXPLAIN SELECT 1 FROM " + t.quoted() + " WHERE (" + t.filter + ")");
            return null;
        } catch (SQLException e) {
            return e.getMessage();
        }
    }

    /**
     * Which rule of PostgreSQL's publication filters the filter breaks, or null: no subqueries, only built-in immutable
     * functions and operators, no user-defined types. The 10-to-14 setting follows the same rules.
     */
    static String filterRuleBroken(Connection c, CdcSettings.Table t) throws SQLException {
        String lower = t.filter.toLowerCase(java.util.Locale.ROOT);
        if (lower.matches("(?s).*\\bselect\\b.*")) return "it uses a subquery";
        // the functions and operators it calls: tried on the table's own types through a plan of the expression
        for (String w : Sql.words(t.filter)) {
            String f = scalar(c, "SELECT string_agg(DISTINCT p.provolatile::text || (p.oid >= 16384)::text, ',') FROM pg_proc p WHERE p.proname = ?", w);
            if (f == null) continue;
            if (!t.filter.matches("(?s).*\\b" + java.util.regex.Pattern.quote(w) + "\\s*\\(.*")) continue;
            if (f.contains("true")) return "it calls " + w + "(), a function defined in the database (only built-in functions are allowed)";
            if (!f.contains("ifalse")) return "it calls " + w + "(), whose result can change (such as now()): use a fixed value instead";
        }
        return null;
    }

    static boolean slotExists(Connection c, String slot) throws SQLException {
        return scalar(c, "SELECT 1 FROM pg_replication_slots WHERE slot_name = ?", slot) != null;
    }

    static boolean publicationExists(Connection c, String pub) throws SQLException {
        return scalar(c, "SELECT 1 FROM pg_publication WHERE pubname = ?", pub) != null;
    }

    /** The publication's comment: what the component wrote there (ophiron-cdc tables=... gen=... state=...). */
    static Map<String, String> publicationState(Connection c, String pub) throws SQLException {
        Map<String, String> out = new LinkedHashMap<>();
        String comment = scalar(c, "SELECT obj_description(oid, 'pg_publication') FROM pg_publication WHERE pubname = ?", pub);
        if (comment == null || !comment.startsWith("ophiron-cdc")) return out;
        for (String part : comment.split(" ")) {
            int eq = part.indexOf('=');
            if (eq > 0) out.put(part.substring(0, eq), part.substring(eq + 1));
        }
        return out;
    }

    /** Bytes of log the slot keeps that it has not confirmed, or -1 when there is no slot. */
    static long slotBehindBytes(Connection c, String slot) throws SQLException {
        String v = scalar(c, "SELECT pg_wal_lsn_diff(pg_current_wal_lsn(), confirmed_flush_lsn)::bigint::text FROM pg_replication_slots WHERE slot_name = ?", slot);
        return v == null ? -1 : Long.parseLong(v);
    }

    /** The process reading the slot now, or null. */
    static String slotActivePid(Connection c, String slot) throws SQLException {
        return scalar(c, "SELECT active_pid::text FROM pg_replication_slots WHERE slot_name = ? AND active", slot);
    }

    static String humanBytes(long b) {
        if (b < 1024) return b + " bytes";
        if (b < 1024 * 1024) return (b / 1024) + " kB";
        if (b < 1024L * 1024 * 1024) return String.format(java.util.Locale.ROOT, "%.1f MB", b / 1048576.0);
        return String.format(java.util.Locale.ROOT, "%.1f GB", b / 1073741824.0);
    }

    static String lsn(long v) {
        return Long.toHexString(v >>> 32).toUpperCase(java.util.Locale.ROOT) + "/" + Long.toHexString(v & 0xFFFFFFFFL).toUpperCase(java.util.Locale.ROOT);
    }
}
