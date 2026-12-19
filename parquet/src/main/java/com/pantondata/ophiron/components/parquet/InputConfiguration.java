package com.pantondata.ophiron.components.parquet;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import org.talend.sdk.component.api.configuration.Option;
import org.talend.sdk.component.api.configuration.condition.ActiveIf;
import org.talend.sdk.component.api.configuration.constraint.Required;
import org.talend.sdk.component.api.configuration.ui.DefaultValue;
import org.talend.sdk.component.api.configuration.ui.layout.GridLayout;
import org.talend.sdk.component.api.configuration.ui.widget.Structure;
import org.talend.sdk.component.api.meta.Documentation;

/** Parquet Input's settings. */
@GridLayout(names = GridLayout.FormType.MAIN, value = {@GridLayout.Row("storage"), @GridLayout.Row("file"), @GridLayout.Row("read"),
    @GridLayout.Row({"fileMask", "includeSubfolders"}), @GridLayout.Row("partitionFolders"), @GridLayout.Row("partitionFilter"),
    @GridLayout.Row("missingColumns"), @GridLayout.Row("schema")})
@GridLayout(names = GridLayout.FormType.ADVANCED, value = {@GridLayout.Row("nestedColumns")})
public class InputConfiguration implements Serializable {

    private static final long serialVersionUID = 1L;

    @Option
    @Documentation("Where the files are, and how to sign in.")
    private Storage storage = new Storage();

    @Option
    @Required
    @ActiveIf(target = "storage.location", value = "LOCAL")
    @Documentation("The Parquet file to read, or the folder (Read: every Parquet file in a folder).")
    private String file;

    @Option
    @DefaultValue("ONE_FILE")
    @Documentation("Read one file, or every Parquet file in a folder.")
    private ReadMode read = ReadMode.ONE_FILE;

    @Option
    @DefaultValue("true")
    @ActiveIf(target = "read", value = "FOLDER")
    @Documentation("Also read the files of the folder's subfolders.")
    private boolean includeSubfolders = true;

    @Option
    @DefaultValue("*.parquet")
    @ActiveIf(target = "read", value = "FOLDER")
    @Documentation("The files to read, by name (* any characters, ? one). Names starting with _ or . are always skipped.")
    private String fileMask = "*.parquet";

    @Option
    @DefaultValue("true")
    @ActiveIf(target = "read", value = "FOLDER")
    @Documentation("A name=value folder on a file's path fills the schema column of that name, when the file does not hold it.")
    private boolean partitionFolders = true;

    @Option
    @ActiveIf(target = "read", value = "FOLDER")
    @Documentation("Read only the name=value folders whose value is in their column's row; rows of different columns must all match. Empty: every folder.")
    private List<PartitionFilter> partitionFilter = new ArrayList<>();

    @Option
    @DefaultValue("ERROR")
    @Documentation("What to do with a schema column the file does not have: stop, or give it an empty value.")
    private MissingColumns missingColumns = MissingColumns.ERROR;

    @Option
    @DefaultValue("ERROR")
    @Documentation("What to do with a nested column (a list, a map or a structure): stop, or read it as JSON text into a String column.")
    private NestedColumns nestedColumns = NestedColumns.ERROR;

    @Option
    @Structure(type = Structure.Type.OUT)
    @Documentation("The schema: the columns to read, by name.")
    private List<Column> schema = new ArrayList<>();

    public Storage getStorage() {
        return storage == null ? new Storage() : storage;
    }

    public void setStorage(Storage storage) {
        this.storage = storage;
    }

    public ReadMode getRead() {
        return read == null ? ReadMode.ONE_FILE : read;
    }

    public void setRead(ReadMode read) {
        this.read = read;
    }

    public boolean isIncludeSubfolders() {
        return includeSubfolders;
    }

    public void setIncludeSubfolders(boolean includeSubfolders) {
        this.includeSubfolders = includeSubfolders;
    }

    public String getFileMask() {
        return fileMask;
    }

    public void setFileMask(String fileMask) {
        this.fileMask = fileMask;
    }

    public boolean isPartitionFolders() {
        return partitionFolders;
    }

    public void setPartitionFolders(boolean partitionFolders) {
        this.partitionFolders = partitionFolders;
    }

    public List<PartitionFilter> getPartitionFilter() {
        return partitionFilter == null ? List.of() : partitionFilter;
    }

    public void setPartitionFilter(List<PartitionFilter> partitionFilter) {
        this.partitionFilter = partitionFilter;
    }

    public String getFile() {
        return file;
    }

    public void setFile(String file) {
        this.file = file;
    }

    public MissingColumns getMissingColumns() {
        return missingColumns;
    }

    public void setMissingColumns(MissingColumns missingColumns) {
        this.missingColumns = missingColumns;
    }

    public NestedColumns getNestedColumns() {
        return nestedColumns;
    }

    public void setNestedColumns(NestedColumns nestedColumns) {
        this.nestedColumns = nestedColumns;
    }

    public List<Column> getSchema() {
        return schema;
    }

    public void setSchema(List<Column> schema) {
        this.schema = schema;
    }
}
