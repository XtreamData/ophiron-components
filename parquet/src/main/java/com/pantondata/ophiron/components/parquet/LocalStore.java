package com.pantondata.ophiron.components.parquet;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.apache.parquet.io.InputFile;
import org.apache.parquet.io.LocalInputFile;
import org.apache.parquet.io.LocalOutputFile;
import org.apache.parquet.io.PositionOutputStream;

/** The Job Engine's disk: absolute paths. A file being written is there as it grows, as before 1.1.0. */
final class LocalStore implements Store {

    @Override
    public String name(String path) {
        return path;
    }

    @Override
    public String path(String setting, boolean folder) {
        return Path.of(Store.required(setting, "the file name")).toAbsolutePath().normalize().toString();
    }

    @Override
    public String child(String folder, String name) {
        return Path.of(folder).resolve(name).toString();
    }

    @Override
    public String parent(String path) {
        Path p = Path.of(path).getParent();
        return p == null ? path : p.toString();
    }

    @Override
    public boolean exists(String path) {
        return Files.isRegularFile(Path.of(path));
    }

    @Override
    public InputFile input(String path) throws IOException {
        Path p = Path.of(path);
        if (!Files.isRegularFile(p)) throw new IOException("Parquet Input: there is no file " + p + ".");
        return new LocalInputFile(p);
    }

    @Override
    public Upload create(String path) throws IOException {
        Path p = Path.of(path);
        Path dir = p.getParent();
        if (dir != null) Files.createDirectories(dir);
        LocalOutputFile out = new LocalOutputFile(p);
        return new Upload() {
            @Override
            public PositionOutputStream create(long blockSizeHint) throws IOException {
                return out.createOrOverwrite(blockSizeHint);
            }

            @Override
            public PositionOutputStream createOrOverwrite(long blockSizeHint) throws IOException {
                return out.createOrOverwrite(blockSizeHint);
            }

            @Override
            public boolean supportsBlockSize() {
                return false;
            }

            @Override
            public long defaultBlockSize() {
                return out.defaultBlockSize();
            }

            @Override
            public String getPath() {
                return path;
            }

            @Override
            public void abort() {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // what could not be deleted stays
                }
            }
        };
    }

    @Override
    public Listing list(String folder) throws IOException {
        Path dir = Path.of(folder);
        List<Entry> files = new ArrayList<>();
        List<String> folders = new ArrayList<>();
        if (!Files.isDirectory(dir)) return new Listing(files, folders);
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                if (Files.isDirectory(p)) folders.add(p.toString());
                else if (Files.isRegularFile(p)) files.add(new Entry(p.toString(), Files.size(p)));
            }
        }
        return new Listing(files, folders);
    }

    @Override
    public void delete(String path) throws IOException {
        Files.deleteIfExists(Path.of(path));
    }

    @Override
    public boolean folderExists(String folder) {
        return Files.isDirectory(Path.of(folder));
    }
}
