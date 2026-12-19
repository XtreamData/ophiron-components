package com.pantondata.ophiron.components.parquet;

import java.io.Serializable;
import org.talend.sdk.component.api.configuration.Option;
import org.talend.sdk.component.api.configuration.ui.layout.GridLayout;
import org.talend.sdk.component.api.meta.Documentation;

/**
 * One column of the component's schema, as the job gives it (the studio's schema tab): Talaxie Studio's template fills
 * these fields from the schema when the job is built (configuration.javajet), as for the tJDBC components.
 */
@GridLayout({
    @GridLayout.Row("label"), @GridLayout.Row("originalDbColumnName"), @GridLayout.Row("key"), @GridLayout.Row("type"),
    @GridLayout.Row("talendType"), @GridLayout.Row("nullable"), @GridLayout.Row("pattern"), @GridLayout.Row("length"),
    @GridLayout.Row("precision"), @GridLayout.Row("defaultValue"), @GridLayout.Row("comment")})
public class Column implements Serializable {

    private static final long serialVersionUID = 1L;

    @Option
    @Documentation("The column's name in the job.")
    private String label;

    @Option
    @Documentation("The column's name in the file, when it differs from its name in the job.")
    private String originalDbColumnName;

    @Option
    @Documentation("Whether the column is a key.")
    private boolean key;

    @Option
    @Documentation("The database type (not used).")
    private String type;

    @Option
    @Documentation("The column's type in the job (id_String, id_BigDecimal...).")
    private String talendType;

    @Option
    @Documentation("Whether the column may be empty.")
    private boolean nullable = true;

    @Option
    @Documentation("The date pattern of a Date column.")
    private String pattern;

    @Option
    @Documentation("The length: for a BigDecimal column, its number of digits.")
    private int length = -1;

    @Option
    @Documentation("The precision: for a BigDecimal column, its number of digits after the decimal point.")
    private int precision = -1;

    @Option
    @Documentation("The default value (not used).")
    private String defaultValue;

    @Option
    @Documentation("A comment.")
    private String comment;

    public Column() {}

    public Column(String label, String talendType) {
        this.label = label;
        this.talendType = talendType;
    }

    public Column length(int l) {
        this.length = l;
        return this;
    }

    public Column precision(int p) {
        this.precision = p;
        return this;
    }

    public Column pattern(String p) {
        this.pattern = p;
        return this;
    }

    public Column fileName(String n) {
        this.originalDbColumnName = n;
        return this;
    }

    /** The column's name in the job. */
    public String getLabel() {
        return label;
    }

    /** The column's name in the file: its DB column name when it has one, else its name. */
    public String fileName() {
        return originalDbColumnName != null && !originalDbColumnName.isBlank() ? originalDbColumnName : label;
    }

    /** Its type in the job without the "id_": String, BigDecimal, Date, byte[]... */
    public String javaType() {
        String t = talendType == null ? "id_String" : talendType;
        return t.startsWith("id_") ? t.substring(3) : t;
    }

    public String getPattern() {
        return pattern == null ? "" : pattern;
    }

    public int getLength() {
        return length;
    }

    public int getPrecision() {
        return precision;
    }

    public boolean isNullable() {
        return nullable;
    }

    public String getOriginalDbColumnName() {
        return originalDbColumnName;
    }

    public boolean isKey() {
        return key;
    }

    public String getType() {
        return type;
    }

    public String getTalendType() {
        return talendType;
    }

    public String getDefaultValue() {
        return defaultValue;
    }

    public String getComment() {
        return comment;
    }

    public void setLabel(String label) {
        this.label = label;
    }

    public void setOriginalDbColumnName(String originalDbColumnName) {
        this.originalDbColumnName = originalDbColumnName;
    }

    public void setKey(boolean key) {
        this.key = key;
    }

    public void setType(String type) {
        this.type = type;
    }

    public void setTalendType(String talendType) {
        this.talendType = talendType;
    }

    public void setNullable(boolean nullable) {
        this.nullable = nullable;
    }

    public void setPattern(String pattern) {
        this.pattern = pattern;
    }

    public void setLength(int length) {
        this.length = length;
    }

    public void setPrecision(int precision) {
        this.precision = precision;
    }

    public void setDefaultValue(String defaultValue) {
        this.defaultValue = defaultValue;
    }

    public void setComment(String comment) {
        this.comment = comment;
    }
}
