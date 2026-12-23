// Copyright 2026 Panton Data. Licensed under the Elastic License 2.0.
package com.pantondata.ophiron.components.postgresql.cdc;

import java.nio.ByteBuffer;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;

import org.postgresql.PGConnection;
import org.postgresql.PGProperty;
import org.postgresql.replication.LogSequenceNumber;
import org.postgresql.replication.PGReplicationStream;
import org.postgresql.replication.ReplicationSlotInfo;

/**
 * One run of tPostgresqlCDCInput: checks the server, makes the publication and slot when needed, copies the tables
 * (when the start option says so), then reads the committed changes until nothing has come for a while.
 *
 * <pre>
 * reader.start();
 * while (reader.next()) { ... reader.table(), reader.operation(), reader.value("id", "Integer") ... }
 * reader.endOfRows();
 * ... the rest of the subjob ends ...
 * reader.finish(subjobSucceeded);   // moves the slot's bookmark only when true
 * </pre>
 */
public final class PgCdcReader implements AutoCloseable {

    public static final String COPY = "COPY", INSERT = "INSERT", UPDATE = "UPDATE", DELETE = "DELETE";

    private final CdcSettings s;
    private final String slot;
    private Connection sql;
    private Connection replConn;
    private PGReplicationStream stream;
    private final PgOutput decoder = new PgOutput();

    private int serverVersion;
    private String serverVersionText;
    /** The publication filters rows (setting 15 and later on a 15-or-later server); else the job does. */
    private boolean filtersInPublication;
    private final List<Catalog.TableInfo> infos = new ArrayList<>();
    private final Map<String, Integer> tableIndex = new HashMap<>();
    private final Map<Integer, PreparedStatement> filterChecks = new HashMap<>();

    // the initial copy
    private boolean copying;
    private int copyTable = -1;
    private Statement copyStatement;
    private ResultSet copyRows;
    private List<String> copyColumns;
    private Date copyTime;
    private String copyPosition;
    private boolean copyDone;
    private boolean copyMade;

    // the stream
    private boolean streaming;
    private boolean inTransaction;
    private long transactionLsn;
    private long transactionTime;
    private int transactionXid;
    private int transactionRows;
    private long lastCommitEnd;
    private long confirmable;
    private long startedMs;
    private long streamStartedMs;
    private long lastChangeMs;
    private long changes;
    private String stopReason = "";
    private long behindAtStart = -1;
    private Thread keepAlive;
    private volatile boolean finished;
    private boolean started;

    // the current row
    private int table = -1;
    private String operation;
    private Date commitTime;
    private Long transaction;
    private String position;
    private Map<String, String> values;
    private Map<String, String> before;

    // what the run read
    private final long[] perOperation = new long[4];
    private final Map<String, Long> perTable = new LinkedHashMap<>();

    public PgCdcReader(CdcSettings settings) {
        this.s = settings;
        this.slot = settings.slot();
    }

    // ------------------------------------------------------------------------------------------------- the start

    /** Everything a run needs, checked before anything is read or changed; then the publication and the slot. */
    public void start() throws CdcException {
        startedMs = System.currentTimeMillis();
        if (s.tables.isEmpty()) throw new CdcException("PostgreSQL CDC: " + s.component + " has no table in its list.");
        try {
            sql = connect(false);
        } catch (SQLException e) {
            throw new CdcException("PostgreSQL CDC: cannot sign in to " + s.server() + " as " + s.user + ": " + e.getMessage(), e);
        }
        try {
            checkVersion();
            boolean changes = s.startWith != CdcSettings.StartWith.COPY_ONLY;
            if (changes) checkReplication();
            for (int i = 0; i < s.tables.size(); i++) {
                CdcSettings.Table t = s.tables.get(i);
                Catalog.TableInfo info = checkTable(t, changes);
                infos.add(info);
                tableIndex.put(t.qualified(), i);
            }
            if (!changes) {
                copying = true;
                copyTime = new Date();
                sql.setAutoCommit(false);
                sql.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
                started = true;
                return;
            }
            prepareSlot();
            started = true;
        } catch (CdcException e) {
            close();
            throw e;
        } catch (SQLException e) {
            close();
            throw new CdcException("PostgreSQL CDC: " + s.component + " could not start on " + s.server() + ": " + e.getMessage(), e);
        }
    }

