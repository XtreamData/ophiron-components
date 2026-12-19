package com.pantondata.ophiron.components.parquet;

import java.io.Closeable;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.hadoop.conf.Configuration;
import org.apache.parquet.example.data.Group;
import org.apache.parquet.hadoop.ParquetFileReader;
import org.apache.parquet.hadoop.ParquetReader;
import org.apache.parquet.hadoop.api.InitContext;
import org.apache.parquet.hadoop.api.ReadSupport;
import org.apache.parquet.hadoop.example.GroupReadSupport;
import org.apache.parquet.io.InputFile;
import org.apache.parquet.io.LocalInputFile;
import org.apache.parquet.io.api.Binary;
import org.apache.parquet.schema.LogicalTypeAnnotation;
import org.apache.parquet.schema.LogicalTypeAnnotation.DecimalLogicalTypeAnnotation;
import org.apache.parquet.schema.LogicalTypeAnnotation.IntLogicalTypeAnnotation;
import org.apache.parquet.schema.LogicalTypeAnnotation.TimeLogicalTypeAnnotation;
import org.apache.parquet.schema.LogicalTypeAnnotation.TimestampLogicalTypeAnnotation;
import org.apache.parquet.schema.MessageType;
import org.apache.parquet.schema.PrimitiveType;
import org.apache.parquet.schema.Type;

/**
 * Reads a Parquet file's rows into the schema's columns, found in the file by name (the DB column name when the column
 * has one; case is ignored when only one file column matches). Every Parquet type is read, decimals exactly; a value
 * that cannot go into its column's type stops the job with a message naming the column and the row.
 */
final class Reader implements Closeable {

    /** A schema column and the file column it is read from (-1: not in the file). */
    record In(Column column, int field, Type type) {}

    private final List<In> columns;
    private final ParquetReader<Group> reader;
    private final ZoneId zone = ZoneId.systemDefault();
    private final NestedColumns nested;
    private final Path path;
    private final String name;
    /** Per schema column: a value from the file's partition folders, for a column the file does not hold. */
    private final Object[] constants;
    private long rows;

    Reader(InputConfiguration cfg) throws IOException {
        this(cfg, local(cfg.getFile()), null, Map.of());
    }

    private static Path local(String file) throws IOException {
        if (file == null || file.isBlank()) throw new IllegalArgumentException("Parquet Input: fill in the file name.");
        Path p = Path.of(file).toAbsolutePath().normalize();
        if (!Files.isRegularFile(p)) throw new IOException("Parquet Input: there is no file " + p + ".");
        return p;
    }

    private Reader(InputConfiguration cfg, Path local, String unused, Map<String, String> partitions) throws IOException {
        this(cfg, new LocalInputFile(local), local.toString(), partitions, local);
    }

    /**
     * A reader of one file of any store. A schema column the file does not hold is filled from the file's partition
     * folders (column=value) when one has its name; the file's own value always comes first.
     */
    Reader(InputConfiguration cfg, InputFile file, String name, Map<String, String> partitions) throws IOException {
        this(cfg, file, name, partitions, null);
    }

    private Reader(InputConfiguration cfg, InputFile file, String name, Map<String, String> partitions, Path local) throws IOException {
        this.path = local;
        this.name = name;
        this.nested = cfg.getNestedColumns();
        MessageType fileSchema = fileSchema(file, name);
        List<Column> cols = cfg.getSchema();
        if (cols == null || cols.isEmpty()) throw new IllegalArgumentException("Parquet Input: the schema has no columns.");
        // only the columns the schema reads (projection)
        List<Type> wanted = new ArrayList<>();
        List<Column> missing = new ArrayList<>();
        List<Type> found = new ArrayList<>();
        this.constants = new Object[cols.size()];
        for (int i = 0; i < cols.size(); i++) {
            Column c = cols.get(i);
            Type t = find(fileSchema, c.fileName());
            if (t == null) {
                found.add(null);
                if (partitions != null && Partitions.has(partitions, c.fileName())) {
                    try {
                        constants[i] = Partitions.typed(Partitions.valueFor(partitions, c.fileName()), c, zone);
                    } catch (IllegalArgumentException e) {
                        throw new IllegalArgumentException("Parquet Input: " + name + ": " + e.getMessage(), e);
                    }
                } else {
                    missing.add(c);
                }
                continue;
            }
            check(c, t, nested);
            found.add(t);
            if (!wanted.contains(t)) wanted.add(t);
        }
        if (!missing.isEmpty() && cfg.getMissingColumns() == MissingColumns.ERROR) {
            throw new IllegalArgumentException("Parquet Input: the file " + name + " has no column "
                    + String.join(", ", missing.stream().map(Column::fileName).toList()) + ". Its columns: "
                    + String.join(", ", fileSchema.getFields().stream().map(Type::getName).toList())
                    + ". (Missing columns, in the Basic settings, can give them an empty value instead.)");
        }
        MessageType projection = new MessageType(fileSchema.getName(), wanted);
        this.columns = new ArrayList<>();
        for (int i = 0; i < cols.size(); i++) {
            Type t = found.get(i);
            columns.add(new In(cols.get(i), t == null ? -1 : projection.getFieldIndex(t.getName()), t));
        }
        this.reader = new Builder(file, projection).withConf(new Configuration(false)).build();
    }

