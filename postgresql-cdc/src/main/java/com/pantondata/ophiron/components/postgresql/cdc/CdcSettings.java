// Copyright 2026 Panton Data. Licensed under the Elastic License 2.0.
package com.pantondata.ophiron.components.postgresql.cdc;

import java.util.ArrayList;
import java.util.List;

/** The settings of one tPostgresqlCDCInput, as its templates fill them in. */
public final class CdcSettings {

    /** What the first run does. */
    public enum StartWith { COPY_ONLY, COPY_THEN_CHANGES, CHANGES_ONLY }

    /** One table of the list: one output link. */
    public static final class Table {
        final String schema;
        final String name;
        final String filter;
        /** The table's columns the link carries (its schema without the cdc_ and before_ columns). */
        final List<String> columns;
        /** False when the table's link is not connected: its changes are read and passed over. */
        final boolean linked;

        Table(String schema, String name, String filter, List<String> columns, boolean linked) {
            this.schema = schema == null || schema.isBlank() ? "public" : schema.strip();
            this.name = name == null ? "" : name.strip();
            this.filter = filter == null || filter.isBlank() ? null : filter.strip();
            this.columns = columns;
            this.linked = linked;
        }

        /** schema.table, as cdc_table shows it. */
        public String qualified() {
            return schema + "." + name;
        }

        String quoted() {
            return Sql.ident(schema) + "." + Sql.ident(name);
        }
    }

    /** A whole JDBC URL, in place of host, port, database and properties (the studio's Check CDC setup gives it). */
    String jdbcUrl;
    String host;
    String port = "5432";
    String database;
    String user;
    String password;
    String properties;
    /** "15" (15 and later) or "10" (10 to 14). */
    String version = "15";
    StartWith startWith = StartWith.COPY_THEN_CHANGES;
    int idleSeconds = 30;
    int maxMinutes = 15;
    long maxChanges;
    String slotName;
    int fetchSize = 10000;
    boolean beforeValues;
    /** Raised by the studio's Start again from an initial copy: a new value makes a new slot and copies again. */
    String copyGeneration = "";
    /** The component's name in the job (tPostgresqlCDCInput_1), for messages and the default slot name. */
    String component = "tPostgresqlCDCInput";
    String job = "job";
    String project = "";
    final List<Table> tables = new ArrayList<>();

    public CdcSettings connection(String host, String port, String database, String user, String password, String properties) {
        this.host = host;
        this.port = port == null || port.isBlank() ? "5432" : port.strip();
        this.database = database;
        this.user = user;
        this.password = password;
        this.properties = properties;
        return this;
    }

    public CdcSettings jdbcUrl(String url, String user, String password) {
        this.jdbcUrl = url;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("jdbc:postgresql://([^:/?]+)(?::(\\d+))?/([^?]*)").matcher(url);
        if (m.find()) {
            this.host = m.group(1);
            this.port = m.group(2) == null ? "5432" : m.group(2);
            this.database = m.group(3);
        }
        this.user = user;
        this.password = password;
        return this;
    }

    public CdcSettings version(String v) {
        this.version = v != null && v.startsWith("10") ? "10" : "15";
        return this;
    }

    public CdcSettings startWith(String s) {
        this.startWith = StartWith.valueOf(s);
        return this;
    }

    public CdcSettings stopAfterIdleSeconds(int s) {
        this.idleSeconds = s;
        return this;
    }

    public CdcSettings stopAfterMinutes(int m) {
        this.maxMinutes = m;
        return this;
    }

    /** null, empty or 0: no limit. */
    public CdcSettings stopAfterChanges(String n) {
        this.maxChanges = n == null || n.isBlank() ? 0 : Long.parseLong(n.strip());
        return this;
    }

    public CdcSettings slotName(String s) {
        this.slotName = s;
        return this;
    }

    public CdcSettings fetchSize(int n) {
        this.fetchSize = n;
        return this;
    }

    public CdcSettings beforeValues(boolean b) {
        this.beforeValues = b;
        return this;
    }

    public CdcSettings copyGeneration(String g) {
        this.copyGeneration = g == null ? "" : g.strip();
        return this;
    }

    public CdcSettings names(String project, String job, String component) {
        this.project = project == null ? "" : project;
        this.job = job == null ? "job" : job;
        this.component = component;
        return this;
    }

    public CdcSettings table(String schema, String name, String filter, String[] columns, boolean linked) {
        tables.add(new Table(schema, name, filter, List.of(columns), linked));
        return this;
    }

    /** host:port, for messages. */
    String server() {
        return host + ":" + port;
    }

    String url() {
        if (jdbcUrl != null && !jdbcUrl.isBlank()) return jdbcUrl;
        String u = "jdbc:postgresql://" + host + ":" + port + "/" + database;
        return properties == null || properties.isBlank() ? u : u + "?" + properties.strip();
    }

    /** The slot's and publication's name: the setting, or cdc_<project>_<job>_<component>; at most 63 characters. */
    String slot() {
        String s = slotName == null || slotName.isBlank() ? "cdc_" + (project.isBlank() ? "" : project + "_") + job + "_" + component : slotName;
        return Sql.slotName(s);
    }

    /** What decides the publication's content: the tables and their filters (and where filters run). */
    String tablesFingerprint(boolean filtersInPublication) {
        StringBuilder b = new StringBuilder();
        for (Table t : tables) b.append(t.qualified()).append('\u0001').append(t.filter == null ? "" : t.filter).append('\u0002');
        b.append(filtersInPublication ? "pub" : "job");
        return Sql.sha1(b.toString()).substring(0, 16);
    }
}