    /** The driver registers itself when its class loads: in a class loader of its own (the studio's check) too. */
    static void loadDriver() {
        try {
            Class.forName("org.postgresql.Driver");
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("The PostgreSQL JDBC driver is not among the job's libraries.", e);
        }
    }

    private Connection connect(boolean replication) throws SQLException {
        loadDriver();
        Properties p = new Properties();
        if (s.user != null) p.setProperty("user", s.user);
        if (s.password != null) p.setProperty("password", s.password);
        if (replication) {
            PGProperty.REPLICATION.set(p, "database");
            PGProperty.ASSUME_MIN_SERVER_VERSION.set(p, "10");
            PGProperty.PREFER_QUERY_MODE.set(p, "simple");
        }
        p.setProperty("ApplicationName", "Ophiron CDC " + s.component);
        return DriverManager.getConnection(s.url(), p);
    }

    private void checkVersion() throws SQLException, CdcException {
        serverVersion = Catalog.versionNum(sql);
        serverVersionText = Catalog.versionText(sql);
        if (serverVersion < 100000) {
            throw new CdcException("PostgreSQL CDC: the server " + s.server() + " is PostgreSQL " + serverVersionText
                    + "; PostgreSQL 10 or later is needed for logical replication.");
        }
        if (s.version.equals("15") && serverVersion < 150000) {
            throw new CdcException("PostgreSQL CDC: the server " + s.server() + " is PostgreSQL " + serverVersionText + "; " + s.component
                    + " is set to 15 and later. Set it to 10 to 14.");
        }
        filtersInPublication = s.version.equals("15") && serverVersion >= 150000;
    }

    private void checkReplication() throws SQLException, CdcException {
        String wal = Catalog.scalar(sql, "SHOW wal_level");
        if (!"logical".equals(wal)) {
            throw new CdcException("PostgreSQL CDC: logical replication is off on " + s.server() + " (wal_level is " + wal
                    + "). Run ALTER SYSTEM SET wal_level = logical; and restart PostgreSQL (on a managed service, its parameter such as rds.logical_replication).");
        }
        if (!Catalog.canReplicate(sql)) {
            throw new CdcException("PostgreSQL CDC: the user " + s.user + " may not read changes. Run ALTER ROLE " + Sql.ident(s.user)
                    + " REPLICATION; (on Amazon RDS: GRANT rds_replication TO " + Sql.ident(s.user) + ";).");
        }
    }

    private Catalog.TableInfo checkTable(CdcSettings.Table t, boolean changes) throws SQLException, CdcException {
        String where = "PostgreSQL CDC: the table " + t.qualified() + " (" + s.component + ")";
        if (t.name.isEmpty()) throw new CdcException("PostgreSQL CDC: a row of " + s.component + "'s table list has no table name.");
        Catalog.TableInfo info = Catalog.table(sql, t.schema, t.name);
        if (!info.exists) throw new CdcException(where + " does not exist on " + s.server() + ".");
        if (!info.canSelect) throw new CdcException(where + ": the user " + s.user + " may not read it. Run GRANT SELECT ON " + t.quoted() + " TO " + Sql.ident(s.user) + ";");
        for (String c : t.columns) {
            if (!info.columns.containsKey(c)) throw new CdcException(where + " has no column " + c + ". Correct the link's schema (Guess schema reads the table's columns).");
        }
        if (t.filter != null) {
            String err = Catalog.filterError(sql, t);
            if (err != null) throw new CdcException(where + ": its filter is not valid: " + err);
            String rule = Catalog.filterRuleBroken(sql, t);
            if (rule != null) throw new CdcException(where + ": its filter cannot be used for changes: " + rule + ".");
        }
        if (!changes) return info;
        String full = "ALTER TABLE " + t.quoted() + " REPLICA IDENTITY FULL;";
        if (info.identity.isEmpty()) {
            throw new CdcException(where + " has no primary key or replica identity, so PostgreSQL cannot send its updates and deletes. Add a primary key, or run " + full);
        }
        if (s.beforeValues && info.replicaIdentity != 'f') {
            throw new CdcException(where + ": Before values needs the whole old row. Run " + full);
        }
        if (t.filter != null && info.replicaIdentity != 'f') {
            if (!filtersInPublication) {
                throw new CdcException(where + ": with the setting 10 to 14 the job applies the filter, which needs the whole old row of every update and delete. Run " + full);
            }
            List<String> used = Sql.columnsUsed(t.filter, new ArrayList<>(info.columns.keySet()));
            used.removeAll(info.identity);
            if (!used.isEmpty()) {
                throw new CdcException(where + ": its filter uses " + String.join(", ", used) + ", which updates and deletes do not send. Run " + full);
            }
        }
        return info;
    }

