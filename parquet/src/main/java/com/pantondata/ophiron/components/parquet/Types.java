package com.pantondata.ophiron.components.parquet;

import org.talend.sdk.component.api.record.Schema;

/** A schema column's type as the Component Kit's records have it. */
final class Types {

    private Types() {}

    static Schema.Type of(Column c) {
        String t = c.javaType();
        return switch (t) {
            case "String", "Character", "char" -> Schema.Type.STRING;
            case "Integer", "int", "Short", "short", "Byte", "byte" -> Schema.Type.INT;
            case "Long", "long" -> Schema.Type.LONG;
            case "Float", "float" -> Schema.Type.FLOAT;
            case "Double", "double" -> Schema.Type.DOUBLE;
            case "Boolean", "boolean" -> Schema.Type.BOOLEAN;
            case "BigDecimal" -> Schema.Type.DECIMAL;
            case "Date" -> Schema.Type.DATETIME;
            case "byte[]" -> Schema.Type.BYTES;
            default -> throw new IllegalArgumentException("Parquet Input: the column " + c.getLabel() + " is of type " + t
                    + ", which this component cannot fill. Use String, a number, Boolean, BigDecimal, Date or byte[].");
        };
    }
}
