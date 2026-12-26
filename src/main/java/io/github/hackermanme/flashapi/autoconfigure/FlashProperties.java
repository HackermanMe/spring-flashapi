package io.github.hackermanme.flashapi.autoconfigure;

import java.util.ArrayList;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for FlashAPI.
 * Bound to "flashapi.*" in application.yml/properties.
 */
@ConfigurationProperties(prefix = "flashapi")
public class FlashProperties {

    private String basePath = "/api";
    private int defaultPageSize = 20;
    private int maxPageSize = 100;
    /** Refuse unknown filters instead of ignoring them. */
    private boolean strictFilters = true;
    /** Answers {base-path}/describe: the entities as the caller may use them. */
    private boolean describe = true;
    private AuditProperties audit = new AuditProperties();
    private SoftDeleteProperties softDelete = new SoftDeleteProperties();
    private ExportProperties export = new ExportProperties();
    private BulkProperties bulk = new BulkProperties();
    private final ImportProperties importing = new ImportProperties();
    private Toggle crud = new Toggle();
    private Toggle cache = new Toggle();
    private RateLimitProperties rateLimit = new RateLimitProperties();
    private boolean endpointsOnly = false;
    /** Header carrying the correlation id, empty to leave requests alone. */
    private String correlationHeader = "X-Correlation-Id";
    private PermissionProperties permissions = new PermissionProperties();
    private ScopeProperties scope = new ScopeProperties();
    private RelationProperties relations = new RelationProperties();
    private OpenApiProperties openapi = new OpenApiProperties();
    private TenantProperties tenant = new TenantProperties();
    private WebhookProperties webhook = new WebhookProperties();
    private DashboardProperties dashboard = new DashboardProperties();
    private WebSocketProperties websocket = new WebSocketProperties();

    private final McpProperties mcp = new McpProperties();

    public McpProperties getMcp() { return mcp; }

    public String getBasePath() { return basePath; }
    public void setBasePath(String basePath) { this.basePath = basePath; }

    public int getDefaultPageSize() { return defaultPageSize; }
    public void setDefaultPageSize(int defaultPageSize) { this.defaultPageSize = defaultPageSize; }

    public int getMaxPageSize() { return maxPageSize; }
    public void setMaxPageSize(int maxPageSize) { this.maxPageSize = maxPageSize; }

    public boolean isStrictFilters() { return strictFilters; }
    public void setStrictFilters(boolean strictFilters) { this.strictFilters = strictFilters; }

    public boolean isDescribe() { return describe; }
    public void setDescribe(boolean describe) { this.describe = describe; }

    public AuditProperties getAudit() { return audit; }
    public void setAudit(AuditProperties audit) { this.audit = audit; }

    public SoftDeleteProperties getSoftDelete() { return softDelete; }
    public void setSoftDelete(SoftDeleteProperties softDelete) { this.softDelete = softDelete; }

    public ExportProperties getExport() { return export; }
    public void setExport(ExportProperties export) { this.export = export; }

    public ScopeProperties getScope() { return scope; }
    public void setScope(ScopeProperties scope) { this.scope = scope; }
    public PermissionProperties getPermissions() { return permissions; }
    public void setPermissions(PermissionProperties permissions) { this.permissions = permissions; }
    public Toggle getCrud() { return crud; }
    public void setCrud(Toggle crud) { this.crud = crud; }
    public Toggle getCache() { return cache; }
    public void setCache(Toggle cache) { this.cache = cache; }
    public RateLimitProperties getRateLimit() { return rateLimit; }
    public void setRateLimit(RateLimitProperties rateLimit) { this.rateLimit = rateLimit; }

    /** Only generate write endpoints backed by a {@code @FlashService} of the application. */
    public boolean isEndpointsOnly() { return endpointsOnly; }
    public void setEndpointsOnly(boolean endpointsOnly) { this.endpointsOnly = endpointsOnly; }
    public String getCorrelationHeader() { return correlationHeader; }
    public void setCorrelationHeader(String correlationHeader) { this.correlationHeader = correlationHeader; }

    public ImportProperties getImport() { return importing; }
    public BulkProperties getBulk() { return bulk; }
    public void setBulk(BulkProperties bulk) { this.bulk = bulk; }

    public RelationProperties getRelations() { return relations; }
    public void setRelations(RelationProperties relations) { this.relations = relations; }

    public OpenApiProperties getOpenapi() { return openapi; }
    public void setOpenapi(OpenApiProperties openapi) { this.openapi = openapi; }

    public TenantProperties getTenant() { return tenant; }
    public void setTenant(TenantProperties tenant) { this.tenant = tenant; }

    public WebhookProperties getWebhook() { return webhook; }
    public void setWebhook(WebhookProperties webhook) { this.webhook = webhook; }

    public DashboardProperties getDashboard() { return dashboard; }
    public void setDashboard(DashboardProperties dashboard) { this.dashboard = dashboard; }