    /** The file as people know it (its path, or s3://...). */
    String name() {
        return name;
    }

    Path path() {
        return path;
    }

    long rows() {
        return rows;
    }

    List<In> columns() {
        return columns;
    }

    static MessageType fileSchema(Path path) throws IOException {
        return fileSchema(new LocalInputFile(path), path.toString());
    }

    static MessageType fileSchema(InputFile file, String name) throws IOException {
        try (ParquetFileReader r = ParquetFileReader.open(file)) {
            return r.getFooter().getFileMetaData().getSchema();
        } catch (RuntimeException e) {
            throw new IOException("The file " + name + " is not a Parquet file, or it is damaged.", e);
        }
    }

    /** The file's column of this name: the same name, or else the only one of the name in another case. */
    static Type find(MessageType schema, String name) {
        if (schema.containsField(name)) return schema.getType(name);
        Type only = null;
        for (Type t : schema.getFields()) {
            if (t.getName().equalsIgnoreCase(name)) {
                if (only != null) return null;
                only = t;
            }
        }
        return only;
    }

    /** Whether a file column can be read into the schema column at all; what each value becomes is checked row by row. */
    static void check(Column c, Type t, NestedColumns nested) {
        if (t.isPrimitive() && !t.isRepetition(Type.Repetition.REPEATED)) {
            String jt = c.javaType();
            if (jt.equals("Object") || jt.equals("List") || jt.equals("Document") || jt.equals("Dynamic")) {
                throw new IllegalArgumentException("Parquet Input: the column " + c.getLabel() + " is of type " + jt
                        + ", which this component cannot fill. Use String, a number, Boolean, BigDecimal, Date or byte[].");
            }
            return;
        }
        if (nested != NestedColumns.JSON) {
            throw new IllegalArgumentException("Parquet Input: the file column " + t.getName() + " is nested (a list, a map or a structure). Choose"
                    + " \"Read them as JSON text\" for Nested columns in the Advanced settings, with a String column, or leave it out of the schema.");
        }
        if (!c.javaType().equals("String") && !c.javaType().equals("Object")) {
            throw new IllegalArgumentException("Parquet Input: the file column " + t.getName() + " is nested; it is read as JSON text, so its column "
                    + c.getLabel() + " must be a String.");
        }
    }

    /** The next row, as the schema's values (null: empty, or the end of the file: then null itself). */
    Object[] next() throws IOException {
        Group g = reader.read();
        if (g == null) return null;
        rows++;
        Object[] out = new Object[columns.size()];
        for (int i = 0; i < columns.size(); i++) {
            In in = columns.get(i);
            if (in.field() < 0) {
                out[i] = constants[i];
                continue;
            }
            try {
                if (!in.type().isPrimitive() || in.type().isRepetition(Type.Repetition.REPEATED)) {
                    out[i] = Json.field(g, in.field(), zone);
                    continue;
                }
                if (g.getFieldRepetitionCount(in.field()) == 0) continue;
                Object v = natural(g, in.field(), in.type().asPrimitiveType());
                out[i] = convert(v, in.column(), zone);
            } catch (ArithmeticException | IllegalArgumentException e) {
                throw new IllegalArgumentException("Parquet Input: " + name + ", row " + rows + ", column " + in.column().getLabel() + ": " + e.getMessage(), e);
            }
        }
        return out;
    }

