package com.pantondata.ophiron.components.parquet;

import java.io.Closeable;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import org.apache.hadoop.conf.Configuration;
import org.apache.parquet.column.ParquetProperties;
import org.apache.parquet.example.data.Group;
import org.apache.parquet.example.data.simple.SimpleGroupFactory;
import org.apache.parquet.hadoop.ParquetFileWriter;
import org.apache.parquet.hadoop.ParquetWriter;
import org.apache.parquet.hadoop.example.ExampleParquetWriter;
import org.apache.parquet.io.LocalOutputFile;
import org.apache.parquet.io.OutputFile;
import org.apache.parquet.io.api.Binary;
import org.apache.parquet.schema.LogicalTypeAnnotation;
import org.apache.parquet.schema.MessageType;
import org.apache.parquet.schema.PrimitiveType.PrimitiveTypeName;
import org.apache.parquet.schema.Type;
import org.apache.parquet.schema.Types;

/**
 * Writes rows to a Parquet file, one column per schema column (all optional, so empty values stay empty). Types:
 *
 * <pre>
 * String, Character   STRING                      Long            INT64
 * Integer             INT32                       Short, Byte     INT32 as INT(16) / INT(8)
 * Float, Double       FLOAT, DOUBLE               Boolean         BOOLEAN
 * BigDecimal          DECIMAL(Length, Precision): INT32 up to 9 digits, INT64 up to 18, else FIXED_LEN_BYTE_ARRAY;
 *                     Length empty: 38, Precision empty: 10
 * Date                DATE when its pattern has no time ("yyyy-MM-dd"), else TIMESTAMP (UTC, ms or µs)
 * byte[]              BINARY
 * </pre>
 *
 * A value that does not fit its column stops the job with a message naming the column and the row: nothing is rounded
 * (unless asked for decimals) or left out.
 */
final class Writer implements Closeable {

    static final int DEFAULT_DIGITS = 38;
    static final int DEFAULT_SCALE = 10;

    enum Kind { STRING, INT, SHORT, BYTE, LONG, FLOAT, DOUBLE, BOOLEAN, DECIMAL, DATE, TIMESTAMP, BYTES }

    /** A column as written: its kind, and for a decimal its digits, scale and storage. */
    record Out(Column column, String name, Kind kind, int digits, int scale, PrimitiveTypeName storage, int bytes) {}

    private final List<Out> columns;
    private final MessageType schema;
    private final ParquetWriter<Group> writer;
    private final SimpleGroupFactory groups;
    private final OutputConfiguration cfg;
    private final ZoneId zone = ZoneId.systemDefault();
    private final Path path;
    private final String name;
    private long rows;

    Writer(OutputConfiguration cfg) throws IOException {
        this(cfg, local(cfg), null);
    }

    private static Path local(OutputConfiguration cfg) throws IOException {
        return target(Path.of(required(cfg.getFile())), cfg.getIfExists(), cfg.isCreateFolder());
    }

    private Writer(OutputConfiguration cfg, Path local, String unused) throws IOException {
        this(cfg, new LocalOutputFile(local), local.toString(), local, cfg.getIfExists() == IfExists.REPLACE);
    }

    /** A writer of a file of any store (a cloud file, a part file of a partitioned write), replaced when it is there. */
    Writer(OutputConfiguration cfg, OutputFile out, String name) throws IOException {
        this(cfg, out, name, null, true);
    }

    private Writer(OutputConfiguration cfg, OutputFile out, String name, Path local, boolean overwrite) throws IOException {
        this.cfg = cfg;
        this.columns = columns(cfg.getSchema());
        this.schema = schema(columns, cfg.getTimestampUnit());
        this.path = local;
        this.name = name;
        ExampleParquetWriter.Builder b = ExampleParquetWriter.builder(out)
                .withConf(new Configuration(false))
                .withType(schema)
                .withCompressionCodec(cfg.getCompression().codec)
                .withWriteMode(overwrite ? ParquetFileWriter.Mode.OVERWRITE : ParquetFileWriter.Mode.CREATE)
                .withRowGroupSize((long) cfg.getRowGroupSizeMb() * 1024 * 1024)
                .withPageSize(cfg.getPageSizeKb() * 1024)
                .withDictionaryEncoding(cfg.isDictionary())
                .withWriterVersion(ParquetProperties.WriterVersion.PARQUET_1_0);
        this.writer = b.build();
        this.groups = new SimpleGroupFactory(schema);
    }

    /** The file as people know it (its path, or s3://...). */
    String name() {
        return name;
    }

    /** The file written (its numbered name when the one asked for was there already). */
    Path path() {
        return path;
    }