    /** The publication, then the slot (in that order: a slot only sees publications made before it). */
    private void prepareSlot() throws SQLException, CdcException {
        String fingerprint = s.tablesFingerprint(filtersInPublication);
        boolean pubExists = Catalog.publicationExists(sql, slot);
        Map<String, String> state = pubExists ? Catalog.publicationState(sql, slot) : Map.of();
        boolean slotExists = Catalog.slotExists(sql, slot);
        // a slot made before its publication cannot read it: both are made again
        boolean again = slotExists && (!pubExists || !s.copyGeneration.equals(state.getOrDefault("gen", ""))
                || s.startWith == CdcSettings.StartWith.COPY_THEN_CHANGES && "copying".equals(state.get("state")));
        try (Statement st = sql.createStatement()) {
            if (!pubExists) {
                st.execute("CREATE PUBLICATION " + Sql.ident(slot) + " FOR TABLE " + publicationTables() + " WITH (publish = 'insert, update, delete')");
            } else if (!fingerprint.equals(state.get("tables"))) {
                st.execute("ALTER PUBLICATION " + Sql.ident(slot) + " SET TABLE " + publicationTables());
            }
        } catch (SQLException e) {
            throw new CdcException("PostgreSQL CDC: cannot make the publication " + slot + " on " + s.server() + ": " + e.getMessage()
                    + (e.getMessage() != null && e.getMessage().contains("permission") ? " The user needs CREATE on the database: GRANT CREATE ON DATABASE "
                    + Sql.ident(s.database) + " TO " + Sql.ident(s.user) + "; and to own the tables, or be a superuser." : ""), e);
        }
        if (again) {
            waitForSlot();
            try (PreparedStatement p = sql.prepareStatement("SELECT pg_drop_replication_slot(?)")) {
                p.setString(1, slot);
                p.execute();
            }
            slotExists = false;
        }
        if (slotExists) {
            behindAtStart = Catalog.slotBehindBytes(sql, slot);
            waitForSlot();
            copyDone = true;
            comment(fingerprint, state.getOrDefault("state", "ready"));
            replConn = connect(true);
            return;
        }
        String used = Catalog.scalar(sql, "SELECT count(*)::text FROM pg_replication_slots");
        String max = Catalog.scalar(sql, "SHOW max_replication_slots");
        if (Integer.parseInt(used) >= Integer.parseInt(max)) {
            throw new CdcException("PostgreSQL CDC: " + s.server() + " has no free replication slot (" + used + " of " + max
                    + " used). Raise max_replication_slots (and max_wal_senders), or remove slots no longer read.");
        }
        boolean copy = s.startWith == CdcSettings.StartWith.COPY_THEN_CHANGES;
        comment(fingerprint, copy ? "copying" : "ready");
        replConn = connect(true);
        ReplicationSlotInfo info = replConn.unwrap(PGConnection.class).getReplicationAPI().createReplicationSlot().logical()
                .withSlotName(slot).withOutputPlugin("pgoutput").make();
        behindAtStart = 0;
        if (copy) {
            copying = true;
            copyMade = true;
            copyTime = new Date();
            copyPosition = info.getConsistentPoint().asString();
            sql.setAutoCommit(false);
            sql.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            try (Statement st = sql.createStatement()) {
                st.execute("SET TRANSACTION SNAPSHOT " + Sql.literal(info.getSnapshotName()));
            }
        } else {
            copyDone = true;
        }
    }

    private String publicationTables() {
        List<String> parts = new ArrayList<>();
        for (CdcSettings.Table t : s.tables) {
            parts.add(t.quoted() + (filtersInPublication && t.filter != null ? " WHERE (" + t.filter + ")" : ""));
        }
        return String.join(", ", parts);
    }

