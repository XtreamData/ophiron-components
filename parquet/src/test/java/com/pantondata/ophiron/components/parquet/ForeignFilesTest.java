package com.pantondata.ophiron.components.parquet;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Files written by another tool (pyarrow: fixtures/make_fixtures.py), read as a job would. */
class ForeignFilesTest {

    static Path fixture(String name) throws URISyntaxException {
        return Path.of(ForeignFilesTest.class.getResource("/fixtures/" + name).toURI());
    }

    static InputConfiguration in(String file, List<Column> schema) throws URISyntaxException {
        InputConfiguration c = new InputConfiguration();
        c.setFile(fixture(file).toString());
        c.setSchema(schema);
        return c;
    }

    static Date local(int y, int mo, int d, int h, int mi, int s, int nanos) {
        return Date.from(LocalDateTime.of(y, mo, d, h, mi, s, nanos).atZone(ZoneId.systemDefault()).toInstant());
    }

    @Test
    void readsEveryTypeOfPyarrow() throws Exception {
        List<Column> s = new ArrayList<>(List.of(
                new Column("id", "id_Long"), new Column("city", "id_String"), new Column("price", "id_BigDecimal").length(10).precision(2),
                new Column("huge", "id_BigDecimal").length(38).precision(6), new Column("day", "id_Date").pattern("\"yyyy-MM-dd\""),
                new Column("at_us", "id_Date"), new Column("at_local", "id_Date"), new Column("small", "id_Short"), new Column("u32", "id_Long"),
                new Column("ratio", "id_Double"), new Column("flag", "id_Boolean"), new Column("blob", "id_byte[]"), new Column("tags", "id_String"),
                new Column("point", "id_String"), new Column("attrs", "id_String")));
        InputConfiguration c = in("pyarrow.parquet", s);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> new Reader(c));
        assertTrue(e.getMessage().contains("tags is nested"), e.getMessage());
        c.setNestedColumns(NestedColumns.JSON);
        try (Reader r = new Reader(c)) {
            Object[] a = r.next();
            assertEquals(1L, a[0]);
            assertEquals("Lyon", a[1]);
            assertEquals(new BigDecimal("10.50"), a[2]);
            assertEquals(new BigDecimal("12345678901234567890.123456"), a[3]);
            assertEquals(Date.from(LocalDate.of(2026, 12, 4).atStartOfDay(ZoneId.systemDefault()).toInstant()), a[4]);
            assertEquals(Date.from(Instant.parse("2026-12-04T20:15:30.123Z")), a[5]);
            assertEquals(local(2026, 12, 4, 20, 15, 30, 0), a[6]);
            assertEquals((short) 1, a[7]);
            assertEquals(4_000_000_000L, a[8]);
            assertEquals(0.5d, a[9]);
            assertEquals(true, a[10]);
            assertArrayEquals(new byte[] {0, 1}, (byte[]) a[11]);
            assertEquals("[\"a\",\"b\"]", a[12]);
            assertEquals("{\"x\":1,\"y\":\"one\"}", a[13]);
            assertEquals("{\"k1\":1}", a[14]);
            Object[] b = r.next();
            assertNull(b[1]);
            assertEquals(new BigDecimal("-3.20"), b[2]);
            assertNull(b[3]);
            assertEquals(Date.from(LocalDate.of(1969, 7, 20).atStartOfDay(ZoneId.systemDefault()).toInstant()), b[4]);
            assertNull(b[5]);
            assertEquals((short) -2, b[7]);
            assertEquals(0L, b[8]);
            assertEquals("[]", b[12]);
            assertNull(b[13]);
            assertNull(b[14]);
            Object[] c3 = r.next();
            assertNull(c3[2]);
            assertEquals(new BigDecimal("-0.000001"), c3[3]);
            assertEquals(new Date(0), c3[5]);
            assertEquals("Malmö", c3[1]);
            assertArrayEquals(new byte[0], (byte[]) c3[11]);
            assertNull(c3[12]);
            assertEquals("{\"x\":null,\"y\":\"q\\\"uote\"}", c3[13]);
            assertEquals("{}", c3[14]);
            assertNull(r.next());
        }
    }

    @Test
    void readsIntegerDecimalsAndInt96() throws Exception {
        try (Reader r = new Reader(in("int_decimals.parquet", List.of(new Column("p9", "id_BigDecimal"), new Column("p18", "id_BigDecimal"))))) {
            Object[] a = r.next();
            assertEquals(new BigDecimal("1234567.89"), a[0]);
            assertEquals(new BigDecimal("-123456789012.345678"), a[1]);
            Object[] b = r.next();
            assertNull(b[0]);
            assertEquals(0, new BigDecimal("0").compareTo((BigDecimal) b[1]));
        }
        try (Reader r = new Reader(in("int96.parquet", List.of(new Column("ts", "id_Date"))))) {
            assertEquals(Date.from(Instant.parse("2026-12-04T20:15:30.500Z")), r.next()[0]);
            assertEquals(Date.from(Instant.parse("1999-12-31T23:59:59Z")), r.next()[0]);
        }
    }

    @Test
    void decimalsGoIntoOtherNumbersOnlyWhenTheyFit() throws Exception {
        try (Reader r = new Reader(in("int_decimals.parquet", List.of(new Column("p9", "id_Long"), new Column("p18", "id_Double"))))) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, r::next);
            assertTrue(e.getMessage().contains("1234567.89 does not fit a Long"), e.getMessage());
        }
        try (Reader r = new Reader(in("int_decimals.parquet", List.of(new Column("p9", "id_String"), new Column("p18", "id_Double"))))) {
            Object[] a = r.next();
            assertEquals("1234567.89", a[0]);
            assertEquals(-123456789012.345678d, (Double) a[1], 1e-6);
        }
    }

    @Test
    void columnsOfForeignFiles() throws Exception {
        String json = ParquetColumns.columns(fixture("pyarrow.parquet").toString());
        assertTrue(json.contains("{\"name\":\"price\",\"type\":\"BigDecimal\",\"dbType\":\"DECIMAL(10,2)\",\"length\":10,\"precision\":2,\"nullable\":true}"), json);
        assertTrue(json.contains("{\"name\":\"u32\",\"type\":\"Long\",\"dbType\":\"UINT(32)\",\"nullable\":true}"), json);
        assertTrue(json.contains("\"name\":\"tags\",\"type\":\"String\",\"dbType\":\"LIST\""), json);
        assertTrue(json.contains("\"name\":\"attrs\",\"type\":\"String\",\"dbType\":\"MAP\""), json);
        assertTrue(json.contains("\"name\":\"at_us\",\"type\":\"Date\",\"dbType\":\"TIMESTAMP(MICROS, UTC)\""), json);
        String int96 = ParquetColumns.columns(fixture("int96.parquet").toString());
        assertTrue(int96.contains("{\"name\":\"ts\",\"type\":\"Date\",\"dbType\":\"INT96\""), int96);
    }

    @Test
    void notAParquetFile() throws Exception {
        IOException e = assertThrows(IOException.class, () -> ParquetColumns.columns(fixture("make_fixtures.py").toString()));
        assertTrue(e.getMessage().contains("is not a Parquet file, or it is damaged"), e.getMessage());
    }
}
