package com.pantondata.ophiron.components.parquet;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Base64;
import org.apache.parquet.example.data.Group;
import org.apache.parquet.schema.GroupType;
import org.apache.parquet.schema.LogicalTypeAnnotation;
import org.apache.parquet.schema.Type;

/**
 * A nested column (a list, a map, a structure, or a repeated field) as JSON text: lists become arrays, maps and
 * structures objects; decimals keep their digits, binary data is Base64, dates and times ISO text.
 */
final class Json {

    private Json() {}

    /** The field's value in the row as JSON, or null when it is empty. */
    static String field(Group g, int field, ZoneId zone) {
        Type t = g.getType().getType(field);
        int n = g.getFieldRepetitionCount(field);
        if (t.isRepetition(Type.Repetition.REPEATED)) {
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < n; i++) {
                if (i > 0) sb.append(',');
                value(sb, g, field, i, t);
            }
            return sb.append(']').toString();
        }
        if (n == 0) return null;
        StringBuilder sb = new StringBuilder();
        value(sb, g, field, 0, t);
        return sb.toString();
    }

    private static void value(StringBuilder sb, Group g, int field, int index, Type t) {
        if (t.isPrimitive()) {
            primitive(sb, Reader.natural(g, field, index, t.asPrimitiveType()));
            return;
        }
        group(sb, g.getGroup(field, index), t.asGroupType());
    }

    private static void group(StringBuilder sb, Group g, GroupType t) {
        LogicalTypeAnnotation lt = t.getLogicalTypeAnnotation();
        if (lt instanceof LogicalTypeAnnotation.ListLogicalTypeAnnotation && t.getFieldCount() == 1) {
            list(sb, g, t);
            return;
        }
        if ((lt instanceof LogicalTypeAnnotation.MapLogicalTypeAnnotation || lt instanceof LogicalTypeAnnotation.MapKeyValueTypeAnnotation)
                && t.getFieldCount() == 1 && !t.getType(0).isPrimitive() && t.getType(0).asGroupType().getFieldCount() == 2) {
            map(sb, g, t);
            return;
        }
        sb.append('{');
        for (int f = 0; f < t.getFieldCount(); f++) {
            if (f > 0) sb.append(',');
            string(sb, t.getType(f).getName());
            sb.append(':');
            String v = field(g, f, null);
            sb.append(v == null ? "null" : v);
        }
        sb.append('}');
    }

    /** A LIST: its repeated field's values; with the standard three levels (list.element) the element of each. */
    private static void list(StringBuilder sb, Group g, GroupType t) {
        Type rep = t.getType(0);
        int n = g.getFieldRepetitionCount(0);
        sb.append('[');
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(',');
            if (!rep.isPrimitive() && rep.asGroupType().getFieldCount() == 1 && !rep.getName().equals("array") && !rep.getName().endsWith("_tuple")) {
                Group item = g.getGroup(0, i);
                String v = field(item, 0, null);
                sb.append(v == null ? "null" : v);
            } else {
                value(sb, g, 0, i, rep);
            }
        }
        sb.append(']');
    }

    /** A MAP: an object of its keys (as text) and values. */
    private static void map(StringBuilder sb, Group g, GroupType t) {
        int n = g.getFieldRepetitionCount(0);
        sb.append('{');
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(',');
            Group kv = g.getGroup(0, i);
            String key = field(kv, 0, null);
            if (key != null && key.startsWith("\"")) sb.append(key);
            else string(sb, String.valueOf(key));
            sb.append(':');
            String v = field(kv, 1, null);
            sb.append(v == null ? "null" : v);
        }
        sb.append('}');
    }

    private static void primitive(StringBuilder sb, Object v) {
        if (v == null) sb.append("null");
        else if (v instanceof Boolean || v instanceof Integer || v instanceof Long) sb.append(v);
        else if (v instanceof Float f) sb.append(f.isNaN() || f.isInfinite() ? "null" : f.toString());
        else if (v instanceof Double d) sb.append(d.isNaN() || d.isInfinite() ? "null" : d.toString());
        else if (v instanceof BigDecimal d) sb.append(d.toPlainString());
        else if (v instanceof byte[] b) string(sb, Base64.getEncoder().encodeToString(b));
        else if (v instanceof LocalDate || v instanceof Instant || v instanceof LocalDateTime || v instanceof LocalTime) string(sb, v.toString());
        else string(sb, v.toString());
    }

    static void string(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        sb.append('"');
    }
}
