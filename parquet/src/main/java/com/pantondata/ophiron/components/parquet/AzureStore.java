package com.pantondata.ophiron.components.parquet;

import com.azure.core.credential.TokenCredential;
import com.azure.core.exception.AzureException;
import com.azure.core.http.HttpClient;
import com.azure.core.http.jdk.httpclient.JdkHttpClientBuilder;
import com.azure.core.util.BinaryData;
import com.azure.identity.ClientSecretCredentialBuilder;
import com.azure.identity.DefaultAzureCredentialBuilder;
import com.azure.storage.blob.BlobClient;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.BlobServiceClientBuilder;
import com.azure.storage.blob.models.BlobItem;
import com.azure.storage.blob.models.BlobListDetails;
import com.azure.storage.blob.models.BlobRange;
import com.azure.storage.blob.models.BlobStorageException;
import com.azure.storage.blob.models.ListBlobsOptions;
import com.azure.storage.blob.specialized.BlockBlobClient;
import com.azure.storage.common.StorageSharedKeyCredential;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/**
 * Azure Data Lake Storage Gen2 through the Blob API, which every ADLS Gen2 account also serves (and plain storage
 * accounts too); or another endpoint (Azurite, a sovereign cloud).
 */
final class AzureStore implements Store {

    private final String account;
    private final String containerName;
    private final BlobContainerClient container;

    AzureStore(Storage s) {
        this.account = Store.required(s.getAccount(), "the account");
        this.containerName = Store.required(s.getContainer(), "the container");
        HttpClient http = new JdkHttpClientBuilder().build();
        String endpoint = Store.filled(s.getEndpoint()) ? s.getEndpoint().strip() : "https://" + account + ".blob.core.windows.net";
        BlobServiceClientBuilder b = new BlobServiceClientBuilder().endpoint(endpoint).httpClient(http);
        switch (s.getAdlsSignIn()) {
            case ACCOUNT_KEY -> b.credential(new StorageSharedKeyCredential(account, Store.required(s.getAccountKey(), "the account key")));
            case SAS_TOKEN -> {
                String sas = Store.required(s.getSasToken(), "the SAS token");
                b.sasToken(sas.startsWith("?") ? sas.substring(1) : sas);
            }
            case SERVICE_PRINCIPAL -> {
                TokenCredential c = new ClientSecretCredentialBuilder().httpClient(http)
                        .tenantId(Store.required(s.getTenantId(), "the tenant ID"))
                        .clientId(Store.required(s.getClientId(), "the client ID"))
                        .clientSecret(Store.required(s.getClientSecret(), "the client secret")).build();
                b.credential(c);
            }
            default -> b.credential(new DefaultAzureCredentialBuilder().httpClient(http).build());
        }
        this.container = b.buildClient().getBlobContainerClient(containerName);
    }

    @Override
    public String name(String path) {
        return "abfss://" + containerName + "@" + account + ".dfs.core.windows.net/" + path;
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
            return container.getBlobClient(path).exists();
        } catch (AzureException e) {
            throw failed("look for", path, e);
        }
    }

    @Override
    public org.apache.parquet.io.InputFile input(String path) throws IOException {
        BlobClient blob = container.getBlobClient(path);
        long size;
        try {
            size = blob.getProperties().getBlobSize();
        } catch (BlobStorageException e) {
            if (e.getStatusCode() == 404) throw new IOException("Parquet Input: there is no file " + name(path) + ".");
            throw failed("read", path, e);
        } catch (AzureException e) {
            throw failed("read", path, e);
        }
        return new Remote.RangedFile(size) {
            @Override
            int read(long pos, byte[] b, int off, int len) throws IOException {
                try {
                    ByteArrayOutputStream out = new ByteArrayOutputStream(len);
                    blob.downloadStreamWithResponse(out, new BlobRange(pos, (long) len), null, null, false, null, null);
                    byte[] data = out.toByteArray();
                    int n = Math.min(len, data.length);
                    System.arraycopy(data, 0, b, off, n);
                    return n;
                } catch (AzureException e) {
                    throw failed("read", path, e);
                }
            }
        };
    }

    @Override
    public Upload create(String path) {
        BlockBlobClient blob = container.getBlobClient(path).getBlockBlobClient();
        return new Remote.PartUpload(name(path)) {
            @Override
            Remote.PartStream open() {
                return new Remote.PartStream() {
                    private final List<String> blocks = new ArrayList<>();
                    private final String run = UUID.randomUUID().toString();

                    @Override
                    void sendPart(int n, byte[] data, int len) throws IOException {
                        // block IDs of one blob all have the same length
                        String id = Base64.getEncoder().encodeToString(String.format("%s-%06d", run, n).getBytes(StandardCharsets.US_ASCII));
                        try {
                            blob.stageBlock(id, BinaryData.fromByteBuffer(ByteBuffer.wrap(data, 0, len).slice()));
                        } catch (AzureException e) {
                            throw failed("write", path, e);
                        }
                        blocks.add(id);
                    }

                    @Override
                    void complete(int parts) throws IOException {
                        try {
                            blob.commitBlockList(blocks, true);
                        } catch (AzureException e) {
                            throw failed("write", path, e);
                        }
                    }

                    @Override
                    void sendWhole(byte[] data, int len) throws IOException {
                        try {
                            blob.upload(BinaryData.fromBytes(java.util.Arrays.copyOf(data, len)), true);
                        } catch (AzureException e) {
                            throw failed("write", path, e);
                        }
                    }

                    @Override
                    void cancel(int parts) {
                        // blocks never committed are dropped by the service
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
            for (BlobItem item : container.listBlobsByHierarchy("/", new ListBlobsOptions().setPrefix(folder).setDetails(new BlobListDetails().setRetrieveMetadata(true)), null)) {
                if (Boolean.TRUE.equals(item.isPrefix())) folders.add(item.getName());
                else if (!item.getName().equals(folder) && !isDirectoryMarker(item)) {
                    files.add(new Entry(item.getName(), item.getProperties().getContentLength()));
                }
            }
        } catch (AzureException e) {
            throw failed("list", folder, e);
        }
        return new Listing(files, folders);
    }

    /** A folder of a hierarchical-namespace account, as the Blob API shows it: an empty blob marked hdi_isfolder. */
    private static boolean isDirectoryMarker(BlobItem item) {
        return item.getMetadata() != null && "true".equalsIgnoreCase(item.getMetadata().get("hdi_isfolder"));
    }

    @Override
    public void delete(String path) throws IOException {
        try {
            container.getBlobClient(path).deleteIfExists();
        } catch (AzureException e) {
            throw failed("delete", path, e);
        }
    }

    @Override
    public boolean folderExists(String folder) throws IOException {
        try {
            return container.listBlobs(new ListBlobsOptions().setPrefix(folder).setMaxResultsPerPage(1), null).iterator().hasNext();
        } catch (AzureException e) {
            throw failed("list", folder, e);
        }
    }
}
