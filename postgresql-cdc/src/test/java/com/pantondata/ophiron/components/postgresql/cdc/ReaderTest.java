// Copyright 2026 Panton Data. Licensed under the Elastic License 2.0.
package com.pantondata.ophiron.components.postgresql.cdc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The reader against real PostgreSQL servers, named by OPHIRON_CDC_TEST_SERVERS: host:port of each, separated by
 * commas (for example 127.0.0.1:5514,127.0.0.1:5516). Each has a database shop owned by the user cdc (password
 * cdcpass, REPLICATION) and wal_level = logical. Without the variable these tests are skipped.
 */
class ReaderTest {

    static Stream<String> servers() {
        String v = System.getenv("OPHIRON_CDC_TEST_SERVERS");
        return v == null || v.isBlank() ? Stream.of("none") : Stream.of(v.split(","));
    }

    private static Connection db(String server) throws Exception {
        return DriverManager.getConnection("jdbc:postgresql://" + server + "/shop", "cdc", "cdcpass");
    }

    private static int version(String server) throws Exception {
        try (Connection c = db(server)) {
            return Catalog.versionNum(c);
        }
    }

    private static void exec(String server, String... sql) throws Exception {
        try (Connection c = db(server); Statement s = c.createStatement()) {
            for (String q : sql) s.execute(q);
        }
    }

    private static void reset(String server, String slot) throws Exception {
        try (Connection c = db(server); Statement s = c.createStatement()) {
            s.execute("SELECT pg_drop_replication_slot(slot_name) FROM pg_replication_slots WHERE slot_name = '" + slot + "'");
            s.execute("DROP PUBLICATION IF EXISTS " + slot);
            s.execute("DROP TABLE IF EXISTS orders, order_lines");
            s.execute("CREATE TABLE orders (id int PRIMARY KEY, region text, posting_date date, amount numeric(10,2), note text, created timestamptz)");
            s.execute("CREATE TABLE order_lines (order_id int, line int, item text, qty int, PRIMARY KEY (order_id, line))");
            s.execute("INSERT INTO orders VALUES (1,'SE','2022-03-01',10.50,'a','2022-03-01 10:00:00+01'), (2,'NO','2022-03-01',20,'b',null),"
                    + " (3,'SE','2021-12-31',30,'c',null), (4,'SE','2023-01-01',40,'d',null)");
            s.execute("INSERT INTO order_lines VALUES (1,1,'x',2),(4,1,'y',1)");
        }
    }

    private static CdcSettings settings(String server, String slot, String version, String start, String ordersFilter) {
        String[] hp = server.split(":");
        return new CdcSettings().connection(hp[0], hp[1], "shop", "cdc", "cdcpass", null)
                .version(version).startWith(start).stopAfterIdleSeconds(2).slotName(slot).names("p", "job", "tPostgresqlCDCInput_1")
                .table("public", "orders", ordersFilter, new String[] {"id", "region", "amount", "created"}, true)
                .table("public", "order_lines", null, new String[] {"order_id", "line", "qty"}, true);
    }

    /** One run: every row as "operation table id", then the bookmark moved when ok. */
    private static List<String> run(CdcSettings s, boolean ok) throws Exception {
        PgCdcReader r = new PgCdcReader(s);
        r.start();
        List<String> rows = new ArrayList<>();
        while (r.next()) {
            Object id = r.table() == 0 ? r.value("id", "Integer") : r.value("order_id", "Integer") + "." + r.value("line", "Integer");
            rows.add(r.operation() + " " + r.tableName().replace("public.", "") + " " + id);
        }
        r.endOfRows();
        r.finish(ok);
        return rows;
    }

    @ParameterizedTest
    @MethodSource("servers")
    void copyThenChangesWithFilter(String server) throws Exception {
        assumeTrue(!server.equals("none"));
        String slot = "cdc_test_filter";
        reset(server, slot);
        exec(server, "ALTER TABLE orders REPLICA IDENTITY FULL");
        String version = version(server) >= 150000 ? "15" : "10";
        CdcSettings s = settings(server, slot, version, "COPY_THEN_CHANGES", "posting_date >= '2022-01-01' AND region = 'SE'");
        assertEquals(List.of("COPY orders 1", "COPY orders 4", "COPY order_lines 1.1", "COPY order_lines 4.1"), run(s, true));

        exec(server,
                "INSERT INTO orders VALUES (5,'SE','2022-05-05',50,'e',null), (6,'NO','2022-05-05',60,'f',null)",
                "UPDATE orders SET region = 'SE' WHERE id = 2",     // into the filter: INSERT
                "UPDATE orders SET region = 'NO' WHERE id = 4",     // out of it: DELETE
                "UPDATE orders SET amount = 11 WHERE id = 1",       // inside: UPDATE
                "UPDATE orders SET amount = 31 WHERE id = 3",       // outside: nothing
                "DELETE FROM orders WHERE id = 5",
                "BEGIN; INSERT INTO orders VALUES (7,'SE','2024-01-01',70,'g',null); INSERT INTO order_lines VALUES (7,1,'z',3); COMMIT");
        List<String> expected = List.of("INSERT orders 5", "INSERT orders 2", "DELETE orders 4", "UPDATE orders 1", "DELETE orders 5",
                "INSERT orders 7", "INSERT order_lines 7.1");
        // a failed run moves nothing: the next run reads the same changes again
        assertEquals(expected, run(s, false));
        assertEquals(expected, run(s, true));
        assertEquals(List.of(), run(s, true));
    }

