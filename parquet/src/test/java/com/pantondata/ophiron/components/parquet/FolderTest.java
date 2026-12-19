package com.pantondata.ophiron.components.parquet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Folders on the Job Engine's disk: partitioned writes, folder reads, partition columns and the partition filter. */
class FolderTest {

    @TempDir
    Path dir;

    static List<Column> schema() {
        List<Column> s = new ArrayList<>();
        s.add(Rows.col("id", "Integer"));
        s.add(Rows.col("country", "String"));
        s.add(Rows.col("year", "Integer"));
        s.add(Rows.col("amount", "BigDecimal").length(10).precision(2));
        s.add(Rows.col("day", "Date").pattern("\"yyyy-MM-dd\""));
        return s;
    }

    static Date day(int y, int m, int d) {
        return Date.from(LocalDate.of(y, m, d).atStartOfDay(ZoneId.systemDefault()).toInstant());
    }

    /** 12 rows: SE, NO, DK in turn; 2025 for the first 6, 2026 after. */
    static List<Object[]> sales() {
        String[] countries = {"SE", "NO", "DK"};
        List<Object[]> rows = new ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            rows.add(new Object[] {i, countries[(i - 1) % 3], i <= 6 ? 2025 : 2026, new BigDecimal(i + ".50"), day(2025, 1, i)});
        }
        return rows;
    }

    OutputConfiguration partitioned(String folder, String... columns) {
        OutputConfiguration c = new OutputConfiguration();
        c.setFile(dir.resolve(folder).toString());
        c.setWrite(WriteMode.PARTITIONED);
        c.setPartitionColumns(List.of(columns));
        c.setSchema(schema());
        return c;
    }

    InputConfiguration folder(String folder, List<Column> schema) {
        InputConfiguration c = new InputConfiguration();
        c.setFile(dir.resolve(folder).toString());
        c.setRead(ReadMode.FOLDER);
        c.setSchema(schema);
        return c;
    }

    Set<String> files(String folder) throws IOException {
        try (Stream<Path> s = Files.walk(dir.resolve(folder))) {
            return s.filter(Files::isRegularFile).map(p -> dir.resolve(folder).relativize(p).toString().replace('\\', '/')).collect(Collectors.toCollection(TreeSet::new));
        }
    }

    @Test
    void partitionedWriteKeepsTheColumnsInTheFiles() throws IOException {
        OutputConfiguration out = partitioned("sales", "country", "year");
        out.setRowsPerFile(1);
        int n = Rows.write(out, sales());
        assertEquals(12, n);
        Set<String> f = files("sales");
        assertEquals(12, f.size());
        assertTrue(f.stream().allMatch(p -> p.matches("country=(SE|NO|DK)/year=(2025|2026)/part-\\d{8}T\\d{6}-[0-9a-f]{8}-\\d{5}\\.parquet")), f.toString());
        // a part file read on its own still has the partition columns
        String one = f.stream().filter(p -> p.startsWith("country=NO/year=2026/")).findFirst().orElseThrow();
        InputConfiguration c = new InputConfiguration();
        c.setFile(dir.resolve("sales").resolve(one).toString());
        c.setSchema(schema());
        List<Object[]> rows = Rows.read(c).rows();
        assertEquals(1, rows.size());
        assertEquals("NO", rows.get(0)[1]);
        assertEquals(2026, rows.get(0)[2]);
    }

    @Test
    void rowsPerFileAndOpenPartitions() throws IOException {
        OutputConfiguration out = partitioned("sales", "country");
        out.setRowsPerFile(3);
        assertEquals(6, Rows.write(out, sales())); // 4 rows per country: a file of 3, then one of 1
    }

    @Test
    void readsAFolderWithPartitionsAndAFilter() throws IOException {
        OutputConfiguration out = partitioned("sales", "country", "year");
        out.setMaxOpenPartitions(1); // each change of partition closes a file: many small files, every row still there
        int files = Rows.write(out, sales());
        assertEquals(12, files);
        Rows.Read all = Rows.read(folder("sales", schema()));
        assertEquals(12, all.rows().size());
        assertEquals(12, all.files());
        assertEquals(Set.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12), all.rows().stream().map(r -> (Integer) r[0]).collect(Collectors.toSet()));
        assertEquals(day(2025, 1, 3), all.rows().stream().filter(r -> r[0].equals(3)).findFirst().orElseThrow()[4]);

        InputConfiguration f = folder("sales", schema());
        f.setPartitionFilter(List.of(new PartitionFilter("country", "SE, NO"), new PartitionFilter("year", "2025")));
        Rows.Read some = Rows.read(f);
        assertEquals(Set.of(1, 2, 4, 5), some.rows().stream().map(r -> (Integer) r[0]).collect(Collectors.toSet()));
        assertEquals(4, some.files());
    }

    @Test
    void folderValuesFillColumnsTheFilesDoNotHold() throws IOException {
        // files as Spark and Hive write them: the partition columns only in the folder names
        List<Column> plain = List.of(Rows.col("id", "Integer"), Rows.col("amount", "BigDecimal").length(10).precision(2));
        write(dir.resolve("lake/country=FI/year=2024/a.parquet"), plain, new Object[] {1, new BigDecimal("1.00")});
        write(dir.resolve("lake/country=a%2Fb%3Ac/year=__HIVE_DEFAULT_PARTITION__/b.parquet"), plain, new Object[] {2, new BigDecimal("2.00")});
        // a file that holds the column itself: its own value comes first
        write(dir.resolve("lake/country=XX/year=2024/c.parquet"), schema(), new Object[] {3, "SE", 2023, new BigDecimal("3.00"), day(2025, 2, 1)});
        // skipped: names starting with _ or ., and files the mask leaves out
        Files.writeString(dir.resolve("lake/_SUCCESS"), "");
        Files.writeString(dir.resolve("lake/country=FI/year=2024/.a.parquet.crc"), "x");
        Files.writeString(dir.resolve("lake/country=FI/year=2024/notes.txt"), "x");
        Files.createDirectories(dir.resolve("lake/_temporary/0"));
        write(dir.resolve("lake/_temporary/0/d.parquet"), plain, new Object[] {4, new BigDecimal("4.00")});

        InputConfiguration in = folder("lake", schema());
        in.setMissingColumns(MissingColumns.EMPTY); // day is in no folder
        Map<Integer, Object[]> byId = Rows.read(in).rows().stream().collect(Collectors.toMap(r -> (Integer) r[0], r -> r));
        assertEquals(Set.of(1, 2, 3), byId.keySet());
        assertEquals("FI", byId.get(1)[1]);
        assertEquals(2024, byId.get(1)[2]);
        assertEquals("a/b:c", byId.get(2)[1]);
        assertNull(byId.get(2)[2]);
        assertEquals("SE", byId.get(3)[1]);
        assertEquals(2023, byId.get(3)[2]);

        // without "Partition folders as columns", the columns are missing
        InputConfiguration off = folder("lake", schema());
        off.setPartitionFolders(false);
        off.setIncludeSubfolders(true);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Rows.read(off));
        assertTrue(e.getMessage().contains("has no column country"), e.getMessage());

        // a folder value that does not fit its column stops the job, naming the file
        write(dir.resolve("bad/year=soon/a.parquet"), plain, new Object[] {1, new BigDecimal("1.00")});
        InputConfiguration bad = folder("bad", List.of(Rows.col("id", "Integer"), Rows.col("year", "Integer")));
        e = assertThrows(IllegalArgumentException.class, () -> Rows.read(bad));
        assertTrue(e.getMessage().contains("soon") && e.getMessage().contains("a.parquet"), e.getMessage());
    }

    @Test
    void maskAndSubfolders() throws IOException {
        List<Column> plain = List.of(Rows.col("id", "Integer"));
        write(dir.resolve("m/top.parquet"), plain, new Object[] {1});
        write(dir.resolve("m/sub/deep.parquet"), plain, new Object[] {2});
        write(dir.resolve("m/other.parq"), plain, new Object[] {3});
        InputConfiguration in = folder("m", plain);
        assertEquals(2, Rows.read(in).rows().size());
        in.setIncludeSubfolders(false);
        assertEquals(1, Rows.read(in).rows().size());
        in.setFileMask("*.parq");
        assertEquals(3, (Integer) Rows.read(in).rows().get(0)[0]);
        // an empty folder: no rows; a folder that is not there: an error
        Files.createDirectories(dir.resolve("empty"));
        assertEquals(0, Rows.read(folder("empty", plain)).rows().size());
        assertThrows(IOException.class, () -> Rows.read(folder("nowhere", plain)));
    }

    @Test
    void existingData() throws IOException {
        Rows.write(partitioned("sales", "country"), sales());
        Set<String> first = files("sales");
        assertEquals(3, first.size());

        // Stop with an error
        OutputConfiguration stop = partitioned("sales", "country");
        stop.setExistingData(ExistingData.ERROR);
        IOException e = assertThrows(IOException.class, () -> Rows.write(stop, sales()));
        assertTrue(e.getMessage().contains("holds files already"), e.getMessage());

        // Add new files: the old ones stay
        Rows.write(partitioned("sales", "country"), sales());
        assertEquals(6, files("sales").size());

        // Replace the partitions written: only SE's
        OutputConfiguration replace = partitioned("sales", "country");
        replace.setExistingData(ExistingData.REPLACE);
        Rows.write(replace, sales().stream().filter(r -> r[1].equals("SE")).toList());
        Set<String> after = files("sales");
        assertEquals(1, after.stream().filter(p -> p.startsWith("country=SE/")).count());
        assertEquals(2, after.stream().filter(p -> p.startsWith("country=NO/")).count());
        assertEquals(4, Rows.read(folder("sales", schema())).rows().stream().filter(r -> r[1].equals("SE")).count());
    }

    @Test
    void anErrorLeavesNoFilesOfTheRun() throws IOException {
        OutputConfiguration out = partitioned("sales", "country");
        out.setRowsPerFile(1);
        Rows.write(partitioned("sales", "country"), sales());
        Set<String> before = files("sales");
        try (Store store = new LocalStore()) {
            Outputs o = Outputs.of(out, store);
            for (Object[] r : sales()) o.write(r);
            o.abort();
        }
        assertEquals(before, files("sales"));
    }

    @Test
    void partitionColumnsMustBeInTheSchema() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Rows.write(partitioned("x", "region"), sales()));
        assertTrue(e.getMessage().contains("partition column region is not in the schema"), e.getMessage());
    }

    @Test
    void folderNames() {
        assertEquals("a%2Fb%3Ac%3D%25", Partitions.escape("a/b:c=%"));
        assertEquals("a/b:c=%", Partitions.unescape("a%2Fb%3Ac%3D%25"));
        assertEquals("100%", Partitions.unescape("100%"));
        Column d = Rows.col("day", "Date").pattern("\"yyyy-MM-dd\"");
        assertEquals("2025-01-03", Partitions.folderValue(day(2025, 1, 3), d, ZoneId.systemDefault()));
        assertEquals(day(2025, 1, 3), Partitions.typed("2025-01-03", d, ZoneId.systemDefault()));
        assertEquals(Partitions.DEFAULT_PARTITION, Partitions.folderValue(null, Rows.col("c", "String"), ZoneId.systemDefault()));
        assertEquals(Partitions.DEFAULT_PARTITION, Partitions.folderValue("", Rows.col("c", "String"), ZoneId.systemDefault()));
        assertNull(Partitions.typed(Partitions.DEFAULT_PARTITION, Rows.col("c", "Integer"), ZoneId.systemDefault()));
        assertEquals(new BigDecimal("12.50"), Partitions.typed("12.50", Rows.col("a", "BigDecimal"), ZoneId.systemDefault()));
        assertEquals("12.50", Partitions.folderValue(new BigDecimal("12.50"), Rows.col("a", "BigDecimal"), ZoneId.systemDefault()));
    }

    static void write(Path file, List<Column> schema, Object[]... rows) throws IOException {
        Files.createDirectories(file.getParent());
        OutputConfiguration c = new OutputConfiguration();
        c.setFile(file.toString());
        c.setSchema(schema);
        try (Writer w = new Writer(c)) {
            for (Object[] r : rows) w.write(r);
        }
    }
}