    private void comment(String fingerprint, String state) throws SQLException {
        try (Statement st = sql.createStatement()) {
            st.execute("COMMENT ON PUBLICATION " + Sql.ident(slot) + " IS " + Sql.literal("ophiron-cdc tables=" + fingerprint
                    + " gen=" + s.copyGeneration.replace(' ', '_') + " state=" + state + " component=" + s.component));
        }
    }

    /** A run that has just ended may still hold the slot for a moment; another run reading it is an error. */
    private void waitForSlot() throws SQLException, CdcException {
        for (int i = 0; i < 50; i++) {
            String pid = Catalog.slotActivePid(sql, slot);
            if (pid == null) return;
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        throw new CdcException("PostgreSQL CDC: the slot " + slot + " on " + s.server() + " is being read by another process ("
                + Catalog.slotActivePid(sql, slot) + "): another run of this job, or another job with the same slot name.");
    }

    // ------------------------------------------------------------------------------------------------- the rows

    /** The next row for the job: true when there is one (table(), operation(), value() describe it). */
    public boolean next() throws Exception {
        if (finished) return false;
        if (copying) {
            if (nextCopied()) return true;
            copying = false;
            copyDone = true;
            sql.commit();
            sql.setAutoCommit(true);
            if (s.startWith == CdcSettings.StartWith.COPY_ONLY) {
                stopReason = "copied";
                return false;
            }
        }
        return nextChange();
    }

    private boolean nextCopied() throws SQLException {
        while (true) {
            if (copyRows != null && copyRows.next()) {
                Map<String, String> v = new HashMap<>();
                for (int i = 0; i < copyColumns.size(); i++) v.put(copyColumns.get(i), copyRows.getString(i + 1));
                row(copyTable, COPY, copyTime, null, copyPosition, v, null);
                return true;
            }
            if (copyRows != null) {
                copyRows.close();
                copyStatement.close();
                copyRows = null;
            }
            copyTable++;
            if (copyTable >= s.tables.size()) return false;
            CdcSettings.Table t = s.tables.get(copyTable);
            if (!t.linked) continue;
            copyColumns = t.columns.isEmpty() ? new ArrayList<>(infos.get(copyTable).columns.keySet()) : t.columns;
            StringBuilder q = new StringBuilder("SELECT ");
            for (int i = 0; i < copyColumns.size(); i++) q.append(i == 0 ? "" : ", ").append(Sql.ident(copyColumns.get(i)));
            q.append(" FROM ").append(t.quoted());
            if (t.filter != null) q.append(" WHERE (").append(t.filter).append(')');
            copyStatement = sql.createStatement();
            copyStatement.setFetchSize(s.fetchSize);
            copyRows = copyStatement.executeQuery(q.toString());
        }
    }

    private boolean nextChange() throws Exception {
        if (!streaming) {
            stream = replConn.unwrap(PGConnection.class).getReplicationAPI().replicationStream().logical()
                    .withSlotName(slot)
                    .withSlotOption("proto_version", 1)
                    .withSlotOption("publication_names", slot)
                    .withStatusInterval(10, TimeUnit.SECONDS)
                    .start();
            streaming = true;
            streamStartedMs = System.currentTimeMillis();
            lastChangeMs = streamStartedMs;
        }
        while (true) {
            ByteBuffer buf = stream.readPending();
            if (buf == null) {
                if (!inTransaction) {
                    LogSequenceNumber received = stream.getLastReceiveLSN();
                    if (received != null && received.asLong() > confirmable) confirmable = received.asLong();
                    long now = System.currentTimeMillis();
                    if (now - lastChangeMs >= s.idleSeconds * 1000L) {
                        stopReason = "no changes for " + s.idleSeconds + " seconds";
                        return false;
                    }
                    if (limitReached(now)) return false;
                }
                Thread.sleep(10);
                continue;
            }
            PgOutput.Message m = decoder.decode(buf);
            if (m == null) continue;
            switch (m.kind) {
                case 'B':
                    inTransaction = true;
                    transactionLsn = m.finalLsn;
                    transactionTime = m.commitTimeMs;
                    transactionXid = m.xid;
                    transactionRows = 0;
                    break;
                case 'C':
                    inTransaction = false;
                    lastCommitEnd = m.endLsn;
                    if (m.endLsn > confirmable) confirmable = m.endLsn;
                    if (transactionRows > 0) {
                        changes += transactionRows;
                        lastChangeMs = System.currentTimeMillis();
                    }
                    if (limitReached(System.currentTimeMillis())) return false;
                    break;
                case 'I':
                case 'U':
                case 'D':
                    if (change(m)) {
                        transactionRows++;
                        return true;
                    }
                    break;
                default:
                    break;
            }
        }
    }

    private boolean limitReached(long now) {
        if (s.maxChanges > 0 && changes >= s.maxChanges) {
            stopReason = "change limit (" + s.maxChanges + ")";
            return true;
        }
        if (now - streamStartedMs >= s.maxMinutes * 60_000L) {
            stopReason = "time limit (" + s.maxMinutes + " min)";
            return true;
        }
        return false;
    }

    /** Makes the row of one change; false when the job does not pass it on (no link, or outside the filter). */
    private boolean change(PgOutput.Message m) throws SQLException {
        if (m.relation == null) return false;
        Integer idx = tableIndex.get(m.relation.qualified());
        if (idx == null || !s.tables.get(idx).linked) return false;
        CdcSettings.Table t = s.tables.get(idx);
        Map<String, String> after = m.newValues == null ? null : named(m.relation, m.newValues);
        Map<String, String> old = m.oldValues == null ? null : named(m.relation, m.oldValues);
        if (after != null && old != null) {
            for (Map.Entry<String, String> e : after.entrySet()) {
                if (e.getValue() == PgOutput.UNCHANGED) e.setValue(old.get(e.getKey()));
            }
        }
        String op = m.kind == 'I' ? INSERT : m.kind == 'U' ? UPDATE : DELETE;
        if (t.filter != null && !filtersInPublication) {
            // the job applies the filter: rows moving into it become inserts, rows leaving it deletes
            boolean newMatch = after != null && matches(idx, after);
            boolean oldMatch = old != null && matches(idx, old);
            if (m.kind == 'I') {
                if (!newMatch) return false;
            } else if (m.kind == 'D') {
                if (!oldMatch) return false;
            } else if (newMatch && !oldMatch) {
                op = INSERT;
            } else if (!newMatch && oldMatch) {
                op = DELETE;
                after = null;
            } else if (!newMatch) {
                return false;
            }
        }
        Map<String, String> v = after != null ? after : old;
        if (after != null && after.containsValue(PgOutput.UNCHANGED)) fillUnchanged(idx, v, old);
        row(idx, op, new Date(transactionTime), (long) transactionXid & 0xFFFFFFFFL, Catalog.lsn(transactionLsn), v,
                m.oldKind == 'O' ? old : null);
        return true;
    }

    private static Map<String, String> named(PgOutput.Relation r, String[] values) {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i < r.columns.length && i < values.length; i++) m.put(r.columns[i], values[i]);
        return m;
    }

