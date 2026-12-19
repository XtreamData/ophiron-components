package com.pantondata.ophiron.components.parquet;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import org.apache.parquet.schema.LogicalTypeAnnotation;
import org.apache.parquet.schema.MessageType;
import org.apache.parquet.schema.PrimitiveType.PrimitiveTypeName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RoundTripTest {

    @TempDir
    Path dir;

    static List<Column> schema() {
        List<Column> s = new ArrayList<>();
        s.add(new Column("id", "id_Integer"));
        s.add(new Column("name", "id_String"));
        s.add(new Column("small", "id_BigDecimal").length(9).precision(2));
        s.add(new Column("medium", "id_BigDecimal").length(18).precision(4));
        s.add(new Column("big", "id_BigDecimal").length(30).precision(6));
        s.add(new Column("plain", "id_BigDecimal"));
        s.add(new Column("day", "id_Date").pattern("\"yyyy-MM-dd\""));
        s.add(new Column("at", "id_Date").pattern("\"yyyy-MM-dd HH:mm:ss\""));
        s.add(new Column("n", "id_Long"));
        s.add(new Column("d", "id_Double"));
        s.add(new Column("f", "id_Float"));
        s.add(new Column("ok", "id_Boolean"));
        s.add(new Column("raw", "id_byte[]"));
        s.add(new Column("sh", "id_Short"));
        s.add(new Column("job_name", "id_String").fileName("Job Name"));
        return s;
    }

    OutputConfiguration out(String file) {
        OutputConfiguration c = new OutputConfiguration();
        c.setFile(dir.resolve(file).toString());
        c.setSchema(schema());
        return c;
    }

    InputConfiguration in(Path file) {
        InputConfiguration c = new InputConfiguration();
        c.setFile(file.toString());
        c.setSchema(schema());
        return c;
    }

    static Date at(String iso) {
        return Date.from(ZonedDateTime.parse(iso).toInstant());
    }

    @Test
    void writesAndReadsEveryType() throws IOException {
        Date day = Date.from(LocalDate.of(2026, 12, 4).atStartOfDay(ZoneId.systemDefault()).toInstant());
        Date ts = at("2026-12-04T21:15:30.123+01:00");
        Object[] row1 = {1, "Ada", new BigDecimal("12.50"), new BigDecimal("-12345678901234.5678"), new BigDecimal("-123456789012345678901234.123456"),
            new BigDecimal("0.0000000001"), day, ts, 9_000_000_000L, 1.5d, 2.25f, true, new byte[] {1, 2, 3}, (short) -7, "x"};
        Object[] row2 = new Object[15];
        row2[0] = 2;
        Path written;
        MessageType schema;
        try (Writer w = new Writer(out("a.parquet"))) {
            w.write(row1);
            w.write(row2);
            written = w.path();
            schema = w.schema();
        }
        assertEquals(PrimitiveTypeName.INT32, schema.getType("small").asPrimitiveType().getPrimitiveTypeName());
        assertEquals(LogicalTypeAnnotation.decimalType(2, 9), schema.getType("small").getLogicalTypeAnnotation());
        assertEquals(PrimitiveTypeName.INT64, schema.getType("medium").asPrimitiveType().getPrimitiveTypeName());
        assertEquals(PrimitiveTypeName.FIXED_LEN_BYTE_ARRAY, schema.getType("big").asPrimitiveType().getPrimitiveTypeName());
        assertEquals(13, schema.getType("big").asPrimitiveType().getTypeLength());
        assertEquals(LogicalTypeAnnotation.decimalType(10, 38), schema.getType("plain").getLogicalTypeAnnotation());
        assertEquals(LogicalTypeAnnotation.dateType(), schema.getType("day").getLogicalTypeAnnotation());
        assertEquals(LogicalTypeAnnotation.timestampType(true, LogicalTypeAnnotation.TimeUnit.MILLIS), schema.getType("at").getLogicalTypeAnnotation());
        assertTrue(schema.containsField("Job Name"));

        try (Reader r = new Reader(in(written))) {
            Object[] a = r.next();
            assertEquals(1, a[0]);
            assertEquals("Ada", a[1]);
            assertEquals(new BigDecimal("12.50"), a[2]);
            assertEquals(new BigDecimal("-12345678901234.5678"), a[3]);
            assertEquals(new BigDecimal("-123456789012345678901234.123456"), a[4]);
            assertEquals(new BigDecimal("0.0000000001"), a[5]);
            assertEquals(day, a[6]);
            assertEquals(ts, a[7]);
            assertEquals(9_000_000_000L, a[8]);
            assertEquals(1.5d, a[9]);
            assertEquals(2.25f, a[10]);
            assertEquals(true, a[11]);
            assertArrayEquals(new byte[] {1, 2, 3}, (byte[]) a[12]);
            assertEquals((short) -7, a[13]);
            assertEquals("x", a[14]);
            Object[] b = r.next();
            assertEquals(2, b[0]);
            for (int i = 1; i < b.length; i++) assertNull(b[i], "column " + i);
            assertNull(r.next());
        }
    }

    @Test
    void decimalsThatDoNotFitStop() throws IOException {
        OutputConfiguration c = out("d.parquet");
        Object[] row = new Object[15];
        try (Writer w = new Writer(c)) {
            row[2] = new BigDecimal("12.345");
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> w.write(row));
            assertTrue(e.getMessage().contains("row 1, column small"), e.getMessage());
            assertTrue(e.getMessage().contains("Precision (2)"), e.getMessage());
            row[2] = new BigDecimal("12345678.9");
            e = assertThrows(IllegalArgumentException.class, () -> w.write(row));
            assertTrue(e.getMessage().contains("Length (9"), e.getMessage());
            row[2] = new BigDecimal("1234567.10");
            w.write(row);
        }
        c = out("r.parquet");
        c.setDecimalOverflow(DecimalOverflow.ROUND);
        Path p;
        try (Writer w = new Writer(c)) {
            row[2] = new BigDecimal("12.345");
            w.write(row);
            p = w.path();
        }
        try (Reader r = new Reader(in(p))) {
            assertEquals(new BigDecimal("12.35"), r.next()[2]);
        }
    }

    @Test
    void anExistingFileIsKeptOrReplaced() throws IOException {
        Path f = dir.resolve("sales.parquet");
        Files.writeString(f, "keep me");
        assertEquals(dir.resolve("sales_1.parquet"), Writer.target(f, IfExists.NUMBERED, true));
        Files.writeString(dir.resolve("sales_1.parquet"), "and me");
        assertEquals(dir.resolve("sales_2.parquet"), Writer.target(f, IfExists.NUMBERED, true));
        assertThrows(IOException.class, () -> Writer.target(f, IfExists.ERROR, true));
        assertEquals(f, Writer.target(f, IfExists.REPLACE, true));
        assertFalse(Files.exists(f));
        Path noExt = dir.resolve("out");
        Files.writeString(noExt, "x");
        assertEquals(dir.resolve("out_1"), Writer.target(noExt, IfExists.NUMBERED, true));
        Path deep = dir.resolve("a/b/c.parquet");
        assertThrows(IOException.class, () -> Writer.target(deep, IfExists.NUMBERED, false));
        assertEquals(deep, Writer.target(deep, IfExists.NUMBERED, true));
        assertTrue(Files.isDirectory(dir.resolve("a/b")));

        OutputConfiguration c = out("sales.parquet");
        Files.writeString(f, "keep me");
        try (Writer w = new Writer(c)) {
            assertEquals(dir.resolve("sales_2.parquet"), w.path());
        }
        assertEquals("keep me", Files.readString(f));
    }

    @Test
    void datePatterns() {
        assertTrue(Writer.dateOnly("\"yyyy-MM-dd\""));
        assertTrue(Writer.dateOnly("dd/MM/yyyy"));
        assertTrue(Writer.dateOnly("yyyy-MM-dd'T'"));
        assertFalse(Writer.dateOnly("\"yyyy-MM-dd HH:mm:ss\""));
        assertFalse(Writer.dateOnly("yyyy-MM-dd'T'HH:mm"));
        assertFalse(Writer.dateOnly(""));
        assertFalse(Writer.dateOnly(null));
        assertFalse(Writer.dateOnly("hh a"));
    }

    @Test
    void decimalStorage() {
        assertEquals(1, Writer.bytesFor(2));
        assertEquals(4, Writer.bytesFor(9));
        assertEquals(8, Writer.bytesFor(18));
        assertEquals(9, Writer.bytesFor(19));
        assertEquals(16, Writer.bytesFor(38));
        assertArrayEquals(new byte[] {(byte) 0xFF, (byte) 0xFF, (byte) 0xFF}, Writer.fixed(java.math.BigInteger.valueOf(-1), 3));
        assertArrayEquals(new byte[] {0, 0, 1, 0}, Writer.fixed(java.math.BigInteger.valueOf(256), 4));
    }

    @Test
    void schemaChecks() {
        List<Column> s = new ArrayList<>(List.of(new Column("x", "id_BigDecimal").length(5).precision(6)));
        assertThrows(IllegalArgumentException.class, () -> Writer.columns(s));
        assertThrows(IllegalArgumentException.class, () -> Writer.columns(List.of(new Column("o", "id_Object"))));
        assertThrows(IllegalArgumentException.class, () -> Writer.columns(List.of(new Column("a", "id_String"), new Column("a", "id_Long"))));
        assertThrows(IllegalArgumentException.class, () -> Writer.columns(List.of()));
    }

    @Test
    void missingColumnsAndTypes() throws IOException {
        Path p;
        try (Writer w = new Writer(out("m.parquet"))) {
            Object[] row = new Object[15];
            row[0] = 7;
            row[1] = "seven";
            w.write(row);
            p = w.path();
        }
        InputConfiguration c = in(p);
        List<Column> s = new ArrayList<>(List.of(new Column("ID", "id_Long"), new Column("nope", "id_String")));
        c.setSchema(s);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> new Reader(c));
        assertTrue(e.getMessage().contains("no column nope"), e.getMessage());
        c.setMissingColumns(MissingColumns.EMPTY);
        try (Reader r = new Reader(c)) {
            Object[] row = r.next();
            assertEquals(7L, row[0]);
            assertNull(row[1]);
        }
        c.setSchema(List.of(new Column("name", "id_Integer")));
        try (Reader r = new Reader(c)) {
            e = assertThrows(IllegalArgumentException.class, r::next);
            assertTrue(e.getMessage().contains("row 1, column name: the file holds text"), e.getMessage());
        }
    }

    @Test
    void columnsFromTheFile() throws IOException {
        Path p;
        try (Writer w = new Writer(out("g.parquet"))) {
            p = w.path();
        }
        String json = ParquetColumns.columns(p.toString());
        assertTrue(json.contains("{\"name\":\"small\",\"type\":\"BigDecimal\",\"dbType\":\"DECIMAL(9,2)\",\"length\":9,\"precision\":2,\"nullable\":true}"), json);
        assertTrue(json.contains("{\"name\":\"day\",\"type\":\"Date\",\"dbType\":\"DATE\",\"pattern\":\"\\\"yyyy-MM-dd\\\"\",\"nullable\":true}"), json);
        assertTrue(json.contains("\"name\":\"Job Name\",\"type\":\"String\""), json);
        assertTrue(json.contains("\"name\":\"sh\",\"type\":\"Integer\",\"dbType\":\"INT(16)\""), json);
    }
}