    long rows() {
        return rows;
    }

    MessageType schema() {
        return schema;
    }

    private static String required(String file) {
        if (file == null || file.isBlank()) throw new IllegalArgumentException("Parquet Output: fill in the file name.");
        return file;
    }

    /**
     * Where to write: the file asked for, or when it exists and is to be kept, the first free numbered name
     * (sales.parquet: sales_1.parquet, sales_2.parquet...). Its folder is made when asked.
     */
    static Path target(Path wanted, IfExists ifExists, boolean createFolder) throws IOException {
        Path file = wanted.toAbsolutePath().normalize();
        Path dir = file.getParent();
        if (dir != null && !Files.isDirectory(dir)) {
            if (!createFolder) throw new IOException("Parquet Output: the folder " + dir + " does not exist.");
            Files.createDirectories(dir);
        }
        if (Files.isDirectory(file)) throw new IOException("Parquet Output: " + file + " is a folder, not a file.");
        if (!Files.exists(file)) return file;
        switch (ifExists) {
            case ERROR -> throw new IOException("Parquet Output: the file " + file + " exists already.");
            case REPLACE -> {
                Files.delete(file);
                return file;
            }
            default -> {
                String name = file.getFileName().toString();
                int dot = name.lastIndexOf('.');
                String base = dot > 0 ? name.substring(0, dot) : name;
                String ext = dot > 0 ? name.substring(dot) : "";
                for (int i = 1; ; i++) {
                    Path p = file.resolveSibling(base + "_" + i + ext);
                    if (!Files.exists(p)) return p;
                }
            }
        }
    }

    /* ---------------- the schema ---------------- */

    static List<Out> columns(List<Column> cols) {
        if (cols == null || cols.isEmpty()) throw new IllegalArgumentException("Parquet Output: the schema has no columns.");
        List<Out> out = new ArrayList<>();
        java.util.Set<String> names = new java.util.HashSet<>();
        for (Column c : cols) {
            String name = c.fileName();
            if (!names.add(name)) throw new IllegalArgumentException("Parquet Output: two columns are named " + name + " in the file.");
            String t = c.javaType();
            out.add(switch (t) {
                case "String", "Character", "char" -> new Out(c, name, Kind.STRING, 0, 0, null, 0);
                case "Integer", "int" -> new Out(c, name, Kind.INT, 0, 0, null, 0);
                case "Short", "short" -> new Out(c, name, Kind.SHORT, 0, 0, null, 0);
                case "Byte", "byte" -> new Out(c, name, Kind.BYTE, 0, 0, null, 0);
                case "Long", "long" -> new Out(c, name, Kind.LONG, 0, 0, null, 0);
                case "Float", "float" -> new Out(c, name, Kind.FLOAT, 0, 0, null, 0);
                case "Double", "double" -> new Out(c, name, Kind.DOUBLE, 0, 0, null, 0);
                case "Boolean", "boolean" -> new Out(c, name, Kind.BOOLEAN, 0, 0, null, 0);
                case "BigDecimal" -> decimal(c, name);
                case "Date" -> new Out(c, name, dateOnly(c.getPattern()) ? Kind.DATE : Kind.TIMESTAMP, 0, 0, null, 0);
                case "byte[]" -> new Out(c, name, Kind.BYTES, 0, 0, null, 0);
                default -> throw new IllegalArgumentException("Parquet Output: the column " + c.getLabel() + " is of type " + t
                        + ", which a Parquet file cannot hold. Use String, a number, Boolean, BigDecimal, Date or byte[].");
            });
        }
        return out;
    }

    private static Out decimal(Column c, String name) {
        int digits = c.getLength() > 0 ? c.getLength() : DEFAULT_DIGITS;
        int scale = c.getPrecision() >= 0 ? c.getPrecision() : DEFAULT_SCALE;
        if (digits > DEFAULT_DIGITS) {
            throw new IllegalArgumentException("Parquet Output: the column " + c.getLabel() + " has a Length of " + digits + "; a decimal has at most 38 digits.");
        }
        if (scale > digits) {
            throw new IllegalArgumentException("Parquet Output: the column " + c.getLabel() + " has a Precision (" + scale
                    + ") greater than its Length (" + digits + "): Length counts all the digits, Precision those after the point.");
        }
        if (digits <= 9) return new Out(c, name, Kind.DECIMAL, digits, scale, PrimitiveTypeName.INT32, 4);
        if (digits <= 18) return new Out(c, name, Kind.DECIMAL, digits, scale, PrimitiveTypeName.INT64, 8);
        return new Out(c, name, Kind.DECIMAL, digits, scale, PrimitiveTypeName.FIXED_LEN_BYTE_ARRAY, bytesFor(digits));
    }

