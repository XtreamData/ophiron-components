package com.pantondata.ophiron.components.parquet;

import java.io.Serializable;
import org.talend.sdk.component.api.configuration.Option;
import org.talend.sdk.component.api.configuration.ui.layout.GridLayout;
import org.talend.sdk.component.api.meta.Documentation;

/** A row of Parquet Input's Partition filter: a partition column and the values whose folders are read. */
@GridLayout({@GridLayout.Row("column"), @GridLayout.Row("values")})
public class PartitionFilter implements Serializable {

    private static final long serialVersionUID = 1L;

    @Option
    @Documentation("The partition column: the name of the column=value folders.")
    private String column;

    @Option
    @Documentation("The values whose folders are read, separated by commas (SE,NO).")
    private String values;

    public PartitionFilter() {}

    public PartitionFilter(String column, String values) {
        this.column = column;
        this.values = values;
    }

    public String getColumn() {
        return column;
    }

    public String getValues() {
        return values;
    }
}