    public WebSocketProperties getWebsocket() { return websocket; }
    public void setWebsocket(WebSocketProperties websocket) { this.websocket = websocket; }

    /** The Model Context Protocol server: AI agents use the entities as tools. */
    public static class McpProperties {
        private boolean enabled = false;
        /** Signs what waits for an approval. At least 32 characters, the same on every instance. */
        private String secret;
        /** Operations a person must confirm: update, delete. */
        private List<String> approve = new ArrayList<>(List.of("delete"));
        /** How long a person has to confirm. */
        private int ttlSeconds = 900;
        /** Address of the API as people reach it (https://shop.example/api), behind a proxy. */
        private String publicUrl;
        /** Page of the application that shows what an agent asks ({@code https://shop.example/approve}). Default: a page of this server. */
        private String approvalUrl;
        /** Other sites whose pages may call the server. */
        private List<String> allowedOrigins = new ArrayList<>();

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public boolean hasSecret() { return secret != null && !secret.isBlank(); }
        public String getSecret() { return secret; }
        public void setSecret(String secret) { this.secret = secret; }
        public List<String> getApprove() { return approve; }
        public void setApprove(List<String> approve) { this.approve = approve; }
        public int getTtlSeconds() { return ttlSeconds; }
        public void setTtlSeconds(int ttlSeconds) { this.ttlSeconds = ttlSeconds; }
        public String getPublicUrl() { return publicUrl; }
        public void setPublicUrl(String publicUrl) { this.publicUrl = publicUrl; }
        public String getApprovalUrl() { return approvalUrl; }
        public void setApprovalUrl(String approvalUrl) { this.approvalUrl = approvalUrl; }
        public List<String> getAllowedOrigins() { return allowedOrigins; }
        public void setAllowedOrigins(List<String> allowedOrigins) { this.allowedOrigins = allowedOrigins; }
    }

    public static class ScopeProperties {
        private String claim = "data_scopes";

        public String getClaim() { return claim; }
        public void setClaim(String claim) { this.claim = claim; }
    }

    public static class PermissionProperties {
        private int cacheSeconds = 30;

        public int getCacheSeconds() { return cacheSeconds; }
        public void setCacheSeconds(int cacheSeconds) { this.cacheSeconds = cacheSeconds; }
    }

    /** A feature with nothing to configure but whether it is on. */
    public static class Toggle {
        private boolean enabled = true;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
    }

    public static class RateLimitProperties extends Toggle {
        public enum Store { MEMORY, JDBC, REDIS }

        /** Where requests are counted. Memory counts for each instance apart. */
        private Store store = Store.MEMORY;

        public Store getStore() { return store; }
        public void setStore(Store store) { this.store = store; }
    }

    public static class ImportProperties {
        private boolean enabled = true;
        /** Rows accepted in one file. */
        private int maxRows = 10_000;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public int getMaxRows() { return maxRows; }
        public void setMaxRows(int maxRows) { this.maxRows = maxRows; }
    }

    public static class BulkProperties {
        private boolean enabled = true;
        private int maxItems = 100;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public int getMaxItems() { return maxItems; }
        public void setMaxItems(int maxItems) { this.maxItems = maxItems; }
    }

    public static class RelationProperties {
        private int maxDepth = 1;

        public int getMaxDepth() { return maxDepth; }
        public void setMaxDepth(int maxDepth) { this.maxDepth = maxDepth; }
    }

    public static class ExportProperties {
        private int maxRows = 0;
        private String reportsPath = "flashapi/reports";
        private boolean enabled = true;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public int getMaxRows() { return maxRows; }
        public void setMaxRows(int maxRows) { this.maxRows = maxRows; }

        public String getReportsPath() { return reportsPath; }
        public void setReportsPath(String reportsPath) { this.reportsPath = reportsPath; }

        private final BackgroundProperties background = new BackgroundProperties();

        public BackgroundProperties getBackground() { return background; }
    }

    /** Large exports produced in the background. Off until a directory is given. */
    public static class BackgroundProperties {
        /** Where files are kept; share it between instances. */
        private String directory;
        /** Exports above this number of rows run in the background. */
        private int threshold = 10_000;
        private int retentionHours = 24;
        /** Exports one user can have running at the same time. */
        private int maxPerUser = 3;
        private int threads = 2;

        public String getDirectory() { return directory; }
        public void setDirectory(String directory) { this.directory = directory; }

        public int getThreshold() { return threshold; }
        public void setThreshold(int threshold) { this.threshold = threshold; }

        public int getRetentionHours() { return retentionHours; }
        public void setRetentionHours(int retentionHours) { this.retentionHours = retentionHours; }

        public int getMaxPerUser() { return maxPerUser; }
        public void setMaxPerUser(int maxPerUser) { this.maxPerUser = maxPerUser; }

        public int getThreads() { return threads; }
        public void setThreads(int threads) { this.threads = threads; }
    }