    /** The fewest bytes that hold every unscaled value of so many digits, with its sign. */
    static int bytesFor(int digits) {
        BigInteger max = BigInteger.TEN.pow(digits);
        for (int n = 1; ; n++) {
            if (BigInteger.TWO.pow(8 * n - 1).compareTo(max) >= 0) return n;
        }
    }

    /** Whether a date pattern has no time: no hours, minutes, seconds, fractions or AM/PM (quoted text aside). */
    static boolean dateOnly(String pattern) {
        if (pattern == null || pattern.isBlank()) return false;
        String p = pattern.strip();
        if (p.length() >= 2 && p.startsWith("\"") && p.endsWith("\"")) p = p.substring(1, p.length() - 1);
        p = p.replaceAll("'[^']*'", "");
        return !p.matches(".*[HhKkmsSaAnN].*");
    }

    static MessageType schema(List<Out> cols, TimestampUnit unit) {
        List<Type> fields = new ArrayList<>();
        for (Out o : cols) {
            fields.add(switch (o.kind()) {
                case STRING -> Types.optional(PrimitiveTypeName.BINARY).as(LogicalTypeAnnotation.stringType()).named(o.name());
                case INT -> Types.optional(PrimitiveTypeName.INT32).named(o.name());
                case SHORT -> Types.optional(PrimitiveTypeName.INT32).as(LogicalTypeAnnotation.intType(16, true)).named(o.name());
                case BYTE -> Types.optional(PrimitiveTypeName.INT32).as(LogicalTypeAnnotation.intType(8, true)).named(o.name());
                case LONG -> Types.optional(PrimitiveTypeName.INT64).named(o.name());
                case FLOAT -> Types.optional(PrimitiveTypeName.FLOAT).named(o.name());
                case DOUBLE -> Types.optional(PrimitiveTypeName.DOUBLE).named(o.name());
                case BOOLEAN -> Types.optional(PrimitiveTypeName.BOOLEAN).named(o.name());
                case DECIMAL -> {
                    var b = Types.optional(o.storage()).as(LogicalTypeAnnotation.decimalType(o.scale(), o.digits()));
                    yield o.storage() == PrimitiveTypeName.FIXED_LEN_BYTE_ARRAY ? b.length(o.bytes()).named(o.name()) : b.named(o.name());
                }
                case DATE -> Types.optional(PrimitiveTypeName.INT32).as(LogicalTypeAnnotation.dateType()).named(o.name());
                case TIMESTAMP -> Types.optional(PrimitiveTypeName.INT64)
                        .as(LogicalTypeAnnotation.timestampType(true, unit == TimestampUnit.MICROS ? LogicalTypeAnnotation.TimeUnit.MICROS : LogicalTypeAnnotation.TimeUnit.MILLIS))
                        .named(o.name());
                case BYTES -> Types.optional(PrimitiveTypeName.BINARY).named(o.name());
            });
        }
        return new MessageType("ophiron", fields);
    }

    /* ---------------- the rows ---------------- */

    /** One row: its values in the schema's order (null: empty). */
    void write(Object[] values) throws IOException {
        rows++;
        Group g = groups.newGroup();
        for (int i = 0; i < columns.size(); i++) {
            Object v = values[i];
            if (v == null) continue;
            Out o = columns.get(i);
            try {
                put(g, i, o, v);
            } catch (ArithmeticException | ClassCastException | IllegalArgumentException e) {
                throw new IllegalArgumentException("Parquet Output: row " + rows + ", column " + o.column().getLabel() + ": " + e.getMessage(), e);
            }
        }
        writer.write(g);
    }

    private void put(Group g, int i, Out o, Object v) {
        switch (o.kind()) {
            case STRING -> g.add(i, Binary.fromString(v instanceof byte[] b ? new String(b, StandardCharsets.UTF_8) : v.toString()));
            case INT -> g.add(i, Math.toIntExact(integral(v)));
            case SHORT -> g.add(i, inRange(integral(v), Short.MIN_VALUE, Short.MAX_VALUE, "Short"));
            case BYTE -> g.add(i, inRange(integral(v), Byte.MIN_VALUE, Byte.MAX_VALUE, "Byte"));
            case LONG -> g.add(i, integral(v));
            case FLOAT -> g.add(i, number(v).floatValue());
            case DOUBLE -> g.add(i, number(v).doubleValue());
            case BOOLEAN -> g.add(i, v instanceof Boolean b ? b : Boolean.parseBoolean(v.toString()));
            case DECIMAL -> {
                BigInteger unscaled = unscaled(decimal(v), o, cfg.getDecimalOverflow());
                switch (o.storage()) {
                    case INT32 -> g.add(i, unscaled.intValueExact());
                    case INT64 -> g.add(i, unscaled.longValueExact());
                    default -> g.add(i, Binary.fromConstantByteArray(fixed(unscaled, o.bytes())));
                }
            }
            case DATE -> g.add(i, (int) localDate(v, zone).toEpochDay());
            case TIMESTAMP -> {
                Instant t = instant(v, zone);
                g.add(i, cfg.getTimestampUnit() == TimestampUnit.MICROS ? ChronoUnit.MICROS.between(Instant.EPOCH, t) : t.toEpochMilli());
            }
            case BYTES -> g.add(i, Binary.fromConstantByteArray(v instanceof byte[] b ? b : v.toString().getBytes(StandardCharsets.UTF_8)));
        }
    }

