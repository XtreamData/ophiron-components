package com.pantondata.ophiron.components.parquet;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.azure.core.http.jdk.httpclient.JdkHttpClientBuilder;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.BlobServiceClientBuilder;
import com.azure.storage.blob.sas.BlobContainerSasPermission;
import com.azure.storage.blob.sas.BlobServiceSasSignatureValues;
import com.azure.storage.common.StorageSharedKeyCredential;
import com.google.cloud.NoCredentials;
import com.google.cloud.storage.BucketInfo;
import com.google.cloud.storage.StorageOptions;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

/**
 * The cloud Locations against local stand-ins: moto (S3 and STS), gcp-storage-emulator (GCS, with a stand-in token
 * endpoint for the service-account key) and Azurite (Blob API). A cloud whose stand-in is not running is skipped:
 *
 * <pre>
 * moto_server -p 9020 · gcp-storage-emulator start --port 9023 --in-memory · azurite-blob --blobPort 10000 --inMemoryPersistence
 * PARQUET_TEST_S3, PARQUET_TEST_GCS, PARQUET_TEST_AZURE: other endpoints
 * </pre>
 */
class CloudTest {

    static final String BUCKET = "ophiron-test";
    static final String AZURITE_ACCOUNT = "devstoreaccount1";
    static final String AZURITE_KEY = "Eby8vdM02xNOcqFlqUwJPLlmEtlCDXJ1OUzFT50uSRZ6IFsuFq2UVErCz4I6tq/K1SZFPTOtr/KBHBeksoGMGw==";

    enum Cloud {
        S3(env("PARQUET_TEST_S3", "http://127.0.0.1:9020")),
        GCS(env("PARQUET_TEST_GCS", "http://127.0.0.1:9023")),
        ADLS(env("PARQUET_TEST_AZURE", "http://127.0.0.1:10000/" + AZURITE_ACCOUNT));

        final String endpoint;
        private boolean ready;

        Cloud(String endpoint) {
            this.endpoint = endpoint;
        }

