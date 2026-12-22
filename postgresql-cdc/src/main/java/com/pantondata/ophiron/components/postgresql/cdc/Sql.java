// Copyright 2026 Panton Data. Licensed under the Elastic License 2.0.
package com.pantondata.ophiron.components.postgresql.cdc;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Small SQL helpers: quoting, names, and the identifiers a filter uses. */
final class Sql {

    private Sql() {}

    /** A quoted identifier. */
    static String ident(String s) {
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    /** A quoted string literal. */
    static String literal(String s) {
        return "'" + s.replace("'", "''") + "'";
    }

    /** A slot name PostgreSQL accepts: lower-case letters, digits and _, at most 63 characters. */
    static String slotName(String s) {
        String n = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
        if (n.length() <= 63) return n;
        return n.substring(0, 54) + "_" + sha1(n).substring(0, 8);
    }

    static String sha1(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (byte x : d) b.append(String.format("%02x", x));
            return b.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The names a filter may refer to, as PostgreSQL would fold them: unquoted words in lower case, quoted ones as
     * written. String literals and comments are skipped. Used to tell which columns a filter needs.
     */
    static Set<String> words(String filter) {
        Set<String> out = new LinkedHashSet<>();
        int i = 0, n = filter.length();
        while (i < n) {
            char c = filter.charAt(i);
            if (c == '\'') {
                i++;
                while (i < n) {
                    if (filter.charAt(i) == '\'') {
                        if (i + 1 < n && filter.charAt(i + 1) == '\'') { i += 2; continue; }
                        break;
                    }
                    i++;
                }
                i++;
            } else if (c == '"') {
                int j = i + 1;
                StringBuilder b = new StringBuilder();
                while (j < n) {
                    if (filter.charAt(j) == '"') {
                        if (j + 1 < n && filter.charAt(j + 1) == '"') { b.append('"'); j += 2; continue; }
                        break;
                    }
                    b.append(filter.charAt(j++));
                }
                out.add(b.toString());
                i = j + 1;
            } else if (c == '-' && i + 1 < n && filter.charAt(i + 1) == '-') {
                while (i < n && filter.charAt(i) != '\n') i++;
            } else if (Character.isLetter(c) || c == '_') {
                int j = i;
                while (j < n && (Character.isLetterOrDigit(filter.charAt(j)) || filter.charAt(j) == '_' || filter.charAt(j) == '$')) j++;
                out.add(filter.substring(i, j).toLowerCase(Locale.ROOT));
                i = j;
            } else {
                i++;
            }
        }
        return out;
    }

    /** The columns of a table a filter uses (by the table's own column names). */
    static List<String> columnsUsed(String filter, List<String> tableColumns) {
        Set<String> w = words(filter);
        List<String> out = new ArrayList<>();
        for (String c : tableColumns) if (w.contains(c) || w.contains(c.toLowerCase(Locale.ROOT)) && c.equals(c.toLowerCase(Locale.ROOT))) out.add(c);
        return out;
    }
}
