package com.pantondata.ophiron.components.parquet;

import com.google.api.gax.paging.Page;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.auth.oauth2.ServiceAccountCredentials;
import com.google.cloud.ReadChannel;
import com.google.cloud.WriteChannel;
import com.google.cloud.storage.Blob;
import com.google.cloud.storage.BlobId;
import com.google.cloud.storage.BlobInfo;
import com.google.cloud.storage.Storage.BlobListOption;
import com.google.cloud.storage.StorageException;
import com.google.cloud.storage.StorageOptions;
import java.io.ByteArrayInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Google Cloud Storage (its JSON API), or an emulator or private endpoint. */
final class GcsStore implements Store {

    private static final Set<String> SCOPES = Set.of("https://www.googleapis.com/auth/devstorage.read_write");

    private final String bucket;
    private final com.google.cloud.storage.Storage gcs;

    GcsStore(Storage s) throws IOException {
        this.bucket = Store.required(s.getBucket(), "the bucket");
        GoogleCredentials credentials;
        if (s.getGcsSignIn() == GcsSignIn.SERVICE_ACCOUNT_KEY) {
            try (InputStream key = key(s)) {
                credentials = GoogleCredentials.fromStream(key).createScoped(SCOPES);
            }
        } else {
            credentials = GoogleCredentials.getApplicationDefault().createScoped(SCOPES);
        }
        // objects need no project; one that is unset would be looked up on the metadata server
        String project = credentials instanceof ServiceAccountCredentials sa && sa.getProjectId() != null ? sa.getProjectId() : "ophiron";
        StorageOptions.Builder b = StorageOptions.http().setCredentials(credentials).setProjectId(project);
        if (Store.filled(s.getEndpoint())) b.setHost(s.getEndpoint().strip());
        this.gcs = b.build().getService();
    }

    private static InputStream key(Storage s) throws IOException {
        if (Store.filled(s.getKeyJson())) return new ByteArrayInputStream(s.getKeyJson().getBytes(StandardCharsets.UTF_8));
        if (Store.filled(s.getKeyFile())) return new FileInputStream(s.getKeyFile().strip());
        throw new IllegalArgumentException("Parquet: fill in the service account's key file, or its key JSON.");
    }

    @Override
    public String name(String path) {
        return "gs://" + bucket + "/" + path;
    }

    @Override
    public String path(String setting, boolean folder) {
        return Store.key(setting, folder);
    }

    @Override
    public String child(String folder, String name) {
        return folder + name;
    }

    @Override
    public String parent(String path) {
        int i = path.lastIndexOf('/', path.endsWith("/") ? path.length() - 2 : path.length() - 1);
        return i < 0 ? "" : path.substring(0, i + 1);
    }

    private IOException failed(String what, String path, RuntimeException e) {
        return new IOException("Parquet: could not " + what + " " + name(path) + ": " + e.getMessage(), e);
    }

    @Override
    public boolean exists(String path) throws IOException {
        try {
            return gcs.get(BlobId.of(bucket, path)) != null;
        } catch (StorageException e) {
            throw failed("look for", path, e);
        }
    }

    @Override
    public org.apache.parquet.io.InputFile input(String path) throws IOException {
        Blob blob;
        try {
            blob = gcs.get(BlobId.of(bucket, path));
        } catch (StorageException e) {
            throw failed("read", path, e);
        }
        if (blob == null) throw new IOException("Parquet Input: there is no file " + name(path) + ".");
        BlobId id = BlobId.of(bucket, path, blob.getGeneration());
        return new Remote.RangedFile(blob.getSize()) {
            @Override
            int read(long pos, byte[] b, int off, int len) throws IOException {
                try (ReadChannel ch = gcs.reader(id)) {
                    ch.seek(pos);
                    ch.limit(pos + len);
                    ByteBuffer to = ByteBuffer.wrap(b, off, len);
                    int done = 0;
                    while (to.hasRemaining()) {
                        int n = ch.read(to);
                        if (n < 0) break;
                        done += n;
                    }
                    return done;
                } catch (StorageException e) {
                    throw failed("read", path, e);
                }
            }
        };
    }

    @Override
    public Upload create(String path) {
        return new Remote.PartUpload(name(path)) {
            @Override
            Remote.PartStream open() {
                return new Remote.PartStream() {
                    private WriteChannel channel;

                    private void write(byte[] data, int len) throws IOException {
                        try {
                            if (channel == null) channel = gcs.writer(BlobInfo.newBuilder(bucket, path).setContentType("application/vnd.apache.parquet").build());
                            ByteBuffer from = ByteBuffer.wrap(data, 0, len);
                            while (from.hasRemaining()) channel.write(from);
                        } catch (StorageException e) {
                            throw failed("write", path, e);
                        }
                    }

                    @Override
                    void sendPart(int n, byte[] data, int len) throws IOException {
                        write(data, len);
                    }

                    @Override
                    void complete(int parts) throws IOException {
                        try {
                            channel.close();
                        } catch (StorageException e) {
                            throw failed("write", path, e);
                        }
                    }

                    @Override
                    void sendWhole(byte[] data, int len) throws IOException {
                        try {
                            gcs.create(BlobInfo.newBuilder(bucket, path).setContentType("application/vnd.apache.parquet").build(), java.util.Arrays.copyOf(data, len));
                        } catch (StorageException e) {
                            throw failed("write", path, e);
                        }
                    }

                    @Override
                    void cancel(int parts) {
                        // a resumable upload that is never finished never becomes a file
                        channel = null;
                    }
                };
            }
        };
    }

    @Override
    public Listing list(String folder) throws IOException {
        List<Entry> files = new ArrayList<>();
        List<String> folders = new ArrayList<>();
        try {
            Page<Blob> page = gcs.list(bucket, BlobListOption.prefix(folder), BlobListOption.currentDirectory());
            for (Blob b : page.iterateAll()) {
                if (b.isDirectory()) folders.add(b.getName());
                else if (!b.getName().equals(folder)) files.add(new Entry(b.getName(), b.getSize()));
            }
        } catch (StorageException e) {
            throw failed("list", folder, e);
        }
        return new Listing(files, folders);
    }

    @Override
    public void delete(String path) throws IOException {
        try {
            gcs.delete(BlobId.of(bucket, path));
        } catch (StorageException e) {
            throw failed("delete", path, e);
        }
    }

    @Override
    public boolean folderExists(String folder) throws IOException {
        try {
            return gcs.list(bucket, BlobListOption.prefix(folder), BlobListOption.pageSize(1)).getValues().iterator().hasNext();
        } catch (StorageException e) {
            throw failed("list", folder, e);
        }
    }

    @Override
    public void close() throws IOException {
        try {
            gcs.close();
        } catch (Exception e) {
            // nothing left to release
        }
    }
}
