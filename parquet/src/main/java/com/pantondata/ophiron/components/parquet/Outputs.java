package com.pantondata.ophiron.components.parquet;

import java.io.IOException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** What Parquet Output writes to: one file, or a folder partitioned by columns. */
interface Outputs {

    void write(Object[] values) throws IOException;

    /** Completes every file (on cloud storage they appear now); with Replace, then deletes the older files of the partitions written. */
    void close() throws IOException;

    /** After an error: drops what is unfinished and deletes the files this run made (as far as the storage allows). */
    void abort();

    /** FILE_NAME: the file written, or the folder. */
    String fileName();

    /** NB_FILE: the files written. */
    int files();

    static Outputs of(OutputConfiguration cfg, Store store) throws IOException {
        return cfg.getWrite() == WriteMode.PARTITIONED ? new Partitioned(cfg, store) : new OneFile(cfg, store);
    }

    /** The Path (or File name) setting of the chosen Location. */
    static String setting(Storage s, String file) {
        return s.getLocation() == Location.LOCAL ? file : s.getPath();
    }

    /** One file. On disk as before 1.1.0 (the file grows as rows come in); on cloud storage it appears once complete. */
    final class OneFile implements Outputs {
        private final Writer writer;
        private final Store.Upload upload;
        private boolean closed;

        OneFile(OutputConfiguration cfg, Store store) throws IOException {
            if (store instanceof LocalStore) {
                writer = new Writer(cfg);
                upload = null;
                return;
            }
            String wanted = store.path(setting(cfg.getStorage(), cfg.getFile()), false);
            String target = wanted;
            if (store.exists(wanted)) {
                switch (cfg.getIfExists()) {
                    case ERROR -> throw new IOException("Parquet Output: the file " + store.name(wanted) + " exists already.");
                    case REPLACE -> {
                        // replaced when the new file is complete
                    }
                    default -> target = numbered(store, wanted);
                }
            }
            upload = store.create(target);
            writer = new Writer(cfg, upload, store.name(target));
        }

        /** sales.parquet: the first of sales_1.parquet, sales_2.parquet... that is not there. */
        static String numbered(Store store, String path) throws IOException {
            String folder = store.parent(path);
            String name = Partitions.lastName(path);
            int dot = name.lastIndexOf('.');
            String base = dot > 0 ? name.substring(0, dot) : name;
            String ext = dot > 0 ? name.substring(dot) : "";
            for (int i = 1; ; i++) {
                String p = store.child(folder, base + "_" + i + ext);
                if (!store.exists(p)) return p;
            }
        }

        @Override
        public void write(Object[] values) throws IOException {
            writer.write(values);
        }

        @Override
        public void close() throws IOException {
            if (closed) return;
            closed = true;
            writer.close();
        }

        @Override
        public void abort() {
            if (closed) return;
            closed = true;
            if (upload != null) upload.abort();
            try {
                writer.close();
            } catch (IOException | RuntimeException ignored) {
                // on disk the rows written stay, as before 1.1.0; on cloud storage the dropped upload never appears
            }
        }

        @Override
        public String fileName() {
            return writer.name();
        }

        @Override
        public int files() {
            return 1;
        }
    }

    /**
     * A folder partitioned by columns: rows go to part files under column=value folders (the columns stay in the files
     * too), a new part file after so many rows, at most so many open at once. Part files have names no other run makes:
     * part-<run>-<n>.parquet.
     */
    final class Partitioned implements Outputs {

        private static final class Part {
            final String folder;
            final Store.Upload upload;
            final Writer writer;
            long rows;

            Part(String folder, Store.Upload upload, Writer writer) {
                this.folder = folder;
                this.upload = upload;
                this.writer = writer;
            }
        }

        private final OutputConfiguration cfg;
        private final Store store;
        private final String folder;
        private final List<Column> schema;
        private final int[] keys;
        private final String run;
        private final ZoneId zone = ZoneId.systemDefault();
        private final LinkedHashMap<String, Part> open = new LinkedHashMap<>(16, 0.75f, true);
        private final Set<String> written = new LinkedHashSet<>();
        private final List<String> made = new ArrayList<>();
        private final Set<String> madeSet = new java.util.HashSet<>();
        private int n;
        private boolean closed;