    /** Whether a row (by column name) matches the table's filter: PostgreSQL itself evaluates the filter on it. */
    private boolean matches(int idx, Map<String, String> row) throws SQLException {
        PreparedStatement p = filterChecks.get(idx);
        Catalog.TableInfo info = infos.get(idx);
        CdcSettings.Table t = s.tables.get(idx);
        if (p == null) {
            StringBuilder q = new StringBuilder("SELECT (").append(t.filter).append(")::boolean FROM (SELECT ");
            int i = 0;
            for (Map.Entry<String, String> c : info.columns.entrySet()) {
                q.append(i++ == 0 ? "" : ", ").append("CAST(? AS ").append(c.getValue()).append(") AS ").append(Sql.ident(c.getKey()));
            }
            q.append(") AS ").append(Sql.ident(t.name));
            p = sql.prepareStatement(q.toString());
            filterChecks.put(idx, p);
        }
        int i = 1;
        for (String c : info.columns.keySet()) {
            String v = row.get(c);
            p.setString(i++, v == PgOutput.UNCHANGED ? null : v);
        }
        try (ResultSet r = p.executeQuery()) {
            return r.next() && r.getBoolean(1);
        }
    }

    /** Large values an update did not change are not sent: read them from the table by the row's key. */
    private void fillUnchanged(int idx, Map<String, String> v, Map<String, String> old) throws SQLException {
        Catalog.TableInfo info = infos.get(idx);
        CdcSettings.Table t = s.tables.get(idx);
        List<String> missing = new ArrayList<>();
        for (Map.Entry<String, String> e : v.entrySet()) if (e.getValue() == PgOutput.UNCHANGED) missing.add(e.getKey());
        List<String> key = info.primaryKey.isEmpty() ? info.identity : info.primaryKey;
        StringBuilder q = new StringBuilder("SELECT ");
        for (int i = 0; i < missing.size(); i++) q.append(i == 0 ? "" : ", ").append(Sql.ident(missing.get(i))).append("::text");
        q.append(" FROM ").append(t.quoted()).append(" WHERE ");
        for (int i = 0; i < key.size(); i++) q.append(i == 0 ? "" : " AND ").append(Sql.ident(key.get(i))).append("::text = ?");
        try (PreparedStatement p = sql.prepareStatement(q.toString())) {
            for (int i = 0; i < key.size(); i++) p.setString(i + 1, v.get(key.get(i)));
            try (ResultSet r = p.executeQuery()) {
                boolean found = r.next();
                for (int i = 0; i < missing.size(); i++) v.put(missing.get(i), found ? r.getString(i + 1) : null);
            }
        }
    }