    /* ---------------- values ---------------- */

    /**
     * A value as its Parquet type says: Boolean, Integer, Long, Float, Double, BigDecimal (decimals, unsigned 64-bit),
     * String, byte[], LocalDate, Instant (timestamps in UTC, INT96), LocalDateTime (local timestamps), LocalTime.
     */
    static Object natural(Group g, int field, PrimitiveType p) {
        return natural(g, field, 0, p);
    }

    /** The value at this index of a (repeated) field. */
    static Object natural(Group g, int field, int index, PrimitiveType p) {
        LogicalTypeAnnotation lt = p.getLogicalTypeAnnotation();
        switch (p.getPrimitiveTypeName()) {
            case BOOLEAN:
                return g.getBoolean(field, index);
            case FLOAT:
                return g.getFloat(field, index);
            case DOUBLE:
                return g.getDouble(field, index);
            case INT32: {
                int v = g.getInteger(field, index);
                if (lt instanceof DecimalLogicalTypeAnnotation d) return BigDecimal.valueOf(v, d.getScale());
                if (lt instanceof LogicalTypeAnnotation.DateLogicalTypeAnnotation) return LocalDate.ofEpochDay(v);
                if (lt instanceof TimeLogicalTypeAnnotation) return LocalTime.ofNanoOfDay(v * 1_000_000L);
                if (lt instanceof IntLogicalTypeAnnotation i && !i.isSigned()) return Integer.toUnsignedLong(v);
                return v;
            }
            case INT64: {
                long v = g.getLong(field, index);
                if (lt instanceof DecimalLogicalTypeAnnotation d) return BigDecimal.valueOf(v, d.getScale());
                if (lt instanceof TimestampLogicalTypeAnnotation ts) {
                    Instant at = switch (ts.getUnit()) {
                        case MILLIS -> Instant.ofEpochMilli(v);
                        case MICROS -> Instant.ofEpochSecond(Math.floorDiv(v, 1_000_000L), Math.floorMod(v, 1_000_000L) * 1000);
                        case NANOS -> Instant.ofEpochSecond(Math.floorDiv(v, 1_000_000_000L), Math.floorMod(v, 1_000_000_000L));
                    };
                    return ts.isAdjustedToUTC() ? at : LocalDateTime.ofInstant(at, ZoneOffset.UTC);
                }
                if (lt instanceof TimeLogicalTypeAnnotation t) {
                    return LocalTime.ofNanoOfDay(t.getUnit() == LogicalTypeAnnotation.TimeUnit.MICROS ? v * 1000 : v);
                }
                if (lt instanceof IntLogicalTypeAnnotation i && !i.isSigned()) return new BigDecimal(new BigInteger(Long.toUnsignedString(v)));
                return v;
            }
            case INT96:
                return int96(g.getInt96(field, index));
            case BINARY:
            case FIXED_LEN_BYTE_ARRAY: {
                Binary b = g.getBinary(field, index);
                if (lt instanceof DecimalLogicalTypeAnnotation d) return new BigDecimal(new BigInteger(b.getBytes()), d.getScale());
                if (lt instanceof LogicalTypeAnnotation.UUIDLogicalTypeAnnotation) {
                    ByteBuffer bb = ByteBuffer.wrap(b.getBytes());
                    return new UUID(bb.getLong(), bb.getLong()).toString();
                }
                if (lt instanceof LogicalTypeAnnotation.StringLogicalTypeAnnotation || lt instanceof LogicalTypeAnnotation.EnumLogicalTypeAnnotation
                        || lt instanceof LogicalTypeAnnotation.JsonLogicalTypeAnnotation) {
                    return b.toStringUsingUTF8();
                }
                return b.getBytes();
            }
            default:
                throw new IllegalArgumentException("the Parquet type " + p.getPrimitiveTypeName() + " is not known");
        }
    }

    /** An INT96 timestamp (Impala, Hive, older Spark): nanoseconds of the day, then the Julian day, little-endian. */
    static Instant int96(Binary b) {
        ByteBuffer bb = ByteBuffer.wrap(b.getBytes()).order(ByteOrder.LITTLE_ENDIAN);
        long nanos = bb.getLong();
        int julianDay = bb.getInt();
        long epochDay = julianDay - 2_440_588L;
        return Instant.ofEpochSecond(epochDay * 86_400L, 0).plusNanos(nanos);
    }