    @ParameterizedTest
    @MethodSource("servers")
    void valuesAndTransactionNotSplit(String server) throws Exception {
        assumeTrue(!server.equals("none"));
        String slot = "cdc_test_values";
        reset(server, slot);
        CdcSettings s = settings(server, slot, version(server) >= 150000 ? "15" : "10", "CHANGES_ONLY", null).stopAfterChanges("2");
        assertEquals(List.of(), run(s, true));
        exec(server, "BEGIN; INSERT INTO orders VALUES (10,'SE','2022-01-01',1.25,'n','2024-06-01 12:30:45.5+02');"
                + " INSERT INTO orders VALUES (11,'SE','2022-01-01',2,'n',null); INSERT INTO orders VALUES (12,'SE','2022-01-01',3,'n',null); COMMIT",
                "INSERT INTO orders VALUES (13,'SE','2022-01-01',4,'n',null)");
        PgCdcReader r = new PgCdcReader(s);
        r.start();
        assertTrue(r.next());
        assertEquals("INSERT", r.operation());
        assertEquals(new java.math.BigDecimal("1.25"), r.value("amount", "BigDecimal"));
        assertEquals(java.time.Instant.parse("2024-06-01T10:30:45.500Z"), ((java.util.Date) r.value("created", "Date")).toInstant());
        assertTrue(r.transaction() != null && r.position().contains("/"));
        int n = 1;
        while (r.next()) n++;
        r.endOfRows();
        // the limit is 2 changes, but the transaction of 3 is never split
        assertEquals(3, n);
        assertTrue(r.stopReason().startsWith("change limit"));
        r.finish(true);
        assertEquals(List.of("INSERT orders 13"), run(s.stopAfterChanges(""), true));
    }

    @ParameterizedTest
    @MethodSource("servers")
    void versionCheck(String server) throws Exception {
        assumeTrue(!server.equals("none"));
        assumeTrue(version(server) < 150000);
        reset(server, "cdc_test_version");
        CdcException e = assertThrows(CdcException.class, () -> new PgCdcReader(settings(server, "cdc_test_version", "15", "CHANGES_ONLY", null)).start());
        assertTrue(e.getMessage().contains("is set to 15 and later. Set it to 10 to 14."), e.getMessage());
        try (Connection c = db(server)) {
            assertTrue(!Catalog.slotExists(c, "cdc_test_version"));
        }
    }

    @ParameterizedTest
    @MethodSource("servers")
    void setupCheck(String server) throws Exception {
        assumeTrue(!server.equals("none"));
        reset(server, "cdc_test_check");
        String[] hp = server.split(":");
        // as the studio's build service calls it: a JDBC URL, the settings by name, the TABLES rows
        List<Map<String, String>> lines = SetupCheck.check(Map.of("url", "jdbc:postgresql://" + server + "/shop", "user", "cdc", "password", "cdcpass",
                "params", Map.of("PG_VERSION", "V15", "START_WITH", "CHANGES_ONLY", "SLOT_NAME", "cdc_test_check"),
                "tables", List.of(Map.of("SCHEMA", "public", "TABLE", "orders", "FILTER", "region = 'SE'"), Map.of("SCHEMA", "public", "TABLE", "nope"))), false);
        StringBuilder all = new StringBuilder();
        for (Map<String, String> l : lines) all.append(l.get("check")).append('=').append(l.get("status")).append(' ');
        if (version(server) < 150000) {
            assertTrue(all.toString().startsWith("Sign in=ok Version=error"), all.toString());
            assertEquals("PG_VERSION=V10", lines.get(1).get("set"));
        } else {
            assertTrue(all.toString().contains("Tables=error") && all.toString().contains("Replica identity=error"), all.toString());
        }
    }
}