    private void row(int idx, String op, Date time, Long xid, String pos, Map<String, String> v, Map<String, String> old) {
        table = idx;
        operation = op;
        commitTime = time;
        transaction = xid;
        position = pos;
        values = v;
        before = old;
        perOperation[op.equals(COPY) ? 0 : op.equals(INSERT) ? 1 : op.equals(UPDATE) ? 2 : 3]++;
        perTable.merge(s.tables.get(idx).qualified(), 1L, Long::sum);
    }

    /** The current row's table: its place in the list, from 0. */
    public int table() {
        return table;
    }

    public String operation() {
        return operation;
    }

    public Date commitTime() {
        return commitTime;
    }

    public Long transaction() {
        return transaction;
    }

    public String position() {
        return position;
    }

    public String tableName() {
        return s.tables.get(table).qualified();
    }

    /** A column's value after the change (for a delete: the old row's), as the link's Java type. */
    public Object value(String column, String javaType) {
        return TextValues.convert(values.get(column), javaType);
    }

    /** A column's value before an update or delete (Before values; needs REPLICA IDENTITY FULL), else null. */
    public Object before(String column, String javaType) {
        return before == null ? null : TextValues.convert(before.get(column), javaType);
    }

    // ------------------------------------------------------------------------------------------------- the end

    /**
     * No more rows: while the rest of the subjob ends (its targets write their last rows), the replication
     * connection is kept alive, unread, so that the bookmark can still be moved afterwards.
     */
    public void endOfRows() {
        if (stream == null || keepAlive != null) return;
        keepAlive = new Thread(() -> {
            while (!finished) {
                try {
                    Thread.sleep(5000);
                    synchronized (this) {
                        if (!finished) stream.forceUpdateStatus();
                    }
                } catch (InterruptedException e) {
                    return;
                } catch (Exception e) {
                    return;
                }
            }
        }, "ophiron-cdc-keepalive-" + s.component);
        keepAlive.setDaemon(true);
        keepAlive.start();
    }

    /**
     * The subjob has ended: when it succeeded, PostgreSQL is told how far the job has read (the slot's bookmark
     * moves), and a finished initial copy is marked done. Then everything is closed.
     */
    public void finish(boolean succeeded) {
        try {
            synchronized (this) {
                finished = true;
            }
            if (keepAlive != null) keepAlive.interrupt();
            if (succeeded && stream != null && confirmable > 0) {
                LogSequenceNumber lsn = LogSequenceNumber.valueOf(confirmable);
                synchronized (this) {
                    stream.setFlushedLSN(lsn);
                    stream.setAppliedLSN(lsn);
                    stream.forceUpdateStatus();
                }
            }
            if (succeeded && copyMade && copyDone && sql != null) {
                comment(s.tablesFingerprint(filtersInPublication), "ready");
            }
            if (started) report(succeeded);
        } catch (Exception e) {
            System.err.println("PostgreSQL CDC: " + s.component + " could not record how far it read: " + e.getMessage());
            throw new IllegalStateException("PostgreSQL CDC: " + s.component + " could not record how far it read on " + s.server()
                    + ": " + e.getMessage() + ". The next run reads these changes again.", e);
        } finally {
            close();
        }
    }

