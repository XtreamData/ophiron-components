package com.pantondata.ophiron.components.parquet;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import org.talend.sdk.component.api.configuration.Option;
import org.talend.sdk.component.api.configuration.condition.ActiveIf;
import org.talend.sdk.component.api.configuration.constraint.Max;
import org.talend.sdk.component.api.configuration.constraint.Min;
import org.talend.sdk.component.api.configuration.constraint.Required;
import org.talend.sdk.component.api.configuration.ui.DefaultValue;
import org.talend.sdk.component.api.configuration.ui.layout.GridLayout;
import org.talend.sdk.component.api.configuration.ui.widget.Structure;
import org.talend.sdk.component.api.meta.Documentation;

/** Parquet Output's settings. */
@GridLayout(names = GridLayout.FormType.MAIN,
        value = {@GridLayout.Row("storage"), @GridLayout.Row("file"), @GridLayout.Row("write"), @GridLayout.Row("ifExists"),
            @GridLayout.Row("partitionColumns"), @GridLayout.Row({"rowsPerFile", "maxOpenPartitions"}), @GridLayout.Row("existingData"),
            @GridLayout.Row("createFolder"), @GridLayout.Row("compression"), @GridLayout.Row("schema")})
@GridLayout(names = GridLayout.FormType.ADVANCED,
        value = {@GridLayout.Row("timestampUnit"), @GridLayout.Row("decimalOverflow"), @GridLayout.Row("rowGroupSizeMb"), @GridLayout.Row("pageSizeKb"),
            @GridLayout.Row("dictionary")})
public class OutputConfiguration implements Serializable {

    private static final long serialVersionUID = 1L;

    @Option
    @Documentation("Where the files are, and how to sign in.")
    private Storage storage = new Storage();

    @Option
    @Required
    @ActiveIf(target = "storage.location", value = "LOCAL")
    @Documentation("The Parquet file to write, or the folder (Write: partitioned folder).")
    private String file;

    @Option
    @DefaultValue("ONE_FILE")
    @Documentation("Write one file, or a folder partitioned by columns.")
    private WriteMode write = WriteMode.ONE_FILE;

    @Option
    @ActiveIf(target = "write", value = "PARTITIONED")
    @Documentation("The columns whose values make the folders (country=SE/year=2025/), in order. They stay in the files too.")
    private List<String> partitionColumns = new ArrayList<>();

    @Option
    @Min(0)
    @DefaultValue("1000000")
    @ActiveIf(target = "write", value = "PARTITIONED")
    @Documentation("A new part file after this many rows in one partition (0: no limit).")
    private long rowsPerFile = 1_000_000L;

    @Option
    @Min(1)
    @Max(10000)
    @DefaultValue("100")
    @ActiveIf(target = "write", value = "PARTITIONED")
    @Documentation("How many partitions' files are open at once; beyond it the least recently used one is closed, and its next rows go to a new part file.")
    private int maxOpenPartitions = 100;

    @Option
    @DefaultValue("ADD")
    @ActiveIf(target = "write", value = "PARTITIONED")
    @Documentation("Files already in the folder: add new files beside them, replace (after the run) the partitions this run writes, or stop.")
    private ExistingData existingData = ExistingData.ADD;

    @Option
    @DefaultValue("SNAPPY")
    @Documentation("How the file is compressed.")
    private Compression compression = Compression.SNAPPY;

    @Option
    @DefaultValue("NUMBERED")
    @ActiveIf(target = "write", value = "ONE_FILE")
    @Documentation("When the file is there already: keep it and write a numbered new file (sales_1.parquet), delete it and write a new one, or stop.")
    private IfExists ifExists = IfExists.NUMBERED;

    @Option
    @DefaultValue("true")
    @ActiveIf(target = "storage.location", value = "LOCAL")
    @Documentation("Create the file's folder when it does not exist.")
    private boolean createFolder = true;