        /** The stand-in is running, with the test bucket or container; else the test is skipped. */
        void need() {
            URI u = URI.create(endpoint);
            boolean up;
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(u.getHost(), u.getPort()), 500);
                up = true;
            } catch (IOException e) {
                up = false;
            }
            assumeTrue(up, this + " stand-in not running at " + endpoint);
            if (!ready) {
                switch (this) {
                    case S3 -> {
                        try (S3Client c = s3Client()) {
                            if (c.listBuckets().buckets().stream().noneMatch(b -> b.name().equals(BUCKET))) c.createBucket(r -> r.bucket(BUCKET));
                        }
                    }
                    case GCS -> {
                        com.google.cloud.storage.Storage g = StorageOptions.http().setHost(endpoint).setProjectId("test")
                                .setCredentials(NoCredentials.getInstance()).build().getService();
                        if (g.get(BUCKET) == null) g.create(BucketInfo.of(BUCKET));
                    }
                    case ADLS -> container().createIfNotExists();
                }
                ready = true;
            }
        }

        /** The Storage settings of this cloud, signed in the usual way: access key, service-account key, account key. */
        Storage storage(String path) {
            Storage s = new Storage().location(Location.valueOf(name())).endpoint(endpoint).path(path);
            return switch (this) {
                case S3 -> s.bucket(BUCKET).region("us-east-1").pathStyle(true).accessKey("test", "test", null);
                case GCS -> s.bucket(BUCKET).gcsSignIn(GcsSignIn.SERVICE_ACCOUNT_KEY).keyJson(Tokens.keyJson());
                case ADLS -> s.account(AZURITE_ACCOUNT).container(BUCKET).accountKey(AZURITE_KEY);
            };
        }

        S3Client s3Client() {
            return S3Client.builder().httpClient(UrlConnectionHttpClient.create()).region(Region.US_EAST_1)
                    .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))
                    .endpointOverride(URI.create(endpoint)).forcePathStyle(true)
                    .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                    .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED).build();
        }

        BlobContainerClient container() {
            return new BlobServiceClientBuilder().endpoint(endpoint).httpClient(new JdkHttpClientBuilder().build())
                    .credential(new StorageSharedKeyCredential(AZURITE_ACCOUNT, AZURITE_KEY)).buildClient().getBlobContainerClient(BUCKET);
        }
    }

    static String env(String name, String fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : v;
    }

    /** A stand-in OAuth token endpoint for the service-account key the GCS tests sign in with. */
    static final class Tokens {
        private static HttpServer server;
        private static String json;

        static synchronized String keyJson() {
            if (json != null) return json;
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                server.createContext("/token", x -> {
                    x.getRequestBody().readAllBytes();
                    byte[] b = "{\"access_token\":\"test-token\",\"expires_in\":3600,\"token_type\":\"Bearer\"}".getBytes(StandardCharsets.UTF_8);
                    x.getResponseHeaders().add("Content-Type", "application/json");
                    x.sendResponseHeaders(200, b.length);
                    x.getResponseBody().write(b);
                    x.close();
                });
                server.start();
                KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
                g.initialize(2048);
                String pem = "-----BEGIN PRIVATE KEY-----\\n"
                        + Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(g.generateKeyPair().getPrivate().getEncoded()).replace("\n", "\\n")
                        + "\\n-----END PRIVATE KEY-----\\n";
                json = "{\"type\":\"service_account\",\"project_id\":\"test\",\"private_key_id\":\"k1\",\"private_key\":\"" + pem
                        + "\",\"client_email\":\"etl@test.iam.gserviceaccount.com\",\"client_id\":\"1\",\"token_uri\":\"http://127.0.0.1:"
                        + server.getAddress().getPort() + "/token\"}";
                return json;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        static synchronized void stop() {
            if (server != null) server.stop(0);
        }
    }

    @AfterAll
    static void stopTokens() {
        Tokens.stop();
    }

    @TempDir
    Path tmp;

    static String prefix() {
        return "t-" + UUID.randomUUID().toString().substring(0, 8) + "/";
    }

    static OutputConfiguration out(Storage s, List<Column> schema) {
        OutputConfiguration c = new OutputConfiguration();
        c.setStorage(s);
        c.setSchema(schema);
        return c;
    }

    static InputConfiguration in(Storage s, List<Column> schema) {
        InputConfiguration c = new InputConfiguration();
        c.setStorage(s);
        c.setSchema(schema);
        return c;
    }

    @ParameterizedTest
    @EnumSource(Cloud.class)
    void oneFile(Cloud cloud) throws IOException {
        cloud.need();
        String p = prefix();
        Storage s = cloud.storage(p + "sales.parquet");
        Date day = FolderTest.day(2026, 12, 4);
        Object[] row = {1, "Ada", new BigDecimal("12.50"), new BigDecimal("-12345678901234.5678"), new BigDecimal("-123456789012345678901234.123456"),
            new BigDecimal("0.0000000001"), day, RoundTripTest.at("2026-12-04T21:15:30.123+01:00"), 9_000_000_000L, 1.5d, 2.25f, true,
            new byte[] {1, 2, 3}, (short) -7, "x"};
        assertEquals(1, Rows.write(out(s, RoundTripTest.schema()), List.<Object[]>of(row, new Object[15])));
        List<Object[]> back = Rows.read(in(s, RoundTripTest.schema())).rows();
        assertEquals(2, back.size());
        Object[] a = back.get(0);
        assertEquals("Ada", a[1]);
        assertEquals(new BigDecimal("-123456789012345678901234.123456"), a[4]);
        assertEquals(day, a[6]);
        assertArrayEquals(new byte[] {1, 2, 3}, (byte[]) a[12]);
        assertEquals("x", a[14]);

        // If the file exists: a numbered new file, the file replaced, or an error
        try (Store store = Store.of(s)) {
            Outputs o = Outputs.of(out(s, RoundTripTest.schema()), store);
            o.write(row);
            o.close();
            String expected = switch (cloud) {
                case S3 -> "s3://" + BUCKET + "/" + p + "sales_1.parquet";
                case GCS -> "gs://" + BUCKET + "/" + p + "sales_1.parquet";
                case ADLS -> "abfss://" + BUCKET + "@" + AZURITE_ACCOUNT + ".dfs.core.windows.net/" + p + "sales_1.parquet";
            };
            assertEquals(expected, o.fileName());
            assertTrue(store.exists(p + "sales_1.parquet"));
        }
        OutputConfiguration stop = out(s, RoundTripTest.schema());
        stop.setIfExists(IfExists.ERROR);
        IOException e = assertThrows(IOException.class, () -> Rows.write(stop, List.<Object[]>of(row)));
        assertTrue(e.getMessage().contains("exists already"), e.getMessage());
        OutputConfiguration replace = out(s, RoundTripTest.schema());
        replace.setIfExists(IfExists.REPLACE);
        Rows.write(replace, List.<Object[]>of(row, row, row));
        assertEquals(3, Rows.read(in(s, RoundTripTest.schema())).rows().size());

        // a file that is not there
        IOException none = assertThrows(IOException.class, () -> Rows.read(in(cloud.storage(p + "nope.parquet"), RoundTripTest.schema())));
        assertTrue(none.getMessage().contains("there is no file"), none.getMessage());
    }

    static List<Column> textSchema() {
        return List.of(Rows.col("id", "Integer"), Rows.col("text", "String"));
    }

    static List<Object[]> textRows(int n) {
        Random r = new Random(42);
        List<Object[]> rows = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            byte[] b = new byte[90];
            r.nextBytes(b);
            rows.add(new Object[] {i, Base64.getEncoder().encodeToString(b)});
        }
        return rows;
    }

    /** About 12 MB in 1 MB row groups: sent in parts, read back by ranges. */
    @ParameterizedTest
    @EnumSource(Cloud.class)
    void aLargeFileInParts(Cloud cloud) throws IOException {
        cloud.need();
        String p = prefix();
        Storage s = cloud.storage(p + "big.parquet");
        OutputConfiguration o = out(s, textSchema());
        o.setCompression(Compression.NONE);
        o.setDictionary(false);
        o.setRowGroupSizeMb(1);
        Rows.write(o, textRows(100_000));
        try (Store store = Store.of(s)) {
            long size = store.list(p).files().stream().filter(f -> f.path().endsWith("big.parquet")).findFirst().orElseThrow().size();
            assertTrue(size > Remote.PART, "size " + size);
        }
        List<Object[]> back = Rows.read(in(s, textSchema())).rows();
        assertEquals(100_000, back.size());
        assertEquals(textRows(100_000).get(77_777)[1], back.get(77_777)[1]);
        // only the column asked for is fetched: the file is still read whole for it
        List<Object[]> ids = Rows.read(in(s, List.of(Rows.col("id", "Integer")))).rows();
        assertEquals(99_999, ids.get(99_999)[0]);
    }

    /** A file dropped after an error never appears, even with parts sent already. */
    @ParameterizedTest
    @EnumSource(Cloud.class)
    void aDroppedFileNeverAppears(Cloud cloud) throws IOException {
        cloud.need();
        String p = prefix();
        Storage s = cloud.storage(p + "dropped.parquet");
        OutputConfiguration o = out(s, textSchema());
        o.setCompression(Compression.NONE);
        o.setDictionary(false);
        o.setRowGroupSizeMb(1);
        try (Store store = Store.of(s)) {
            Outputs out = Outputs.of(o, store);
            for (Object[] r : textRows(100_000)) out.write(r); // more than a part is sent
            out.abort();
            assertFalse(store.exists(p + "dropped.parquet"));
            Outputs small = Outputs.of(o, store);
            small.write(textRows(1).get(0));
            small.abort();
            assertFalse(store.exists(p + "dropped.parquet"));
        }
    }

    @ParameterizedTest
    @EnumSource(Cloud.class)
    void partitionedFolders(Cloud cloud) throws IOException {
        cloud.need();
        String p = prefix() + "sales";
        OutputConfiguration o = out(cloud.storage(p), FolderTest.schema());
        o.setWrite(WriteMode.PARTITIONED);
        o.setPartitionColumns(List.of("country", "year"));
        assertEquals(6, Rows.write(o, FolderTest.sales()));

        InputConfiguration i = in(cloud.storage(p), FolderTest.schema());
        i.setRead(ReadMode.FOLDER);
        assertEquals(12, Rows.read(i).rows().size());
        i.setPartitionFilter(List.of(new PartitionFilter("country", "SE,NO"), new PartitionFilter("year", "2025")));
        Rows.Read some = Rows.read(i);
        assertEquals(Set.of(1, 2, 4, 5), some.rows().stream().map(r -> (Integer) r[0]).collect(Collectors.toSet()));
        assertEquals(2, some.files());

        // Replace the partitions written: SE's old files go once the new ones are complete
        OutputConfiguration replace = out(cloud.storage(p), FolderTest.schema());
        replace.setWrite(WriteMode.PARTITIONED);
        replace.setPartitionColumns(List.of("country", "year"));
        replace.setExistingData(ExistingData.REPLACE);
        Rows.write(replace, FolderTest.sales().stream().filter(r -> r[1].equals("SE")).map(r -> new Object[] {r[0], r[1], r[2], new BigDecimal("0.00"), r[4]}).toList());
        InputConfiguration all = in(cloud.storage(p), FolderTest.schema());
        all.setRead(ReadMode.FOLDER);
        List<Object[]> rows = Rows.read(all).rows();
        assertEquals(12, rows.size());
        assertTrue(rows.stream().filter(r -> r[1].equals("SE")).allMatch(r -> new BigDecimal("0.00").equals(r[3])));
        assertTrue(rows.stream().filter(r -> r[1].equals("NO")).noneMatch(r -> new BigDecimal("0.00").equals(r[3])));

        // Stop with an error
        OutputConfiguration stop = out(cloud.storage(p), FolderTest.schema());
        stop.setWrite(WriteMode.PARTITIONED);
        stop.setExistingData(ExistingData.ERROR);
        assertThrows(IOException.class, () -> Rows.write(stop, FolderTest.sales()));

        // a folder with nothing in it
        InputConfiguration nothing = in(cloud.storage(prefix() + "none"), FolderTest.schema());
        nothing.setRead(ReadMode.FOLDER);
        IOException e = assertThrows(IOException.class, () -> Rows.read(nothing));
        assertTrue(e.getMessage().contains("there is no folder"), e.getMessage());
    }

    /* ---------------- the other sign-ins ---------------- */

    static void roundTrip(Storage s) throws IOException {
        Rows.write(out(s, textSchema()), textRows(3));
        assertEquals(3, Rows.read(in(s, textSchema())).rows().size());
    }

    @Test
    void s3DefaultCredentialsAndAssumeRole() throws IOException {
        Cloud.S3.need();
        String id = System.getProperty("aws.accessKeyId");
        String secret = System.getProperty("aws.secretAccessKey");
        System.setProperty("aws.accessKeyId", "test");
        System.setProperty("aws.secretAccessKey", "test");
        try {
            roundTrip(Cloud.S3.storage(prefix() + "default.parquet").s3SignIn(S3SignIn.DEFAULT));
            roundTrip(Cloud.S3.storage(prefix() + "role.parquet").s3SignIn(S3SignIn.ASSUME_ROLE)
                    .role("arn:aws:iam::123456789012:role/ophiron-etl", "ext-1", "ophiron-test"));
        } finally {
            if (id == null) System.clearProperty("aws.accessKeyId"); else System.setProperty("aws.accessKeyId", id);
            if (secret == null) System.clearProperty("aws.secretAccessKey"); else System.setProperty("aws.secretAccessKey", secret);
        }
    }

    @Test
    void gcsKeyFile() throws IOException {
        Cloud.GCS.need();
        Path key = tmp.resolve("key.json");
        Files.writeString(key, Tokens.keyJson());
        roundTrip(Cloud.GCS.storage(prefix() + "keyfile.parquet").keyJson(null).keyFile(key.toString()));
    }

    @Test
    void adlsSasToken() throws IOException {
        Cloud.ADLS.need();
        String sas = Cloud.ADLS.container().generateSas(new BlobServiceSasSignatureValues(OffsetDateTime.now().plusHours(1),
                BlobContainerSasPermission.parse("racwdl")));
        roundTrip(Cloud.ADLS.storage(prefix() + "sas.parquet").accountKey(null).adlsSignIn(AdlsSignIn.SAS_TOKEN).sasToken("?" + sas));
    }
}
