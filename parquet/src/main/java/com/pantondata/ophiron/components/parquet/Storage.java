package com.pantondata.ophiron.components.parquet;

import java.io.Serializable;
import org.talend.sdk.component.api.configuration.Option;
import org.talend.sdk.component.api.configuration.condition.ActiveIf;
import org.talend.sdk.component.api.configuration.condition.ActiveIfs;
import org.talend.sdk.component.api.configuration.constraint.Required;
import org.talend.sdk.component.api.configuration.ui.DefaultValue;
import org.talend.sdk.component.api.configuration.ui.layout.GridLayout;
import org.talend.sdk.component.api.configuration.ui.widget.Credential;
import org.talend.sdk.component.api.meta.Documentation;

/**
 * Where the Parquet files are: the Job Engine's disk (Local), or Amazon S3, Google Cloud Storage or Azure Data Lake
 * Storage Gen2, with the place and the sign-in. Only the chosen Location's settings show, and of the sign-in only the
 * chosen method's. A job made before 1.1.0 has no Location: it is Local.
 */
@GridLayout({
    @GridLayout.Row("location"),
    @GridLayout.Row({"bucket", "region"}), @GridLayout.Row({"account", "container"}), @GridLayout.Row("path"),
    @GridLayout.Row({"endpoint", "pathStyle"}),
    @GridLayout.Row("s3SignIn"), @GridLayout.Row("gcsSignIn"), @GridLayout.Row("adlsSignIn"),
    @GridLayout.Row("accessKeyId"), @GridLayout.Row("secretAccessKey"), @GridLayout.Row("sessionToken"),
    @GridLayout.Row("roleArn"), @GridLayout.Row({"externalId", "sessionName"}),
    @GridLayout.Row("keyFile"), @GridLayout.Row("keyJson"),
    @GridLayout.Row("accountKey"), @GridLayout.Row("sasToken"),
    @GridLayout.Row({"tenantId", "clientId"}), @GridLayout.Row("clientSecret")})
public class Storage implements Serializable {

    private static final long serialVersionUID = 1L;

    @Option
    @DefaultValue("LOCAL")
    @Documentation("Where the files are: the Job Engine's disk, Amazon S3, Google Cloud Storage or Azure Data Lake Storage Gen2.")
    private Location location = Location.LOCAL;

    /* ---------------- the place ---------------- */

    @Option
    @Required
    @ActiveIf(target = "location", value = {"S3", "GCS"})
    @Documentation("The bucket.")
    private String bucket;

    @Option
    @ActiveIf(target = "location", value = "S3")
    @Documentation("The bucket's AWS region (eu-north-1). Empty: the Job Engine's default region, else us-east-1.")
    private String region;

    @Option
    @Required
    @ActiveIf(target = "location", value = "ADLS")
    @Documentation("The storage account's name.")
    private String account;

    @Option
    @Required
    @ActiveIf(target = "location", value = "ADLS")
    @Documentation("The container (file system).")
    private String container;

    @Option
    @Required
    @ActiveIf(target = "location", value = {"S3", "GCS", "ADLS"})
    @Documentation("The file, or the folder, in the bucket or container: orders/2025/sales.parquet, orders/ (no leading /).")
    private String path;

    @Option
    @ActiveIf(target = "location", value = {"S3", "GCS", "ADLS"})
    @Documentation("Another endpoint: S3-compatible storage (MinIO, SeaweedFS, Ceph, R2, Wasabi), an emulator, a private"
            + " endpoint or a sovereign cloud. Empty: the cloud's own.")
    private String endpoint;

    @Option
    @ActiveIf(target = "location", value = "S3")
    @Documentation("Address buckets as endpoint/bucket rather than bucket.endpoint, as most S3-compatible storage needs.")
    private boolean pathStyle;

    /* ---------------- sign-in ---------------- */

    @Option
    @DefaultValue("ACCESS_KEY")
    @ActiveIf(target = "location", value = "S3")
    @Documentation("How to sign in to Amazon S3.")
    private S3SignIn s3SignIn = S3SignIn.ACCESS_KEY;