    @Option
    @DefaultValue("MILLIS")
    @Documentation("The unit of timestamps (Date columns whose pattern has a time).")
    private TimestampUnit timestampUnit = TimestampUnit.MILLIS;

    @Option
    @DefaultValue("ERROR")
    @Documentation("A decimal with more digits after the point than its column's Precision: stop, or round it (half up).")
    private DecimalOverflow decimalOverflow = DecimalOverflow.ERROR;

    @Option
    @Min(1)
    @Max(2047)
    @DefaultValue("128")
    @Documentation("The size of a row group, in megabytes.")
    private int rowGroupSizeMb = 128;

    @Option
    @Min(1)
    @Max(1048576)
    @DefaultValue("1024")
    @Documentation("The size of a page, in kilobytes.")
    private int pageSizeKb = 1024;

    @Option
    @DefaultValue("true")
    @Documentation("Use dictionary encoding (smaller files when values repeat).")
    private boolean dictionary = true;

    @Option
    @Structure(type = Structure.Type.OUT)
    @Documentation("The schema: the columns to write.")
    private List<Column> schema = new ArrayList<>();

    public Storage getStorage() {
        return storage == null ? new Storage() : storage;
    }

    public void setStorage(Storage storage) {
        this.storage = storage;
    }

    public WriteMode getWrite() {
        return write == null ? WriteMode.ONE_FILE : write;
    }

    public void setWrite(WriteMode write) {
        this.write = write;
    }

    public List<String> getPartitionColumns() {
        return partitionColumns == null ? List.of() : partitionColumns;
    }

    public void setPartitionColumns(List<String> partitionColumns) {
        this.partitionColumns = partitionColumns;
    }

    public long getRowsPerFile() {
        return rowsPerFile;
    }

    public void setRowsPerFile(long rowsPerFile) {
        this.rowsPerFile = rowsPerFile;
    }

    public int getMaxOpenPartitions() {
        return maxOpenPartitions;
    }

    public void setMaxOpenPartitions(int maxOpenPartitions) {
        this.maxOpenPartitions = maxOpenPartitions;
    }

    public ExistingData getExistingData() {
        return existingData == null ? ExistingData.ADD : existingData;
    }

    public void setExistingData(ExistingData existingData) {
        this.existingData = existingData;
    }

    public String getFile() {
        return file;
    }

    public void setFile(String file) {
        this.file = file;
    }

    public Compression getCompression() {
        return compression;
    }

    public void setCompression(Compression compression) {
        this.compression = compression;
    }

    public IfExists getIfExists() {
        return ifExists;
    }

    public void setIfExists(IfExists ifExists) {
        this.ifExists = ifExists;
    }

    public boolean isCreateFolder() {
        return createFolder;
    }

    public void setCreateFolder(boolean createFolder) {
        this.createFolder = createFolder;
    }

    public TimestampUnit getTimestampUnit() {
        return timestampUnit;
    }

    public void setTimestampUnit(TimestampUnit timestampUnit) {
        this.timestampUnit = timestampUnit;
    }

    public DecimalOverflow getDecimalOverflow() {
        return decimalOverflow;
    }

    public void setDecimalOverflow(DecimalOverflow decimalOverflow) {
        this.decimalOverflow = decimalOverflow;
    }

    public int getRowGroupSizeMb() {
        return rowGroupSizeMb;
    }

    public void setRowGroupSizeMb(int rowGroupSizeMb) {
        this.rowGroupSizeMb = rowGroupSizeMb;
    }

    public int getPageSizeKb() {
        return pageSizeKb;
    }

    public void setPageSizeKb(int pageSizeKb) {
        this.pageSizeKb = pageSizeKb;
    }

    public boolean isDictionary() {
        return dictionary;
    }

    public void setDictionary(boolean dictionary) {
        this.dictionary = dictionary;
    }

    public List<Column> getSchema() {
        return schema;
    }

    public void setSchema(List<Column> schema) {
        this.schema = schema;
    }
}
