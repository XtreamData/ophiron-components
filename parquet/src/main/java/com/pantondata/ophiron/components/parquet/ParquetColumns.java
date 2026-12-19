package com.pantondata.ophiron.components.parquet;

import java.io.IOException;
import java.nio.file.Path;
import org.apache.parquet.schema.LogicalTypeAnnotation;
import org.apache.parquet.schema.LogicalTypeAnnotation.DecimalLogicalTypeAnnotation;
import org.apache.parquet.schema.LogicalTypeAnnotation.IntLogicalTypeAnnotation;
import org.apache.parquet.schema.LogicalTypeAnnotation.TimestampLogicalTypeAnnotation;
import org.apache.parquet.schema.MessageType;
import org.apache.parquet.schema.PrimitiveType;
import org.apache.parquet.schema.Type;

/**
 * Read columns from file (Parquet Input): a Parquet file's columns as schema columns, from its footer only. The build
 * service calls {@link #columns(String)} with the package's libraries; the answer is JSON:
 *
 * <pre>
 * [{"name", "type": "BigDecimal", "dbType": "DECIMAL(10,2)", "length"?, "precision"?, "pattern"?, "nullable", "comment"?}]
 * </pre>
 */
public final class ParquetColumns {

    private ParquetColumns() {}

    public static String columns(String file) throws IOException {
        MessageType schema = Reader.fileSchema(Path.of(file));
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (Type t : schema.getFields()) {
            if (!first) sb.append(',');
            first = false;
            column(sb, t);
        }
        return sb.append(']').toString();
    }

    private static void column(StringBuilder sb, Type t) {
        String type, dbType, pattern = null, comment = null;
        Integer length = null, precision = null;
        boolean nullable = !t.isRepetition(Type.Repetition.REQUIRED);
        if (!t.isPrimitive() || t.isRepetition(Type.Repetition.REPEATED)) {
            LogicalTypeAnnotation lt = t.getLogicalTypeAnnotation();
            dbType = lt instanceof LogicalTypeAnnotation.ListLogicalTypeAnnotation || t.isRepetition(Type.Repetition.REPEATED) ? "LIST"
                    : lt instanceof LogicalTypeAnnotation.MapLogicalTypeAnnotation ? "MAP" : "STRUCT";
            type = "String";
            comment = "Nested: read as JSON text (Advanced settings, Nested columns)";
        } else {
            PrimitiveType p = t.asPrimitiveType();
            LogicalTypeAnnotation lt = p.getLogicalTypeAnnotation();
            dbType = p.getPrimitiveTypeName().name();
            switch (p.getPrimitiveTypeName()) {
                case BOOLEAN -> type = "Boolean";
                case FLOAT -> type = "Float";
                case DOUBLE -> type = "Double";
                case INT96 -> {
                    type = "Date";
                    pattern = "yyyy-MM-dd HH:mm:ss";
                }
                case INT32, INT64, BINARY, FIXED_LEN_BYTE_ARRAY -> {
                    if (lt instanceof DecimalLogicalTypeAnnotation d) {
                        type = "BigDecimal";
                        length = d.getPrecision();
                        precision = d.getScale();
                        dbType = "DECIMAL(" + d.getPrecision() + "," + d.getScale() + ")";
                    } else if (lt instanceof LogicalTypeAnnotation.DateLogicalTypeAnnotation) {
                        type = "Date";
                        pattern = "yyyy-MM-dd";
                        dbType = "DATE";
                    } else if (lt instanceof TimestampLogicalTypeAnnotation ts) {
                        type = "Date";
                        pattern = ts.getUnit() == LogicalTypeAnnotation.TimeUnit.MILLIS ? "yyyy-MM-dd HH:mm:ss.SSS" : "yyyy-MM-dd HH:mm:ss";
                        dbType = "TIMESTAMP(" + ts.getUnit() + (ts.isAdjustedToUTC() ? ", UTC" : "") + ")";
                    } else if (lt instanceof LogicalTypeAnnotation.TimeLogicalTypeAnnotation tm) {
                        type = "String";
                        dbType = "TIME(" + tm.getUnit() + ")";
                    } else if (lt instanceof IntLogicalTypeAnnotation i) {
                        dbType = (i.isSigned() ? "INT(" : "UINT(") + i.getBitWidth() + ")";
                        if (i.getBitWidth() == 64 && !i.isSigned()) {
                            type = "BigDecimal";
                            length = 20;
                            precision = 0;
                        } else {
                            type = i.getBitWidth() == 64 || (i.getBitWidth() == 32 && !i.isSigned()) ? "Long" : "Integer";
                        }
                    } else if (p.getPrimitiveTypeName() == PrimitiveType.PrimitiveTypeName.INT32) {
                        type = "Integer";
                    } else if (p.getPrimitiveTypeName() == PrimitiveType.PrimitiveTypeName.INT64) {
                        type = "Long";
                    } else if (lt instanceof LogicalTypeAnnotation.StringLogicalTypeAnnotation || lt instanceof LogicalTypeAnnotation.EnumLogicalTypeAnnotation
                            || lt instanceof LogicalTypeAnnotation.JsonLogicalTypeAnnotation || lt instanceof LogicalTypeAnnotation.UUIDLogicalTypeAnnotation) {
                        type = "String";
                        dbType = lt instanceof LogicalTypeAnnotation.StringLogicalTypeAnnotation ? "STRING" : lt.toString();
                    } else if (p.getPrimitiveTypeName() == PrimitiveType.PrimitiveTypeName.BINARY) {
                        // binary without a type: text, as Hive and Impala wrote it (change it to byte[] for binary data)
                        type = "String";
                    } else {
                        type = "byte[]";
                        dbType = "FIXED_LEN_BYTE_ARRAY(" + p.getTypeLength() + ")";
                    }
                }
                default -> type = "String";
            }
        }
        sb.append("{\"name\":");
        Json.string(sb, t.getName());
        sb.append(",\"type\":");
        Json.string(sb, type);
        sb.append(",\"dbType\":");
        Json.string(sb, dbType);
        if (length != null) sb.append(",\"length\":").append(length);
        if (precision != null) sb.append(",\"precision\":").append(precision);
        if (pattern != null) {
            sb.append(",\"pattern\":");
            Json.string(sb, "\"" + pattern + "\"");
        }
        if (comment != null) {
            sb.append(",\"comment\":");
            Json.string(sb, comment);
        }
        sb.append(",\"nullable\":").append(nullable).append('}');
    }
}
