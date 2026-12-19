package com.pantondata.ophiron.components.parquet;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Pattern;

/**
 * Partition folders as Hive and Spark make them: column=value, the value's special characters written as %XX, an empty
 * value as __HIVE_DEFAULT_PARTITION__. Also: finding the Parquet files of a folder.
 */
final class Partitions {

    static final String DEFAULT_PARTITION = "__HIVE_DEFAULT_PARTITION__";

    private Partitions() {}

    /** Hive's escaped characters, and those Windows refuses in a name. */
    private static boolean escaped(char c) {
        return c < 0x20 || c == 0x7f || "\"#%'*/:=?\\{[]^<>|".indexOf(c) >= 0;
    }

    static String escape(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (escaped(c)) sb.append('%').append(String.format("%02X", (int) c));
            else sb.append(c);
        }
        return sb.toString();
    }

    static String unescape(String s) {
        if (s.indexOf('%') < 0) return s;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length() && hex(s.charAt(i + 1)) >= 0 && hex(s.charAt(i + 2)) >= 0) {
                sb.append((char) (hex(s.charAt(i + 1)) * 16 + hex(s.charAt(i + 2))));
                i += 2;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static int hex(char c) {
        return Character.digit(c, 16);
    }

    /** A folder name: column=value (decoded), or null when it is not a partition folder. */
    static String[] parse(String folderName) {
        int eq = folderName.indexOf('=');
        if (eq <= 0) return null;
        return new String[] {unescape(folderName.substring(0, eq)), unescape(folderName.substring(eq + 1))};
    }

    /** A value as its folder name shows it: the column's text (dates as their pattern, or yyyy-MM-dd), escaped. */
    static String folderValue(Object v, Column c, ZoneId zone) {
        String text;
        if (v == null) {
            text = "";
        } else if (v instanceof Date d) {
            String pattern = pattern(c);
            if (pattern == null || Writer.dateOnly(c.getPattern())) {
                text = LocalDate.ofInstant(d.toInstant(), zone).toString();
            } else {
                SimpleDateFormat f = new SimpleDateFormat(pattern, Locale.ROOT);
                f.setTimeZone(TimeZone.getTimeZone(zone));
                text = f.format(d);
            }
        } else if (v instanceof BigDecimal b) {
            text = b.toPlainString();
        } else if (v instanceof byte[] b) {
            text = new String(b, StandardCharsets.UTF_8);
        } else {
            text = v.toString();
        }
        return text.isEmpty() ? DEFAULT_PARTITION : escape(text);
    }

    /** A column's date pattern, without the quotes the studio keeps it in. */
    static String pattern(Column c) {
        String p = c.getPattern();
        if (p == null || p.isBlank()) return null;
        p = p.strip();
        if (p.length() >= 2 && p.startsWith("\"") && p.endsWith("\"")) p = p.substring(1, p.length() - 1);
        return p.isBlank() ? null : p;
    }

    /** A folder's value as the column's type (an empty value for __HIVE_DEFAULT_PARTITION__). */
    static Object typed(String text, Column c, ZoneId zone) {
        if (text == null || text.equals(DEFAULT_PARTITION)) return null;
        String t = c.javaType();
        try {
            return switch (t) {
                case "String", "Character", "char" -> text;
                case "Integer", "int" -> Integer.valueOf(text.strip());
                case "Long", "long" -> Long.valueOf(text.strip());
                case "Short", "short" -> Short.valueOf(text.strip());
                case "Byte", "byte" -> Byte.valueOf(text.strip());
                case "Float", "float" -> Float.valueOf(text.strip());
                case "Double", "double" -> Double.valueOf(text.strip());
                case "BigDecimal" -> new BigDecimal(text.strip());
                case "Boolean", "boolean" -> {
                    if (!text.equalsIgnoreCase("true") && !text.equalsIgnoreCase("false")) throw new IllegalArgumentException("not true or false");
                    yield Boolean.valueOf(text);
                }
                case "Date" -> date(text.strip(), c, zone);
                case "byte[]" -> text.getBytes(StandardCharsets.UTF_8);
                default -> throw new IllegalArgumentException("a " + t + " column cannot be filled from a folder name");
            };
        } catch (IllegalArgumentException | ParseException e) {
            throw new IllegalArgumentException("the folder value " + text + " does not go into the " + t + " column " + c.getLabel() + " (" + e.getMessage() + ")", e);
        }
    }

    private static Date date(String text, Column c, ZoneId zone) throws ParseException {
        List<String> patterns = new ArrayList<>();
        String own = pattern(c);
        if (own != null) patterns.add(own);
        patterns.add("yyyy-MM-dd HH:mm:ss");
        patterns.add("yyyy-MM-dd");
        ParseException last = null;
        for (String p : patterns) {
            SimpleDateFormat f = new SimpleDateFormat(p, Locale.ROOT);
            f.setLenient(false);
            f.setTimeZone(TimeZone.getTimeZone(zone));
            java.text.ParsePosition at = new java.text.ParsePosition(0);
            Date d = f.parse(text, at);
            if (d != null && at.getIndex() == text.length()) return d;
            last = new ParseException("not a date as " + p, at.getErrorIndex());
        }
        throw last;
    }

    /* ---------------- finding files ---------------- */

    /** A file to read, and the partition folders on its path below the folder read (column → value, in path order). */
    record Found(String path, Map<String, String> partitions) {}

    /** The Partition filter: per column (case ignored), the values whose folders are read. */
    static Map<String, Set<String>> filter(List<PartitionFilter> rows) {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        for (PartitionFilter f : rows) {
            if (f == null || f.getColumn() == null || f.getColumn().isBlank()) continue;
            Set<String> values = out.computeIfAbsent(f.getColumn().strip().toLowerCase(Locale.ROOT), k -> new HashSet<>());
            if (f.getValues() != null) {
                for (String v : f.getValues().split(",")) values.add(v.strip());
            }
        }
        return out;
    }

    /** A file mask (* any characters, ? one) as a pattern of file names. */
    static Pattern mask(String mask) {
        String m = mask == null || mask.isBlank() ? "*" : mask.strip();
        StringBuilder re = new StringBuilder();
        for (char c : m.toCharArray()) {
            if (c == '*') re.append("[^/]*");
            else if (c == '?') re.append("[^/]");
            else re.append(Pattern.quote(String.valueOf(c)));
        }
        return Pattern.compile(re.toString(), Pattern.CASE_INSENSITIVE);
    }

    /** The last part of a path, without the / a cloud folder ends with. */
    static String lastName(String path) {
        String p = path.endsWith("/") || path.endsWith("\\") ? path.substring(0, path.length() - 1) : path;
        int i = Math.max(p.lastIndexOf('/'), p.lastIndexOf('\\'));
        return i < 0 ? p : p.substring(i + 1);
    }

    /**
     * The Parquet files of a folder, in path order: names starting with _ or . skipped (_SUCCESS, .crc), the mask
     * applied, subfolders walked if asked. A partition folder whose column is in the filter is entered only when its
     * value is one of the filter's; a file with no folder for a filtered column is left out.
     */
    static List<Found> files(Store store, String folder, String mask, boolean subfolders, Map<String, Set<String>> filter) throws IOException {
        List<Found> out = new ArrayList<>();
        walk(store, folder, mask(mask), subfolders, filter, new LinkedHashMap<>(), out);
        out.sort(Comparator.comparing(Found::path));
        return out;
    }

    private static void walk(Store store, String folder, Pattern mask, boolean subfolders, Map<String, Set<String>> filter,
            Map<String, String> partitions, List<Found> out) throws IOException {
        Store.Listing l = store.list(folder);
        boolean complete = true;
        for (String column : filter.keySet()) {
            if (partitions.keySet().stream().noneMatch(k -> k.equalsIgnoreCase(column))) complete = false;
        }
        for (Store.Entry e : l.files()) {
            String name = lastName(e.path());
            if (name.startsWith("_") || name.startsWith(".")) continue;
            if (!mask.matcher(name).matches()) continue;
            if (!complete) continue;
            out.add(new Found(e.path(), new LinkedHashMap<>(partitions)));
        }
        if (!subfolders) return;
        for (String sub : l.folders()) {
            String name = lastName(sub);
            if (name.startsWith("_") || name.startsWith(".")) continue;
            Map<String, String> next = partitions;
            String[] kv = parse(name);
            if (kv != null) {
                Set<String> allowed = filter.get(kv[0].toLowerCase(Locale.ROOT));
                String value = kv[1].equals(DEFAULT_PARTITION) ? "" : kv[1];
                if (allowed != null && !allowed.contains(value)) continue;
                next = new LinkedHashMap<>(partitions);
                next.put(kv[0], kv[1]);
            }
            walk(store, sub, mask, true, filter, next, out);
        }
    }

    /** A partition value of these folders for a column, by its file name (case ignored when only one matches). */
    static String valueFor(Map<String, String> partitions, String column) {
        if (partitions.containsKey(column)) return partitions.get(column);
        String only = null;
        int n = 0;
        for (Map.Entry<String, String> e : partitions.entrySet()) {
            if (e.getKey().equalsIgnoreCase(column)) {
                only = e.getValue();
                n++;
            }
        }
        return n == 1 ? only : null;
    }

    /** Whether the partitions of a file name this column at all. */
    static boolean has(Map<String, String> partitions, String column) {
        Map<String, Integer> seen = new HashMap<>();
        for (String k : partitions.keySet()) seen.merge(k.toLowerCase(Locale.ROOT), 1, Integer::sum);
        return partitions.containsKey(column) || seen.getOrDefault(column.toLowerCase(Locale.ROOT), 0) == 1;
    }
}