    @Option
    @DefaultValue("SERVICE_ACCOUNT_KEY")
    @ActiveIf(target = "location", value = "GCS")
    @Documentation("How to sign in to Google Cloud Storage.")
    private GcsSignIn gcsSignIn = GcsSignIn.SERVICE_ACCOUNT_KEY;

    @Option
    @DefaultValue("ACCOUNT_KEY")
    @ActiveIf(target = "location", value = "ADLS")
    @Documentation("How to sign in to the storage account.")
    private AdlsSignIn adlsSignIn = AdlsSignIn.ACCOUNT_KEY;

    @Option
    @Required
    @ActiveIfs(operator = ActiveIfs.Operator.AND, value = {
        @ActiveIf(target = "location", value = "S3"), @ActiveIf(target = "s3SignIn", value = "ACCESS_KEY")})
    @Documentation("The access key ID.")
    private String accessKeyId;

    @Option
    @Credential
    @ActiveIfs(operator = ActiveIfs.Operator.AND, value = {
        @ActiveIf(target = "location", value = "S3"), @ActiveIf(target = "s3SignIn", value = "ACCESS_KEY")})
    @Documentation("The secret access key.")
    private String secretAccessKey;

    @Option
    @Credential
    @ActiveIfs(operator = ActiveIfs.Operator.AND, value = {
        @ActiveIf(target = "location", value = "S3"), @ActiveIf(target = "s3SignIn", value = "ACCESS_KEY")})
    @Documentation("A session token, with temporary credentials only.")
    private String sessionToken;

    @Option
    @Required
    @ActiveIfs(operator = ActiveIfs.Operator.AND, value = {
        @ActiveIf(target = "location", value = "S3"), @ActiveIf(target = "s3SignIn", value = "ASSUME_ROLE")})
    @Documentation("The role to assume (arn:aws:iam::123456789012:role/ophiron-etl), with the Job Engine's default credentials.")
    private String roleArn;

    @Option
    @ActiveIfs(operator = ActiveIfs.Operator.AND, value = {
        @ActiveIf(target = "location", value = "S3"), @ActiveIf(target = "s3SignIn", value = "ASSUME_ROLE")})
    @Documentation("The external ID the role asks for, if any.")
    private String externalId;

    @Option
    @ActiveIfs(operator = ActiveIfs.Operator.AND, value = {
        @ActiveIf(target = "location", value = "S3"), @ActiveIf(target = "s3SignIn", value = "ASSUME_ROLE")})
    @Documentation("The session's name, seen in AWS CloudTrail. Empty: ophiron.")
    private String sessionName;

    @Option
    @ActiveIfs(operator = ActiveIfs.Operator.AND, value = {
        @ActiveIf(target = "location", value = "GCS"), @ActiveIf(target = "gcsSignIn", value = "SERVICE_ACCOUNT_KEY")})
    @Documentation("The service account's JSON key file, on the Job Engine's machine. Or give the key itself below.")
    private String keyFile;

    @Option
    @Credential
    @ActiveIfs(operator = ActiveIfs.Operator.AND, value = {
        @ActiveIf(target = "location", value = "GCS"), @ActiveIf(target = "gcsSignIn", value = "SERVICE_ACCOUNT_KEY")})
    @Documentation("The service account's JSON key itself, instead of a key file.")
    private String keyJson;

    @Option
    @Credential
    @ActiveIfs(operator = ActiveIfs.Operator.AND, value = {
        @ActiveIf(target = "location", value = "ADLS"), @ActiveIf(target = "adlsSignIn", value = "ACCOUNT_KEY")})
    @Documentation("The storage account's key.")
    private String accountKey;

    @Option
    @Credential
    @ActiveIfs(operator = ActiveIfs.Operator.AND, value = {
        @ActiveIf(target = "location", value = "ADLS"), @ActiveIf(target = "adlsSignIn", value = "SAS_TOKEN")})
    @Documentation("A shared access signature (sv=...&sig=...), of the account or of the container.")
    private String sasToken;

    @Option
    @Required
    @ActiveIfs(operator = ActiveIfs.Operator.AND, value = {
        @ActiveIf(target = "location", value = "ADLS"), @ActiveIf(target = "adlsSignIn", value = "SERVICE_PRINCIPAL")})
    @Documentation("The Microsoft Entra tenant (directory) ID.")
    private String tenantId;