    /** The value as the schema column's type. */
    static Object convert(Object v, Column c, ZoneId zone) {
        String t = c.javaType();
        switch (t) {
            case "String":
            case "Character":
            case "char":
                return text(v);
            case "Integer":
            case "int":
                return Math.toIntExact(whole(v, "Integer"));
            case "Short":
            case "short":
                return (short) inRange(whole(v, "Short"), Short.MIN_VALUE, Short.MAX_VALUE, "Short");
            case "Byte":
            case "byte":
                return (byte) inRange(whole(v, "Byte"), Byte.MIN_VALUE, Byte.MAX_VALUE, "Byte");
            case "Long":
            case "long":
                return whole(v, "Long");
            case "Float":
            case "float":
                return number(v, "Float").floatValue();
            case "Double":
            case "double":
                return number(v, "Double").doubleValue();
            case "BigDecimal":
                return v instanceof BigDecimal d ? d : Writer.decimal(number(v, "BigDecimal"));
            case "Boolean":
            case "boolean":
                if (v instanceof Boolean b) return b;
                throw mismatch(v, t);
            case "Date":
                if (v instanceof LocalDate d) return Date.from(d.atStartOfDay(zone).toInstant());
                if (v instanceof Instant i) return Date.from(i);
                if (v instanceof LocalDateTime l) return Date.from(l.atZone(zone).toInstant());
                throw mismatch(v, t);
            case "byte[]":
                if (v instanceof byte[] b) return b;
                if (v instanceof String s) return s.getBytes(StandardCharsets.UTF_8);
                throw mismatch(v, t);
            default:
                throw new IllegalArgumentException("a column of type " + t + " cannot be filled from a Parquet file");
        }
    }

    private static String text(Object v) {
        if (v instanceof byte[] b) return new String(b, StandardCharsets.UTF_8);
        if (v instanceof BigDecimal d) return d.toPlainString();
        return v.toString();
    }

    private static long whole(Object v, String type) {
        if (v instanceof Integer || v instanceof Long) return ((Number) v).longValue();
        if (v instanceof BigDecimal d) {
            try {
                return d.longValueExact();
            } catch (ArithmeticException e) {
                throw new ArithmeticException("the value " + d.toPlainString() + " does not fit a " + type);
            }
        }
        if (v instanceof Float || v instanceof Double) {
            double d = ((Number) v).doubleValue();
            if (d == Math.rint(d) && Math.abs(d) < 9.2e18) return (long) d;
            throw new ArithmeticException("the value " + v + " is not a whole number, so it does not fit a " + type);
        }
        throw mismatch(v, type);
    }

    private static long inRange(long v, long min, long max, String type) {
        if (v < min || v > max) throw new ArithmeticException("the value " + v + " does not fit a " + type);
        return v;
    }

    private static Number number(Object v, String type) {
        if (v instanceof Number n) return n;
        throw mismatch(v, type);
    }

    private static IllegalArgumentException mismatch(Object v, String type) {
        String what = v instanceof byte[] ? "binary data" : v instanceof String ? "text" : v instanceof LocalDate ? "a date"
                : v instanceof Instant || v instanceof LocalDateTime ? "a timestamp" : v instanceof LocalTime ? "a time of day"
                : v instanceof Boolean ? "a boolean" : "a number";
        return new IllegalArgumentException("the file holds " + what + " here, which does not go into a " + type
                + " column. Change the column's type (Read columns from file shows the file's types).");
    }

    @Override
    public void close() throws IOException {
        reader.close();
    }

    /**
     * A Group reader of a local file, of the columns asked for only (ParquetReader's builder for an InputFile is
     * protected; the projection is given as a schema, as names with spaces cannot be written in the text form).
     */
    private static final class Builder extends ParquetReader.Builder<Group> {
        private final MessageType projection;

        Builder(InputFile file, MessageType projection) {
            super(file);
            this.projection = projection;
        }

        @Override
        protected ReadSupport<Group> getReadSupport() {
            return new GroupReadSupport() {
                @Override
                public ReadContext init(InitContext context) {
                    return new ReadContext(projection);
                }
            };
        }
    }

}