        Partitioned(OutputConfiguration cfg, Store store) throws IOException {
            this.cfg = cfg;
            this.store = store;
            this.schema = cfg.getSchema();
            Writer.columns(schema); // the schema's own checks, before any file is made
            String setting = setting(cfg.getStorage(), cfg.getFile());
            if (setting == null || setting.isBlank()) throw new IllegalArgumentException("Parquet Output: fill in the folder.");
            this.folder = store.path(setting, true);
            if (store instanceof LocalStore && !cfg.isCreateFolder() && !store.folderExists(folder)) {
                throw new IOException("Parquet Output: the folder " + folder + " does not exist.");
            }
            this.keys = keys(cfg.getPartitionColumns(), schema);
            this.run = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss", Locale.ROOT)) + "-"
                    + UUID.randomUUID().toString().substring(0, 8);
            if (cfg.getExistingData() == ExistingData.ERROR && anyFile(folder)) {
                throw new IOException("Parquet Output: the folder " + store.name(folder) + " holds files already (Existing data: Stop with an error).");
            }
        }

        /** The partition columns, by their name in the job (case ignored), as indexes of the schema. */
        static int[] keys(List<String> names, List<Column> schema) {
            List<Integer> out = new ArrayList<>();
            for (String raw : names) {
                if (raw == null || raw.isBlank()) continue;
                String name = raw.strip();
                int found = -1;
                for (int i = 0; i < schema.size(); i++) {
                    Column c = schema.get(i);
                    if (c.getLabel().equals(name) || c.fileName().equals(name)) {
                        found = i;
                        break;
                    }
                }
                if (found < 0) {
                    for (int i = 0; i < schema.size(); i++) {
                        if (schema.get(i).getLabel().equalsIgnoreCase(name)) found = i;
                    }
                }
                if (found < 0) {
                    throw new IllegalArgumentException("Parquet Output: the partition column " + name + " is not in the schema. Its columns: "
                            + String.join(", ", schema.stream().map(Column::getLabel).toList()) + ".");
                }
                String t = schema.get(found).javaType();
                if (t.equals("byte[]")) throw new IllegalArgumentException("Parquet Output: the partition column " + name + " is binary (byte[]); a folder name needs text.");
                if (out.contains(found)) throw new IllegalArgumentException("Parquet Output: the partition column " + name + " is named twice.");
                out.add(found);
            }
            return out.stream().mapToInt(Integer::intValue).toArray();
        }

        private boolean anyFile(String dir) throws IOException {
            Store.Listing l = store.list(dir);
            if (!l.files().isEmpty()) return true;
            for (String sub : l.folders()) {
                if (anyFile(sub)) return true;
            }
            return false;
        }

        private String partitionFolder(Object[] values) {
            String f = folder;
            for (int k : keys) {
                Column c = schema.get(k);
                f = store.child(f, Partitions.escape(c.fileName()) + "=" + Partitions.folderValue(values[k], c, zone));
                if (!(store instanceof LocalStore)) f += "/";
            }
            return f;
        }

        @Override
        public void write(Object[] values) throws IOException {
            String key = partitionFolder(values);
            Part p = open.get(key);
            if (p == null) {
                if (open.size() >= cfg.getMaxOpenPartitions()) {
                    Iterator<Map.Entry<String, Part>> eldest = open.entrySet().iterator();
                    Part old = eldest.next().getValue();
                    eldest.remove();
                    old.writer.close();
                }
                p = start(key);
                open.put(key, p);
            }
            p.writer.write(values);
            p.rows++;
            if (cfg.getRowsPerFile() > 0 && p.rows >= cfg.getRowsPerFile()) {
                open.remove(key);
                p.writer.close();
            }
        }

        private Part start(String partitionFolder) throws IOException {
            String path = store.child(partitionFolder, String.format(Locale.ROOT, "part-%s-%05d.parquet", run, ++n));
            made.add(path);
            madeSet.add(path);
            written.add(partitionFolder);
            Store.Upload up = store.create(path);
            return new Part(partitionFolder, up, new Writer(cfg, up, store.name(path)));
        }

        @Override
        public void close() throws IOException {
            if (closed) return;
            closed = true;
            for (Part p : open.values()) p.writer.close();
            open.clear();
            if (cfg.getExistingData() == ExistingData.REPLACE) {
                // every file of this run is complete: now the older files of the partitions it wrote go
                for (String f : written) {
                    for (Store.Entry e : store.list(f).files()) {
                        if (!madeSet.contains(e.path()) && !madeSet.contains(store.child(f, Partitions.lastName(e.path())))) store.delete(e.path());
                    }
                }
            }
        }

        @Override
        public void abort() {
            if (closed) return;
            closed = true;
            for (Part p : open.values()) {
                p.upload.abort();
                try {
                    p.writer.close();
                } catch (IOException | RuntimeException ignored) {
                    // dropped
                }
            }
            open.clear();
            for (String path : made) {
                try {
                    store.delete(path);
                } catch (IOException | RuntimeException ignored) {
                    // as far as the storage allows
                }
            }
        }

        @Override
        public String fileName() {
            return store.name(folder);
        }

        @Override
        public int files() {
            return made.size();
        }
    }
}