    @Option
    @Required
    @ActiveIfs(operator = ActiveIfs.Operator.AND, value = {
        @ActiveIf(target = "location", value = "ADLS"), @ActiveIf(target = "adlsSignIn", value = "SERVICE_PRINCIPAL")})
    @Documentation("The application (client) ID.")
    private String clientId;

    @Option
    @Credential
    @ActiveIfs(operator = ActiveIfs.Operator.AND, value = {
        @ActiveIf(target = "location", value = "ADLS"), @ActiveIf(target = "adlsSignIn", value = "SERVICE_PRINCIPAL")})
    @Documentation("The application's client secret.")
    private String clientSecret;

    public Location getLocation() {
        return location == null ? Location.LOCAL : location;
    }

    public Storage location(Location l) {
        this.location = l;
        return this;
    }

    public String getBucket() {
        return bucket;
    }

    public Storage bucket(String b) {
        this.bucket = b;
        return this;
    }

    public String getRegion() {
        return region;
    }

    public Storage region(String r) {
        this.region = r;
        return this;
    }

    public String getAccount() {
        return account;
    }

    public Storage account(String a) {
        this.account = a;
        return this;
    }

    public String getContainer() {
        return container;
    }

    public Storage container(String c) {
        this.container = c;
        return this;
    }

    public String getPath() {
        return path;
    }

    public Storage path(String p) {
        this.path = p;
        return this;
    }

    public String getEndpoint() {
        return endpoint;
    }

    public Storage endpoint(String e) {
        this.endpoint = e;
        return this;
    }

    public boolean isPathStyle() {
        return pathStyle;
    }

    public Storage pathStyle(boolean p) {
        this.pathStyle = p;
        return this;
    }

    public S3SignIn getS3SignIn() {
        return s3SignIn == null ? S3SignIn.ACCESS_KEY : s3SignIn;
    }

    public Storage s3SignIn(S3SignIn s) {
        this.s3SignIn = s;
        return this;
    }

    public GcsSignIn getGcsSignIn() {
        return gcsSignIn == null ? GcsSignIn.SERVICE_ACCOUNT_KEY : gcsSignIn;
    }

    public Storage gcsSignIn(GcsSignIn s) {
        this.gcsSignIn = s;
        return this;
    }

    public AdlsSignIn getAdlsSignIn() {
        return adlsSignIn == null ? AdlsSignIn.ACCOUNT_KEY : adlsSignIn;
    }

    public Storage adlsSignIn(AdlsSignIn s) {
        this.adlsSignIn = s;
        return this;
    }

    public String getAccessKeyId() {
        return accessKeyId;
    }

    public Storage accessKey(String id, String secret, String token) {
        this.accessKeyId = id;
        this.secretAccessKey = secret;
        this.sessionToken = token;
        return this;
    }

    public String getSecretAccessKey() {
        return secretAccessKey;
    }

    public String getSessionToken() {
        return sessionToken;
    }

    public String getRoleArn() {
        return roleArn;
    }

    public Storage role(String arn, String external, String session) {
        this.roleArn = arn;
        this.externalId = external;
        this.sessionName = session;
        return this;
    }

    public String getExternalId() {
        return externalId;
    }

    public String getSessionName() {
        return sessionName;
    }

    public String getKeyFile() {
        return keyFile;
    }

    public Storage keyFile(String f) {
        this.keyFile = f;
        return this;
    }

    public String getKeyJson() {
        return keyJson;
    }

    public Storage keyJson(String j) {
        this.keyJson = j;
        return this;
    }

    public String getAccountKey() {
        return accountKey;
    }

    public Storage accountKey(String k) {
        this.accountKey = k;
        return this;
    }

    public String getSasToken() {
        return sasToken;
    }

    public Storage sasToken(String t) {
        this.sasToken = t;
        return this;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getClientId() {
        return clientId;
    }

    public String getClientSecret() {
        return clientSecret;
    }

    public Storage servicePrincipal(String tenant, String client, String secret) {
        this.tenantId = tenant;
        this.clientId = client;
        this.clientSecret = secret;
        return this;
    }
}