    /** One line for the log, and one for the Ops Center (OPHIRON-CDC and a JSON object). */
    private void report(boolean succeeded) {
        StringBuilder tables = new StringBuilder();
        for (Map.Entry<String, Long> e : perTable.entrySet()) tables.append(tables.length() == 0 ? "" : ", ").append(e.getKey()).append(' ').append(e.getValue());
        String behind = behindAtStart < 0 ? "" : s.startWith == CdcSettings.StartWith.COPY_ONLY ? "" : "; the slot was " + Catalog.humanBytes(behindAtStart) + " behind at the start";
        System.out.println("PostgreSQL CDC " + s.component + ": " + (perOperation[0] > 0 ? plural(perOperation[0], "row") + " copied, " : "")
                + plural(perOperation[1] + perOperation[2] + perOperation[3], "change") + " read" + (tables.length() > 0 ? " (" + tables + ")" : "")
                + "; stopped: " + (succeeded ? stopReason : "the subjob failed, the bookmark did not move") + behind + ".");
        StringBuilder j = new StringBuilder("{");
        j.append("\"component\":").append(json(s.component));
        j.append(",\"server\":").append(json(s.server()));
        j.append(",\"database\":").append(json(s.database));
        j.append(",\"slot\":").append(json(s.startWith == CdcSettings.StartWith.COPY_ONLY ? null : slot));
        j.append(",\"behindBytes\":").append(behindAtStart);
        j.append(",\"copied\":").append(perOperation[0]).append(",\"inserts\":").append(perOperation[1]);
        j.append(",\"updates\":").append(perOperation[2]).append(",\"deletes\":").append(perOperation[3]);
        j.append(",\"tables\":{");
        int i = 0;
        for (Map.Entry<String, Long> e : perTable.entrySet()) j.append(i++ == 0 ? "" : ",").append(json(e.getKey())).append(':').append(e.getValue());
        j.append("},\"stopped\":").append(json(succeeded ? stopReason : "error"));
        j.append(",\"confirmed\":").append(json(succeeded && confirmable > 0 ? Catalog.lsn(confirmable) : null));
        j.append('}');
        System.out.println("OPHIRON-CDC " + j);
    }

    private static String plural(long n, String word) {
        return n + " " + word + (n == 1 ? "" : "s");
    }

    private static String json(String v) {
        if (v == null) return "null";
        StringBuilder b = new StringBuilder("\"");
        for (char c : v.toCharArray()) {
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }

    /** Why the run stopped: no changes for N seconds, time limit, change limit, copied. */
    public String stopReason() {
        return stopReason;
    }

    public long count(String op) {
        switch (op) {
            case COPY: return perOperation[0];
            case INSERT: return perOperation[1];
            case UPDATE: return perOperation[2];
            case DELETE: return perOperation[3];
            default: return 0;
        }
    }

    public String slotName() {
        return slot;
    }

    public long behindBytesAtStart() {
        return behindAtStart;
    }

    @Override
    public void close() {
        finished = true;
        if (keepAlive != null) keepAlive.interrupt();
        for (PreparedStatement p : filterChecks.values()) quietly(p);
        quietly(copyRows);
        quietly(copyStatement);
        quietly(stream);
        quietly(replConn);
        if (sql != null) {
            try {
                if (!sql.getAutoCommit()) sql.rollback();
            } catch (Exception ignored) {
                // closing anyway
            }
        }
        quietly(sql);
        stream = null;
        replConn = null;
        sql = null;
    }

    private static void quietly(AutoCloseable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (Exception ignored) {
            // nothing more to do
        }
    }

    /** For messages: the server's version as it said it. */
    public String serverVersion() {
        return serverVersionText;
    }

    static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }
}