    /** Copies audit entries to a central service. */
    public static class HttpSinkProperties {
        private String url;
        /** Value of the Authorization header. */
        private String authorization;
        private int timeoutSeconds = 10;

        public String getUrl() { return url; }
        public void setUrl(String url) { this.url = url; }
        public String getAuthorization() { return authorization; }
        public void setAuthorization(String authorization) { this.authorization = authorization; }
        public int getTimeoutSeconds() { return timeoutSeconds; }
        public void setTimeoutSeconds(int timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }
    }

    public static class AuditProperties {
        private boolean enabled = true;
        private String tableName = "flash_audit_log";
        /** Seals the entries with HMAC-SHA256, each one on top of the one before. */
        private String chainSecret;
        /** Role or permission that may call the verification endpoint. */
        private String verifyPermission = "ADMIN";
        private final HttpSinkProperties http = new HttpSinkProperties();

        public String getChainSecret() { return chainSecret; }
        public void setChainSecret(String chainSecret) { this.chainSecret = chainSecret; }
        public String getVerifyPermission() { return verifyPermission; }
        public void setVerifyPermission(String verifyPermission) { this.verifyPermission = verifyPermission; }
        public HttpSinkProperties getHttp() { return http; }

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        /** @deprecated never applied: the table is always {@code flash_audit_log}. */
        @Deprecated
        public String getTableName() { return tableName; }
        public void setTableName(String tableName) { this.tableName = tableName; }
    }

    public static class SoftDeleteProperties {
        private String attributeName = "deletedAt";

        public String getAttributeName() { return attributeName; }
        public void setAttributeName(String attributeName) { this.attributeName = attributeName; }
    }

    public static class TenantProperties {
        private String headerName = "X-Tenant-Id";

        public String getHeaderName() { return headerName; }
        public void setHeaderName(String headerName) { this.headerName = headerName; }

        /** Clients can set the header themselves: enable only behind a proxy that overwrites it. */
        private boolean trustHeader = false;
        private Source source = Source.HEADER;
        private String claim = "tenant_id";
        private String issuerPattern;

        public enum Source { HEADER, JWT_CLAIM, ISSUER }

        public Source getSource() { return source; }
        public void setSource(Source source) { this.source = source; }
        public String getClaim() { return claim; }
        public void setClaim(String claim) { this.claim = claim; }
        public String getIssuerPattern() { return issuerPattern; }
        public void setIssuerPattern(String issuerPattern) { this.issuerPattern = issuerPattern; }

        public boolean isTrustHeader() { return trustHeader; }
        public void setTrustHeader(boolean trustHeader) { this.trustHeader = trustHeader; }
    }

    public static class WebhookProperties {
        private boolean enabled = true;
        private List<String> urls = new ArrayList<>();
        private int maxRetries = 3;
        private int timeoutSeconds = 10;
        /** Signs every request with HMAC-SHA256, in the X-FlashAPI-Signature header. */
        private String secret;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public List<String> getUrls() { return urls; }
        public void setUrls(List<String> urls) { this.urls = urls; }

        public int getMaxRetries() { return maxRetries; }
        public void setMaxRetries(int maxRetries) { this.maxRetries = maxRetries; }

        public int getTimeoutSeconds() { return timeoutSeconds; }
        public void setTimeoutSeconds(int timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }

        public String getSecret() { return secret; }
        public void setSecret(String secret) { this.secret = secret; }
    }

    public static class DashboardProperties {
        private boolean enabled = false;
        private String path = "/api/dashboard";
        private String role = "ADMIN";

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public String getPath() { return path; }
        public void setPath(String path) { this.path = path; }

        public String getRole() { return role; }
        public void setRole(String role) { this.role = role; }
    }

    public static class WebSocketProperties {
        public enum Relay { NONE, REDIS }

        private boolean enabled = true;
        /** How events reach the clients connected to the other instances. */
        private Relay relay = Relay.NONE;
        /** Origins allowed to open a WebSocket. Empty means same origin only. */
        private List<String> allowedOrigins = new ArrayList<>();

        public Relay getRelay() { return relay; }
        public void setRelay(Relay relay) { this.relay = relay; }

        public List<String> getAllowedOrigins() { return allowedOrigins; }
        public void setAllowedOrigins(List<String> allowedOrigins) { this.allowedOrigins = allowedOrigins; }

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
    }

    public static class OpenApiProperties {
        private boolean enabled = true;
        private String title = "FlashAPI";
        private String version = "1.0.0";
        private String description = "Auto-generated REST API documentation";
        private String docsPath = "/api/docs";

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public String getTitle() { return title; }
        public void setTitle(String title) { this.title = title; }

        public String getVersion() { return version; }
        public void setVersion(String version) { this.version = version; }

        public String getDescription() { return description; }
        public void setDescription(String description) { this.description = description; }

        public String getDocsPath() { return docsPath; }
        public void setDocsPath(String docsPath) { this.docsPath = docsPath; }
    }
}
