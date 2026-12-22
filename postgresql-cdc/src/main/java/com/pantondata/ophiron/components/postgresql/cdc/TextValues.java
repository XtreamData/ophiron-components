// Copyright 2026 Panton Data. Licensed under the Elastic License 2.0.
package com.pantondata.ophiron.components.postgresql.cdc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.Date;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Values as PostgreSQL writes them in text (the initial copy reads them so, and logical replication sends them so),
 * turned into the Java type of the link's column: String, Integer, Long, Short, Byte, Double, Float, BigDecimal,
 * Boolean, Date, byte[], Character, Object.
 */
public final class TextValues {

    private TextValues() {}

    private static final Pattern DATE_TIME = Pattern.compile(
            "(\\d{4,})-(\\d{2})-(\\d{2})(?:[ T](\\d{2}):(\\d{2}):(\\d{2})(?:\\.(\\d{1,9}))?)?\\s*(?:([+-])(\\d{2})(?::?(\\d{2}))?(?::?(\\d{2}))?)?( BC)?");
    private static final Pattern TIME = Pattern.compile(
            "(\\d{2}):(\\d{2}):(\\d{2})(?:\\.(\\d{1,9}))?(?:([+-])(\\d{2})(?::?(\\d{2}))?)?");

    /** The text value as the type the column has in the job (its Java type's simple name). */
    public static Object convert(String text, String javaType) {
        if (text == null) return null;
        switch (javaType) {
            case "String":
            case "Object":
                return text;
            case "Integer":
            case "int":
                return isWhole(text) ? Integer.valueOf(text) : new BigDecimal(text).intValueExact();
            case "Long":
            case "long":
                return isWhole(text) ? Long.valueOf(text) : new BigDecimal(text).longValueExact();
            case "Short":
            case "short":
                return isWhole(text) ? Short.valueOf(text) : new BigDecimal(text).shortValueExact();
            case "Byte":
            case "byte":
                return isWhole(text) ? Byte.valueOf(text) : new BigDecimal(text).byteValueExact();
            case "Double":
            case "double":
                return Double.valueOf(special(text));
            case "Float":
            case "float":
                return Float.valueOf(special(text));
            case "BigDecimal":
                return new BigDecimal(text);
            case "Boolean":
            case "boolean":
                return text.equals("t") || text.equalsIgnoreCase("true") || text.equals("1") || text.equalsIgnoreCase("yes");
            case "Character":
            case "char":
                return text.isEmpty() ? null : text.charAt(0);
            case "Date":
                return date(text);
            case "byte[]":
                return bytes(text);
            default:
                return text;
        }
    }

    private static boolean isWhole(String s) {
        int i = s.startsWith("-") || s.startsWith("+") ? 1 : 0;
        if (i >= s.length()) return false;
        for (; i < s.length(); i++) if (!Character.isDigit(s.charAt(i))) return false;
        return true;
    }

    private static String special(String s) {
        switch (s) {
            case "Infinity": return "Infinity";
            case "-Infinity": return "-Infinity";
            case "NaN": return "NaN";
            default: return s;
        }
    }

    /** bytea: the hex form (\x0a1b...) or the escape form. */
    static byte[] bytes(String s) {
        if (s.startsWith("\\x")) {
            int n = (s.length() - 2) / 2;
            byte[] b = new byte[n];
            for (int i = 0; i < n; i++) b[i] = (byte) Integer.parseInt(s.substring(2 + 2 * i, 4 + 2 * i), 16);
            return b;
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length() && s.charAt(i + 1) == '\\') { out.write('\\'); i++; }
            else if (c == '\\' && i + 3 < s.length()) { out.write(Integer.parseInt(s.substring(i + 1, i + 4), 8)); i += 3; }
            else {
                byte[] u = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                out.write(u, 0, u.length);
            }
        }
        return out.toByteArray();
    }

    /**
     * date, timestamp, timestamptz and time values. Without an offset the value is read in the job's time zone, as
     * the JDBC driver reads it; infinity becomes null.
     */
    static Date date(String s) {
        String t = s.strip();
        if (t.equalsIgnoreCase("infinity") || t.equalsIgnoreCase("-infinity")) return null;
        Matcher m = DATE_TIME.matcher(t);
        if (m.matches()) {
            Calendar c = calendar(m.group(8), m.group(9), m.group(10), m.group(11));
            c.set(Calendar.ERA, m.group(12) != null ? java.util.GregorianCalendar.BC : java.util.GregorianCalendar.AD);
            c.set(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)) - 1, Integer.parseInt(m.group(3)),
                    m.group(4) == null ? 0 : Integer.parseInt(m.group(4)), m.group(5) == null ? 0 : Integer.parseInt(m.group(5)),
                    m.group(6) == null ? 0 : Integer.parseInt(m.group(6)));
            c.set(Calendar.MILLISECOND, millis(m.group(7)));
            return c.getTime();
        }
        m = TIME.matcher(t);
        if (m.matches()) {
            Calendar c = calendar(m.group(5), m.group(6), m.group(7), null);
            c.set(1970, Calendar.JANUARY, 1, Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)));
            c.set(Calendar.MILLISECOND, millis(m.group(4)));
            return c.getTime();
        }
        throw new IllegalArgumentException("Not a date or time PostgreSQL wrote: " + s);
    }

    private static Calendar calendar(String sign, String hh, String mm, String ss) {
        TimeZone zone = TimeZone.getDefault();
        if (sign != null) {
            int secs = Integer.parseInt(hh) * 3600 + (mm == null ? 0 : Integer.parseInt(mm) * 60) + (ss == null ? 0 : Integer.parseInt(ss));
            zone = new java.util.SimpleTimeZone((sign.equals("-") ? -secs : secs) * 1000, "offset");
        }
        Calendar c = Calendar.getInstance(zone);
        c.clear();
        c.setLenient(false);
        return c;
    }

    private static int millis(String frac) {
        if (frac == null) return 0;
        String f = (frac + "000").substring(0, 3);
        return Integer.parseInt(f);
    }
}
