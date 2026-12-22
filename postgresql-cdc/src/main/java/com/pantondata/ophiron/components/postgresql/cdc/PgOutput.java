// Copyright 2026 Panton Data. Licensed under the Elastic License 2.0.
package com.pantondata.ophiron.components.postgresql.cdc;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * The messages of PostgreSQL's pgoutput plugin, protocol version 1 (PostgreSQL 10 and later): Begin, Commit, Relation,
 * Insert, Update, Delete. Values come as text. Origin, Type, Truncate and logical messages are read past.
 */
final class PgOutput {

    /** Microseconds from 1970-01-01 to PostgreSQL's epoch, 2000-01-01. */
    private static final long PG_EPOCH_MS = 946_684_800_000L;

    /** A table as the stream describes it. */
    static final class Relation {
        final int id;
        final String schema;
        final String name;
        final String[] columns;
        final boolean[] key;
        final int[] types;
        final Map<String, Integer> index = new HashMap<>();

        Relation(int id, String schema, String name, String[] columns, boolean[] key, int[] types) {
            this.id = id;
            this.schema = schema;
            this.name = name;
            this.columns = columns;
            this.key = key;
            this.types = types;
            for (int i = 0; i < columns.length; i++) index.put(columns[i], i);
        }

        String qualified() {
            return schema + "." + name;
        }
    }

    /** A row's values: text, null, or UNCHANGED (a large value that the update did not change, not sent). */
    static final String UNCHANGED = new String("\u0000unchanged");

    /** One decoded message. */
    static final class Message {
        char kind;
        /** Begin and Commit. */
        long finalLsn;
        long endLsn;
        long commitTimeMs;
        int xid;
        /** Insert, Update, Delete. */
        Relation relation;
        String[] oldValues;
        /** 'K': the key columns only; 'O': the whole old row. */
        char oldKind;
        String[] newValues;
    }

    private final Map<Integer, Relation> relations = new HashMap<>();

    Relation relation(int id) {
        return relations.get(id);
    }

    /** Decodes one message; null for those the reader has no use for. */
    Message decode(ByteBuffer b) {
        char kind = (char) b.get();
        Message m = new Message();
        m.kind = kind;
        switch (kind) {
            case 'B':
                m.finalLsn = b.getLong();
                m.commitTimeMs = b.getLong() / 1000 + PG_EPOCH_MS;
                m.xid = b.getInt();
                return m;
            case 'C':
                b.get();
                m.finalLsn = b.getLong();
                m.endLsn = b.getLong();
                m.commitTimeMs = b.getLong() / 1000 + PG_EPOCH_MS;
                return m;
            case 'R': {
                int id = b.getInt();
                String schema = string(b);
                String name = string(b);
                b.get(); // replica identity
                int n = b.getShort();
                String[] cols = new String[n];
                boolean[] key = new boolean[n];
                int[] types = new int[n];
                for (int i = 0; i < n; i++) {
                    key[i] = (b.get() & 1) != 0;
                    cols[i] = string(b);
                    types[i] = b.getInt();
                    b.getInt(); // type modifier
                }
                Relation r = new Relation(id, schema, name, cols, key, types);
                relations.put(id, r);
                m.relation = r;
                return m;
            }
            case 'I': {
                m.relation = relations.get(b.getInt());
                b.get(); // 'N'
                m.newValues = tuple(b);
                return m;
            }
            case 'U': {
                m.relation = relations.get(b.getInt());
                char t = (char) b.get();
                if (t == 'K' || t == 'O') {
                    m.oldKind = t;
                    m.oldValues = tuple(b);
                    t = (char) b.get();
                }
                m.newValues = tuple(b);
                return m;
            }
            case 'D': {
                m.relation = relations.get(b.getInt());
                m.oldKind = (char) b.get();
                m.oldValues = tuple(b);
                return m;
            }
            default:
                return null;
        }
    }

    private static String[] tuple(ByteBuffer b) {
        int n = b.getShort();
        String[] v = new String[n];
        for (int i = 0; i < n; i++) {
            char t = (char) b.get();
            switch (t) {
                case 'n':
                    v[i] = null;
                    break;
                case 'u':
                    v[i] = UNCHANGED;
                    break;
                case 't': {
                    int len = b.getInt();
                    byte[] bytes = new byte[len];
                    b.get(bytes);
                    v[i] = new String(bytes, StandardCharsets.UTF_8);
                    break;
                }
                default:
                    throw new IllegalStateException("Unexpected value kind '" + t + "' in a pgoutput row");
            }
        }
        return v;
    }

    private static String string(ByteBuffer b) {
        int start = b.position();
        while (b.get() != 0) { /* to the terminating zero */ }
        int end = b.position() - 1;
        byte[] bytes = new byte[end - start];
        b.position(start);
        b.get(bytes);
        b.get();
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