    private static long integral(Object v) {
        if (v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte) return ((Number) v).longValue();
        if (v instanceof Character c) return c;
        BigDecimal d = decimal(v);
        try {
            return d.longValueExact();
        } catch (ArithmeticException e) {
            throw new ArithmeticException("the value " + d.toPlainString() + " is not a whole number that fits the column");
        }
    }

    private static int inRange(long v, int min, int max, String type) {
        if (v < min || v > max) throw new ArithmeticException("the value " + v + " does not fit a " + type);
        return (int) v;
    }

    private static Number number(Object v) {
        if (v instanceof Number n) return n;
        return new BigDecimal(v.toString().strip());
    }

    static BigDecimal decimal(Object v) {
        if (v instanceof BigDecimal d) return d;
        if (v instanceof BigInteger b) return new BigDecimal(b);
        if (v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte) return BigDecimal.valueOf(((Number) v).longValue());
        if (v instanceof Double d) {
            if (d.isNaN() || d.isInfinite()) throw new ArithmeticException("the value " + d + " is not a number");
            return BigDecimal.valueOf(d);
        }
        if (v instanceof Float f) {
            if (f.isNaN() || f.isInfinite()) throw new ArithmeticException("the value " + f + " is not a number");
            return new BigDecimal(f.toString());
        }
        try {
            return new BigDecimal(v.toString().strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("the value \"" + v + "\" is not a number");
        }
    }

    /** The decimal's unscaled value at the column's scale, checked against its digits. */
    static BigInteger unscaled(BigDecimal d, Out o, DecimalOverflow overflow) {
        BigDecimal s;
        try {
            s = d.setScale(o.scale(), RoundingMode.UNNECESSARY);
        } catch (ArithmeticException e) {
            if (overflow != DecimalOverflow.ROUND) {
                throw new ArithmeticException("the value " + d.toPlainString() + " has more digits after the point than the column's Precision ("
                        + o.scale() + "); raise the Precision, or choose to round in the Advanced settings");
            }
            s = d.setScale(o.scale(), RoundingMode.HALF_UP);
        }
        if (s.precision() > o.digits() && s.unscaledValue().signum() != 0) {
            throw new ArithmeticException("the value " + d.toPlainString() + " has more digits than the column's Length (" + o.digits()
                    + ", of which " + o.scale() + " after the point)");
        }
        return s.unscaledValue();
    }

    /** The unscaled value as so many big-endian bytes, sign-extended. */
    static byte[] fixed(BigInteger v, int n) {
        byte[] raw = v.toByteArray();
        byte[] out = new byte[n];
        byte fill = (byte) (v.signum() < 0 ? 0xFF : 0x00);
        int pad = n - raw.length;
        for (int i = 0; i < n; i++) out[i] = i < pad ? fill : raw[i - pad];
        return out;
    }

    static LocalDate localDate(Object v, ZoneId zone) {
        if (v instanceof LocalDate d) return d;
        if (v instanceof LocalDateTime t) return t.toLocalDate();
        return instant(v, zone).atZone(zone).toLocalDate();
    }

    static Instant instant(Object v, ZoneId zone) {
        if (v instanceof Instant i) return i;
        if (v instanceof Date d) return d.toInstant();
        if (v instanceof ZonedDateTime z) return z.toInstant();
        if (v instanceof OffsetDateTime o) return o.toInstant();
        if (v instanceof LocalDateTime t) return t.atZone(zone).toInstant();
        if (v instanceof LocalDate d) return d.atStartOfDay(zone).toInstant();
        if (v instanceof Long l) return Instant.ofEpochMilli(l);
        throw new IllegalArgumentException("the value " + v + " is not a date");
    }

    @Override
    public void close() throws IOException {
        writer.close();
    }
}
