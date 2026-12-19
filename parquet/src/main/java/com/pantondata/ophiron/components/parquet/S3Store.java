package com.pantondata.ophiron.components.parquet;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.regions.providers.DefaultAwsRegionProviderChain;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.model.CommonPrefix;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.StsClientBuilder;
import software.amazon.awssdk.services.sts.auth.StsAssumeRoleCredentialsProvider;

/** Amazon S3, or S3-compatible storage at another endpoint (MinIO, SeaweedFS, Ceph, R2, Wasabi). */
final class S3Store implements Store {

    private final String bucket;
    private final SdkHttpClient http;
    private final StsClient sts;
    private final S3Client s3;

    S3Store(Storage s) {
        this.bucket = Store.required(s.getBucket(), "the bucket");
        this.http = UrlConnectionHttpClient.create();
        Region region = region(s.getRegion());
        URI endpoint = Store.filled(s.getEndpoint()) ? URI.create(s.getEndpoint().strip()) : null;
        AwsCredentialsProvider credentials;
        StsClient stsClient = null;
        switch (s.getS3SignIn()) {
            case ACCESS_KEY -> {
                String id = Store.required(s.getAccessKeyId(), "the access key ID");
                String secret = Store.required(s.getSecretAccessKey(), "the secret access key");
                credentials = StaticCredentialsProvider.create(Store.filled(s.getSessionToken())
                        ? AwsSessionCredentials.create(id, secret, s.getSessionToken().strip())
                        : AwsBasicCredentials.create(id, secret));
            }
            case ASSUME_ROLE -> {
                String arn = Store.required(s.getRoleArn(), "the role ARN");
                StsClientBuilder b = StsClient.builder().httpClient(http).region(region).credentialsProvider(DefaultCredentialsProvider.builder().build());
                if (endpoint != null) b.endpointOverride(endpoint);
                stsClient = b.build();
                String session = Store.filled(s.getSessionName()) ? s.getSessionName().strip() : "ophiron";
                String external = Store.filled(s.getExternalId()) ? s.getExternalId().strip() : null;
                credentials = StsAssumeRoleCredentialsProvider.builder().stsClient(stsClient)
                        .refreshRequest(r -> r.roleArn(arn).roleSessionName(session).externalId(external)).build();
            }
            default -> credentials = DefaultCredentialsProvider.builder().build();
        }
        this.sts = stsClient;
        S3ClientBuilder b = S3Client.builder().httpClient(http).region(region).credentialsProvider(credentials)
                .forcePathStyle(s.isPathStyle());
        if (endpoint != null) {
            // S3-compatible storage does not always take the newer request checksums
            b.endpointOverride(endpoint)
                    .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                    .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED);
        }
        this.s3 = b.build();
    }

    /** The region asked for; else the Job Engine's default region; else us-east-1. */
    private static Region region(String setting) {
        if (Store.filled(setting)) return Region.of(setting.strip());
        try {
            return new DefaultAwsRegionProviderChain().getRegion();
        } catch (SdkException e) {
            return Region.US_EAST_1;
        }
    }

    @Override
    public String name(String path) {
        return "s3://" + bucket + "/" + path;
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

    private IOException failed(String what, String path, SdkException e) {
        return new IOException("Parquet: could not " + what + " " + name(path) + ": " + e.getMessage(), e);
    }

    @Override
    public boolean exists(String path) throws IOException {
        try {
            s3.headObject(r -> r.bucket(bucket).key(path));
            return true;
        } catch (NoSuchKeyException e) {
            return false;
        } catch (S3Exception e) {
            if (e.statusCode() == 404) return false;
            throw failed("look for", path, e);
        } catch (SdkException e) {
            throw failed("look for", path, e);
        }
    }

    @Override
    public org.apache.parquet.io.InputFile input(String path) throws IOException {
        HeadObjectResponse head;
        try {
            head = s3.headObject(r -> r.bucket(bucket).key(path));
        } catch (S3Exception e) {
            if (e.statusCode() == 404) throw new IOException("Parquet Input: there is no file " + name(path) + ".");
            throw failed("read", path, e);
        } catch (SdkException e) {
            throw failed("read", path, e);
        }
        return new Remote.RangedFile(head.contentLength()) {
            @Override
            int read(long pos, byte[] b, int off, int len) throws IOException {
                try {
                    ResponseBytes<GetObjectResponse> got = s3.getObjectAsBytes(r -> r.bucket(bucket).key(path).range("bytes=" + pos + "-" + (pos + len - 1)));
                    byte[] data = got.asByteArrayUnsafe();
                    int n = Math.min(len, data.length);
                    System.arraycopy(data, 0, b, off, n);
                    return n;
                } catch (SdkException e) {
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
                    private String uploadId;
                    private final List<CompletedPart> done = new ArrayList<>();

                    @Override
                    void sendPart(int n, byte[] data, int len) throws IOException {
                        try {
                            if (uploadId == null) uploadId = s3.createMultipartUpload(r -> r.bucket(bucket).key(path)).uploadId();
                            String etag = s3.uploadPart(r -> r.bucket(bucket).key(path).uploadId(uploadId).partNumber(n),
                                    RequestBody.fromBytes(java.util.Arrays.copyOf(data, len))).eTag();
                            done.add(CompletedPart.builder().partNumber(n).eTag(etag).build());
                        } catch (SdkException e) {
                            throw failed("write", path, e);
                        }
                    }

                    @Override
                    void complete(int parts) throws IOException {
                        try {
                            s3.completeMultipartUpload(r -> r.bucket(bucket).key(path).uploadId(uploadId).multipartUpload(m -> m.parts(done)));
                        } catch (SdkException e) {
                            throw failed("write", path, e);
                        }
                    }

                    @Override
                    void sendWhole(byte[] data, int len) throws IOException {
                        try {
                            s3.putObject(r -> r.bucket(bucket).key(path), RequestBody.fromBytes(java.util.Arrays.copyOf(data, len)));
                        } catch (SdkException e) {
                            throw failed("write", path, e);
                        }
                    }

                    @Override
                    void cancel(int parts) {
                        if (uploadId == null) return;
                        try {
                            s3.abortMultipartUpload(r -> r.bucket(bucket).key(path).uploadId(uploadId));
                        } catch (SdkException ignored) {
                            // an unfinished upload never becomes a file
                        }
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
            ListObjectsV2Request req = ListObjectsV2Request.builder().bucket(bucket).prefix(folder).delimiter("/").build();
            for (ListObjectsV2Response page : s3.listObjectsV2Paginator(req)) {
                for (S3Object o : page.contents()) {
                    if (!o.key().equals(folder)) files.add(new Entry(o.key(), o.size()));
                }
                for (CommonPrefix p : page.commonPrefixes()) folders.add(p.prefix());
            }
        } catch (SdkException e) {
            throw failed("list", folder, e);
        }
        return new Listing(files, folders);
    }

    @Override
    public void delete(String path) throws IOException {
        try {
            s3.deleteObject(r -> r.bucket(bucket).key(path));
        } catch (SdkException e) {
            throw failed("delete", path, e);
        }
    }

    @Override
    public boolean folderExists(String folder) throws IOException {
        try {
            return s3.listObjectsV2(r -> r.bucket(bucket).prefix(folder).maxKeys(1)).keyCount() > 0;
        } catch (SdkException e) {
            throw failed("list", folder, e);
        }
    }

    @Override
    public void close() {
        s3.close();
        if (sts != null) sts.close();
        http.close();
    }
}
