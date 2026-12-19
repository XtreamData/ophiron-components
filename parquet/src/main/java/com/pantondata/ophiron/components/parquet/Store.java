package com.pantondata.ophiron.components.parquet;

import java.io.Closeable;
import java.io.IOException;
import java.util.List;
import org.apache.parquet.io.InputFile;
import org.apache.parquet.io.OutputFile;

/**
 * Where Parquet files are read and written: the Job Engine's disk or a cloud's object storage. Paths are a store's own:
 * an absolute file path on disk; on cloud storage the object's key in the bucket or container (no leading /), a
 * folder being a prefix that ends with /.
 */
interface Store extends Closeable {

    /** A file of a folder, and its size in bytes. */
    record Entry(String path, long size) {}

    /** What a folder holds directly: its files, and its subfolders (as paths that end with /). */
    record Listing(List<Entry> files, List<String> folders) {
        boolean isEmpty() {
            return files.isEmpty() && folders.isEmpty();
        }
    }

    /**
     * A file being written. It is complete, and on cloud storage only then appears, when the stream Parquet writes to
     * is closed; {@link #abort()} first, and it never appears (on disk: what was written is deleted).
     */
    interface Upload extends OutputFile {
        void abort();
    }

    /** The path as people know it, for messages and FILE_NAME: s3://bucket/key, gs://bucket/key, abfss://container@account..., or the file path. */
    String name(String path);

    /** The path for the Path (or File name) setting: normalized, a folder ending with / on cloud storage. */
    String path(String setting, boolean folder);

    /** A file of a folder, by its name. */
    String child(String folder, String name);

    /** The folder of a file (ending with / on cloud storage). */
    String parent(String path);

    boolean exists(String path) throws IOException;

    /** A file to read; an IOException naming it when it is not there. */
    InputFile input(String path) throws IOException;

    /** A file to write: replaced when it is there, once complete. */
    Upload create(String path) throws IOException;

    /** What a folder holds directly; empty when it holds nothing (on cloud storage: when nothing has that prefix). */
    Listing list(String folder) throws IOException;

    /** Deletes a file; nothing when it is not there. */
    void delete(String path) throws IOException;

    /** Whether the folder exists (on disk: a directory; on cloud storage: something has its prefix). */
    boolean folderExists(String folder) throws IOException;

    @Override
    default void close() throws IOException {}

    /** The store a component's Storage settings name. */
    static Store of(Storage s) throws IOException {
        return switch (s.getLocation()) {
            case LOCAL -> new LocalStore();
            case S3 -> new S3Store(s);
            case GCS -> new GcsStore(s);
            case ADLS -> new AzureStore(s);
        };
    }

    /** A required text setting's value, trimmed; a message naming the setting when it is empty. */
    static String required(String value, String what) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Parquet: fill in " + what + ".");
        return value.strip();
    }

    static boolean filled(String value) {
        return value != null && !value.isBlank();
    }

    /** A cloud path: no leading /, a folder ending with / (the bucket's root: empty). */
    static String key(String setting, boolean folder) {
        String k = setting == null ? "" : setting.strip().replace('\\', '/');
        while (k.startsWith("/")) k = k.substring(1);
        while (k.contains("//")) k = k.replace("//", "/");
        if (folder && !k.isEmpty() && !k.endsWith("/")) k += "/";
        if (!folder && (k.isEmpty() || k.endsWith("/"))) throw new IllegalArgumentException("Parquet: the Path must name a file (" + setting + ").");
        return k;
    }
}
