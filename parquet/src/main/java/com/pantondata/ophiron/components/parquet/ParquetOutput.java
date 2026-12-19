package com.pantondata.ophiron.components.parquet;

import java.io.IOException;
import java.io.Serializable;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import org.talend.sdk.component.api.component.AfterVariables;
import org.talend.sdk.component.api.component.Icon;
import org.talend.sdk.component.api.component.Version;
import org.talend.sdk.component.api.configuration.Option;
import org.talend.sdk.component.api.meta.Documentation;
import org.talend.sdk.component.api.processor.ElementListener;
import org.talend.sdk.component.api.processor.Processor;
import org.talend.sdk.component.api.record.Record;

/**
 * Parquet Output (tFileOutputParquet): writes its input rows to a Parquet file, made when the component starts (with no
 * rows it holds the columns only), or to a folder partitioned by columns; on the Job Engine's disk or on cloud storage.
 * FILE_NAME is the file written (or the folder), NB_FILE the files written.
 */
@Version(1)
@Icon(value = Icon.IconType.CUSTOM, custom = "parquet-output")
@Processor(name = "OutputParquet")
@AfterVariables.AfterVariable(value = "FILE_NAME", description = "The file written (its numbered name when the file was there already), or the folder", type = String.class)
@AfterVariables.AfterVariable(value = "NB_FILE", description = "The number of files written", type = Integer.class)
@Documentation("Writes rows to an Apache Parquet file.")
public class ParquetOutput implements Serializable {

    private static final long serialVersionUID = 1L;

    private final OutputConfiguration configuration;
    private transient Store store;
    private transient Outputs output;
    private transient List<Column> columns;
    private transient boolean failed;

    public ParquetOutput(@Option("configuration") OutputConfiguration configuration) {
        this.configuration = configuration;
    }

    @PostConstruct
    public void init() throws IOException {
        columns = configuration.getSchema();
        store = Store.of(configuration.getStorage());
        try {
            output = Outputs.of(configuration, store);
        } catch (IOException | RuntimeException e) {
            store.close();
            store = null;
            throw e;
        }
    }

    @ElementListener
    public void onNext(Record record) throws IOException {
        Object[] values = new Object[columns.size()];
        for (int i = 0; i < values.length; i++) {
            String name = columns.get(i).getLabel();
            values[i] = record.getSchema().getEntry(name) == null ? null : record.get(Object.class, name);
        }
        try {
            output.write(values);
        } catch (IOException | RuntimeException e) {
            failed = true;
            output.abort();
            throw e;
        }
    }

    @PreDestroy
    public void close() throws IOException {
        try {
            if (output != null && !failed) output.close();
        } catch (IOException | RuntimeException e) {
            output.abort();
            throw e;
        } finally {
            if (store != null) store.close();
            store = null;
        }
    }

    @AfterVariables.AfterVariableContainer
    public Map<String, Object> afterVariables() {
        Map<String, Object> out = new HashMap<>();
        if (output != null) {
            out.put("FILE_NAME", output.fileName());
            out.put("NB_FILE", output.files());
        }
        return out;
    }
}
