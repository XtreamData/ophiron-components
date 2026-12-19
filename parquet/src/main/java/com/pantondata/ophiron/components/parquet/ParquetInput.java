package com.pantondata.ophiron.components.parquet;

import java.io.IOException;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import org.talend.sdk.component.api.component.AfterVariables;
import org.talend.sdk.component.api.component.Icon;
import org.talend.sdk.component.api.component.Version;
import org.talend.sdk.component.api.configuration.Option;
import org.talend.sdk.component.api.input.Emitter;
import org.talend.sdk.component.api.input.Producer;
import org.talend.sdk.component.api.meta.Documentation;
import org.talend.sdk.component.api.record.Record;
import org.talend.sdk.component.api.record.Schema;
import org.talend.sdk.component.api.service.record.RecordBuilderFactory;

/**
 * Parquet Input (tFileInputParquet): reads the rows of a Parquet file, or of every Parquet file in a folder (partition
 * folders as columns, a partition filter), on the Job Engine's disk or on cloud storage. NB_FILE is the files read.
 */
@Version(1)
@Icon(value = Icon.IconType.CUSTOM, custom = "parquet-input")
@Emitter(name = "InputParquet")
@AfterVariables.AfterVariable(value = "NB_FILE", description = "The number of files read", type = Integer.class)
@Documentation("Reads the rows of an Apache Parquet file.")
public class ParquetInput implements Serializable {

    private static final long serialVersionUID = 1L;

    private final InputConfiguration configuration;
    private final RecordBuilderFactory records;
    private transient Store store;
    private transient List<Partitions.Found> files;
    private transient int next;
    private transient Reader reader;
    private transient Schema schema;
    /**
     * The after variables, kept up to date: Talaxie's template takes this map when the component starts, before any
     * row, and copies it into the job's globalMap when the component ends.
     */
    private final Map<String, Object> variables = new HashMap<>(Map.of("NB_FILE", 0));

    public ParquetInput(@Option("configuration") InputConfiguration configuration, RecordBuilderFactory records) {
        this.configuration = configuration;
        this.records = records;
    }

    @PostConstruct
    public void open() throws IOException {
        List<Column> cols = configuration.getSchema();
        if (cols == null || cols.isEmpty()) throw new IllegalArgumentException("Parquet Input: the schema has no columns.");
        store = Store.of(configuration.getStorage());
        String setting = Outputs.setting(configuration.getStorage(), configuration.getFile());
        if (configuration.getRead() == ReadMode.FOLDER) {
            if (setting == null || setting.isBlank()) throw new IllegalArgumentException("Parquet Input: fill in the folder.");
            String folder = store.path(setting, true);
            if (!store.folderExists(folder)) throw new IOException("Parquet Input: there is no folder " + store.name(folder) + ".");
            files = Partitions.files(store, folder, configuration.getFileMask(), configuration.isIncludeSubfolders(),
                    Partitions.filter(configuration.getPartitionFilter()));
        } else {
            if (setting == null || setting.isBlank()) throw new IllegalArgumentException("Parquet Input: fill in the file name.");
            files = List.of(new Partitions.Found(store.path(setting, false), Map.of()));
        }
        Schema.Builder b = records.newSchemaBuilder(Schema.Type.RECORD);
        for (Column c : cols) {
            b.withEntry(records.newEntryBuilder().withName(c.getLabel()).withType(Types.of(c)).withNullable(true).build());
        }
        schema = b.build();
    }

    /** The next row: of the file being read, else of the next file. */
    private Object[] nextValues() throws IOException {
        while (true) {
            if (reader == null) {
                if (next >= files.size()) return null;
                Partitions.Found f = files.get(next++);
                variables.put("NB_FILE", next);
                Map<String, String> partitions = configuration.getRead() == ReadMode.FOLDER && configuration.isPartitionFolders() ? f.partitions() : Map.of();
                reader = new Reader(configuration, store.input(f.path()), store.name(f.path()), partitions);
            }
            Object[] values = reader.next();
            if (values != null) return values;
            reader.close();
            reader = null;
        }
    }

    @Producer
    public Record next() throws IOException {
        Object[] values = nextValues();
        if (values == null) return null;
        Record.Builder r = records.newRecordBuilder(schema);
        for (int i = 0; i < values.length; i++) {
            Object v = values[i];
            if (v == null) continue;
            Schema.Entry e = schema.getEntries().get(i);
            switch (e.getType()) {
                case STRING -> r.withString(e, v.toString());
                case INT -> r.withInt(e, ((Number) v).intValue());
                case LONG -> r.withLong(e, (Long) v);
                case FLOAT -> r.withFloat(e, (Float) v);
                case DOUBLE -> r.withDouble(e, (Double) v);
                case BOOLEAN -> r.withBoolean(e, (Boolean) v);
                case DECIMAL -> r.withDecimal(e, (BigDecimal) v);
                case DATETIME -> r.withDateTime(e, ZonedDateTime.ofInstant(((Date) v).toInstant(), ZoneOffset.UTC));
                case BYTES -> r.withBytes(e, (byte[]) v);
                default -> throw new IllegalStateException("Parquet Input: column " + e.getName() + " of type " + e.getType());
            }
        }
        return r.build();
    }

    @PreDestroy
    public void close() throws IOException {
        try {
            if (reader != null) reader.close();
        } finally {
            reader = null;
            if (store != null) store.close();
        }
    }

    @AfterVariables.AfterVariableContainer
    public Map<String, Object> afterVariables() {
        return variables;
    }
}
