package io.github.hackermanme.flashapi.autoconfigure;

import io.github.hackermanme.flashapi.security.CurrentAuthentication;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import jakarta.persistence.EntityManagerFactory;
import io.github.hackermanme.flashapi.ratelimit.RateLimitStore;
import io.github.hackermanme.flashapi.ratelimit.MemoryRateLimitStore;
import io.github.hackermanme.flashapi.service.FlashEventBroadcaster;
import org.springframework.util.ClassUtils;
import io.github.hackermanme.flashapi.audit.AuditChain;
import io.github.hackermanme.flashapi.audit.AuditRelay;
import io.github.hackermanme.flashapi.audit.AuditSink;
import io.github.hackermanme.flashapi.audit.HttpAuditSink;
import io.github.hackermanme.flashapi.controller.AuditEndpoint;
import io.github.hackermanme.flashapi.controller.FlashController;
import io.github.hackermanme.flashapi.observability.CorrelationFilter;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;
import org.springframework.util.StringUtils;
import io.github.hackermanme.flashapi.exception.ErrorMessages;
import io.github.hackermanme.flashapi.annotation.EnableFlashApi;
import io.github.hackermanme.flashapi.annotation.FlashSecured;
import io.github.hackermanme.flashapi.counter.CounterDescriptor;
import io.github.hackermanme.flashapi.counter.CounterRegistry;
import io.github.hackermanme.flashapi.audit.AuditService;
import io.github.hackermanme.flashapi.bulk.BulkHandler;
import io.github.hackermanme.flashapi.cache.FlashCacheManager;
import io.github.hackermanme.flashapi.controller.FlashRouteInterceptor;
import io.github.hackermanme.flashapi.controller.FlashRouteRegistrar;
import io.github.hackermanme.flashapi.dashboard.DashboardController;
import io.github.hackermanme.flashapi.dashboard.MetricsCollector;
import io.github.hackermanme.flashapi.exception.FlashExceptionHandler;
import io.github.hackermanme.flashapi.controller.DescribeEndpoint;
import io.github.hackermanme.flashapi.controller.ExportEndpoint;
import io.github.hackermanme.flashapi.controller.ExportJobsEndpoint;
import io.github.hackermanme.flashapi.controller.RequestGate;
import io.github.hackermanme.flashapi.controller.RequestPartition;
import io.github.hackermanme.flashapi.dataimport.ImportDataset;
import io.github.hackermanme.flashapi.dataimport.ImportHandler;
import io.github.hackermanme.flashapi.export.BrandingProvider;
import io.github.hackermanme.flashapi.export.ExportDataset;
import io.github.hackermanme.flashapi.export.ExportHandler;
import io.github.hackermanme.flashapi.export.ExportJobs;
import io.github.hackermanme.flashapi.guard.FeatureGuardHandler;
import io.github.hackermanme.flashapi.guard.PlanLimitResolver;
import io.github.hackermanme.flashapi.hooks.HookRegistry;
import io.github.hackermanme.flashapi.idempotency.IdempotencyProperties;
import io.github.hackermanme.flashapi.openapi.ControllerEndpoint;
import io.github.hackermanme.flashapi.openapi.ControllerScanner;
import io.github.hackermanme.flashapi.openapi.FlashOpenApiCustomizer;
import io.github.hackermanme.flashapi.openapi.OpenApiController;
import io.github.hackermanme.flashapi.openapi.OpenApiGenerator;
import io.github.hackermanme.flashapi.ratelimit.FlashRateLimiter;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import io.github.hackermanme.flashapi.registry.EntityScanner;
import io.github.hackermanme.flashapi.relation.RelationExpander;
import io.github.hackermanme.flashapi.security.FlashPrincipalResolver;
import io.github.hackermanme.flashapi.security.ApprovalPolicy;
import io.github.hackermanme.flashapi.security.PermissionResolver;
import io.github.hackermanme.flashapi.security.SecurityEvaluator;
import io.github.hackermanme.flashapi.service.FlashOperations;
import io.github.hackermanme.flashapi.service.GenericCrudService;
import io.github.hackermanme.flashapi.service.ServiceResolver;
import io.github.hackermanme.flashapi.softdelete.SoftDeleteHandler;
import io.github.hackermanme.flashapi.tenant.ClaimScopeResolver;
import io.github.hackermanme.flashapi.tenant.HeaderTenantResolver;
import io.github.hackermanme.flashapi.tenant.ScopeResolver;
import io.github.hackermanme.flashapi.tenant.IssuerTenantResolver;
import io.github.hackermanme.flashapi.tenant.JwtClaimTenantResolver;
import io.github.hackermanme.flashapi.tenant.TenantHandler;
import io.github.hackermanme.flashapi.tenant.TenantResolver;
import io.github.hackermanme.flashapi.webhook.WebhookDispatcher;
import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import io.github.hackermanme.flashapi.health.HealthCheckController;
import io.github.hackermanme.flashapi.health.ReadinessListener;
import javax.sql.DataSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cache.CacheManager;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Configuration
@EnableConfigurationProperties({FlashProperties.class, IdempotencyProperties.class})
@AutoConfigurationPackage(basePackages = "io.github.hackermanme.flashapi.audit")
public class FlashAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(FlashAutoConfiguration.class);

    private final ApplicationContext context;
    private final FlashProperties properties;
    private final EntityManager entityManager;

    public FlashAutoConfiguration(ApplicationContext context, FlashProperties properties,
                                  EntityManagerFactory entityManagerFactory) {
        this.context = context;
        this.properties = properties;
        // Spring 7 only offers an EntityManager to inject once the factory exists, and filters are created before
        this.entityManager = SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory);
    }

    @Bean
    @ConditionalOnMissingBean
    public AuditService flashAuditService() {
        // looked up by name: the sink may itself need beans that write audit entries
        return new AuditService(entityManager, properties.getAudit().isEnabled(),
                context.getBeanNamesForType(AuditSink.class, true, false).length > 0);
    }

    @Bean
    @ConditionalOnMissingBean(AuditSink.class)
    @ConditionalOnProperty(name = "flashapi.audit.http.url")
    public HttpAuditSink flashHttpAuditSink() {
        FlashProperties.HttpSinkProperties http = properties.getAudit().getHttp();
        return new HttpAuditSink(http.getUrl(), http.getAuthorization(),
                context.getEnvironment().getProperty("spring.application.name", "application"),
                java.time.Duration.ofSeconds(http.getTimeoutSeconds()));
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(name = "flashapi.audit.chain-secret")
    public AuditChain flashAuditChain(PlatformTransactionManager transactionManager) {
        TransactionTemplate readOnly = new TransactionTemplate(transactionManager);
        readOnly.setReadOnly(true);
        return new AuditChain(entityManager, readOnly, properties.getAudit().getChainSecret());
    }

    @Bean
    @ConditionalOnMissingBean
    public AuditRelay flashAuditRelay(PlatformTransactionManager transactionManager,
                                      ObjectProvider<AuditChain> chain, ObjectProvider<AuditSink> sink) {
        return new AuditRelay(entityManager, new TransactionTemplate(transactionManager),
                chain.getIfAvailable(), sink.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    public SoftDeleteHandler flashSoftDeleteHandler() {
        return new SoftDeleteHandler(entityManager, properties.getSoftDelete().getAttributeName());
    }

    @Bean
    @ConditionalOnMissingBean
    public TenantHandler flashTenantHandler() {
        return new TenantHandler();
    }

    @Bean
    @ConditionalOnMissingBean
    public TenantResolver flashTenantResolver() {
        FlashProperties.TenantProperties tenant = properties.getTenant();
        return switch (tenant.getSource()) {
            case HEADER -> new HeaderTenantResolver(tenant.getHeaderName());
            case JWT_CLAIM -> new JwtClaimTenantResolver(tenant.getClaim());
            case ISSUER -> new IssuerTenantResolver(tenant.getIssuerPattern());
        };
    }

    @Bean
    @ConditionalOnMissingBean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnClass(
            name = "org.springframework.security.oauth2.core.ClaimAccessor")
    public ScopeResolver flashScopeResolver() {
        return new ClaimScopeResolver(properties.getScope().getClaim());
    }

    @Bean
    @ConditionalOnMissingBean
    public WebhookDispatcher flashWebhookDispatcher(ObjectProvider<ObservationRegistry> observations) {
        return new WebhookDispatcher(
                properties.getWebhook().getUrls(),
                properties.getWebhook().getMaxRetries(),
                properties.getWebhook().getTimeoutSeconds(),
                StringUtils.hasText(properties.getWebhook().getSecret()) ? properties.getWebhook().getSecret() : null,
                observations.getIfAvailable(() -> ObservationRegistry.NOOP));
    }

    @Bean
    @ConditionalOnExpression("!'${flashapi.correlation-header:X-Correlation-Id}'.isBlank()")
    public FilterRegistrationBean<CorrelationFilter> flashCorrelationFilter() {
        var registration = new FilterRegistrationBean<>(new CorrelationFilter(properties.getCorrelationHeader()));
        registration.addUrlPatterns(properties.getBasePath().replaceAll("/+$", "") + "/*");
        // after tracing, which opens its span first, and before Spring Security, whose refusals carry the id too
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }

    @Bean
    @ConditionalOnMissingBean
    public HookRegistry flashHookRegistry() {
        return new HookRegistry(context);
    }

    @Bean
    @ConditionalOnMissingBean
    public GenericCrudService flashCrudService(AuditService auditService, SoftDeleteHandler softDeleteHandler,
                                              TenantHandler tenantHandler, WebhookDispatcher webhookDispatcher,
                                              HookRegistry hookRegistry) {
        return new GenericCrudService(entityManager, auditService, softDeleteHandler, tenantHandler, webhookDispatcher, hookRegistry);
    }

    @Bean
    @ConditionalOnMissingBean
    public FlashOperations flashOperations(GenericCrudService crudService, FlashCacheManager cacheManager) {
        return new FlashOperations(crudService, cacheManager);
    }

    @Bean
    @ConditionalOnMissingBean
    public ErrorMessages flashErrorMessages() {
        return new ErrorMessages(context);
    }

    @Bean
    @ConditionalOnMissingBean
    public FlashExceptionHandler flashExceptionHandler(ErrorMessages errors) {
        return new FlashExceptionHandler(errors);
    }

    @Bean
    @ConditionalOnMissingBean
    public ServiceResolver flashServiceResolver() {
        return new ServiceResolver(context);
    }

    @Bean
    @ConditionalOnMissingBean
    public ExportHandler flashExportHandler(
            org.springframework.beans.factory.ObjectProvider<BrandingProvider> branding,
            PlatformTransactionManager transactionManager,
            org.springframework.beans.factory.ObjectProvider<ExportJobs> jobs) {
        TransactionTemplate readOnly = new TransactionTemplate(transactionManager);
        readOnly.setReadOnly(true);
        return new ExportHandler(
                properties.getExport().getMaxRows(),
                properties.getExport().getReportsPath(),
                context, context, branding.getIfAvailable(), readOnly,
                jobs.getIfAvailable(), properties.getBasePath() + "/exports/jobs");
    }

    @Bean
    @ConditionalOnMissingBean
    public ImportHandler flashImportHandler(PlatformTransactionManager transactionManager, ErrorMessages errors) {
        return new ImportHandler(properties.getImport().getMaxRows(), new TransactionTemplate(transactionManager),
                entityManager, context, errors);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(name = "flashapi.export.background.directory")
    public ExportJobs flashExportJobs(SecurityEvaluator securityEvaluator) {
        FlashProperties.BackgroundProperties background = properties.getExport().getBackground();
        return new ExportJobs(java.nio.file.Path.of(background.getDirectory()), background.getThreshold(),
                background.getMaxPerUser(), background.getThreads(),
                java.time.Duration.ofHours(background.getRetentionHours()), securityEvaluator, context);
    }

    @Bean
    @ConditionalOnMissingBean
    public BulkHandler flashBulkHandler(ErrorMessages errors) {
        return new BulkHandler(properties.getBulk().getMaxItems(), errors);
    }

    @Bean
    @ConditionalOnMissingBean
    public RelationExpander flashRelationExpander(SecurityEvaluator securityEvaluator, TenantHandler tenantHandler) {
        return new RelationExpander(properties.getRelations().getMaxDepth(), securityEvaluator, tenantHandler);
    }

    @Bean
    @ConditionalOnMissingBean
    public FlashCacheManager flashCacheManager() {
        CacheManager cacheManager = null;
        try {
            cacheManager = context.getBean(CacheManager.class);
        } catch (Exception ignored) {
        }
        return new FlashCacheManager(cacheManager);
    }

    @Bean
    @ConditionalOnMissingBean
    public FeatureGuardHandler flashFeatureGuardHandler(SoftDeleteHandler softDeleteHandler) {
        PlanLimitResolver resolver = context.getBeanProvider(PlanLimitResolver.class).getIfAvailable();
        return new FeatureGuardHandler(entityManager, resolver, softDeleteHandler);
    }

    @Bean
    @ConditionalOnMissingBean
    public FlashRateLimiter flashRateLimiter(ObjectProvider<RateLimitStore> stores) {
        return new FlashRateLimiter(stores.getIfAvailable(() -> {
            if (properties.getRateLimit().getStore() == FlashProperties.RateLimitProperties.Store.REDIS) {
                throw new IllegalStateException(
                        "FlashAPI: flashapi.rate-limit.store=redis needs spring-boot-starter-data-redis");
            }
            return new MemoryRateLimitStore();
        }));
    }

    @Bean
    @ConditionalOnMissingBean
    public SecurityEvaluator flashSecurityEvaluator() {
        return CurrentAuthentication.isSecurityPresent() ? SpringSecurity.evaluator() : new SecurityEvaluator();
    }

    /** Apart, because Spring Security is optional. */
    private static final class SpringSecurity {
        static SecurityEvaluator evaluator() {
            return new io.github.hackermanme.flashapi.security.SpringSecurityEvaluator();
        }
    }

    // opt-in: /health and /ready could clash with routes the application already has
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(name = "flashapi.health.enabled", havingValue = "true")
    public HealthCheckController flashHealthCheckController(DataSource dataSource) {
        return new HealthCheckController(dataSource);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(name = "flashapi.health.enabled", havingValue = "true")
    public ReadinessListener flashReadinessListener(HealthCheckController healthCheckController) {
        return new ReadinessListener(healthCheckController);
    }

    private volatile boolean initialized = false;

    @EventListener(ContextRefreshedEvent.class)
    public void onApplicationReady() {
        if (initialized) return;
        initialized = true;
        String[] basePackages = EntityScanner.basePackages(context);
        if (basePackages.length == 0) {
            log.warn("FlashAPI: no base packages found. Add @EnableFlashApi(basePackages = \"...\") or place @EnableFlashApi on your main class.");
            return;
        }

        if (!properties.getCrud().isEnabled()) {
            log.info("FlashAPI: flashapi.crud.enabled=false, no entity is exposed");
            return;
        }

        ServiceResolver serviceResolver = context.getBean(ServiceResolver.class);
        List<EntityMetadata> entities = EntityScanner.scan(basePackages, properties,
                entity -> serviceResolver.resolve(entity) != null);
        if (entities.isEmpty()) {
            log.info("FlashAPI: no @FlashEntity classes found in packages: {}", (Object) basePackages);
            return;
        }

        validateSecuritySetup(entities);
        wirePrincipalResolver(entities);

        List<CounterDescriptor> counterDescriptors = EntityScanner.collectCounterDescriptors(entities);
        CounterRegistry counterRegistry = new CounterRegistry(counterDescriptors, entityManager);

        RequestMappingHandlerMapping handlerMapping = context.getBean(
                "requestMappingHandlerMapping", RequestMappingHandlerMapping.class);

        GenericCrudService crudService = context.getBean(GenericCrudService.class);
        crudService.setCounterRegistry(counterRegistry);
        crudService.setEntities(entities);
        try {
            FlashPrincipalResolver resolver = context.getBean(FlashPrincipalResolver.class);
            crudService.setPrincipalResolver(resolver);
        } catch (Exception ignored) {
        }
        ExportHandler exportHandler = context.getBean(ExportHandler.class);
        BulkHandler bulkHandler = context.getBean(BulkHandler.class);
        RelationExpander relationExpander = context.getBean(RelationExpander.class);
        relationExpander.setMetadataRegistry(entities);
        FlashCacheManager cacheManager = context.getBean(FlashCacheManager.class);
        FlashRateLimiter rateLimiter = context.getBean(FlashRateLimiter.class);
        SecurityEvaluator securityEvaluator = context.getBean(SecurityEvaluator.class);
        TenantResolver tenantResolver = context.getBean(TenantResolver.class);
        FeatureGuardHandler featureGuardHandler = context.getBean(FeatureGuardHandler.class);
        boolean multiTenant = entities.stream().anyMatch(EntityMetadata::isMultiTenant);
        boolean forgeable = tenantResolver instanceof HeaderTenantResolver && !properties.getTenant().isTrustHeader();
        if (forgeable && multiTenant) {
            throw new IllegalStateException("FlashAPI: multi-tenant entities need a tenant that clients cannot forge. "
                    + "Set flashapi.tenant.source=jwt-claim or issuer, register a TenantResolver bean "
                    + "(see docs/multi-tenancy.md), or set "
                    + "flashapi.tenant.trust-header=true if a trusted proxy overwrites the '"
                    + properties.getTenant().getHeaderName() + "' header.");
        }
        RequestPartition partition = new RequestPartition(forgeable ? null : tenantResolver, scopeResolver(entities),
                entities.stream().anyMatch(EntityMetadata::ownerReads) ? securityEvaluator::currentReader : null);
        RequestGate gate = new RequestGate(partition, securityEvaluator, rateLimiter, multiTenant,
                context.getBeanProvider(ObservationRegistry.class).getIfAvailable(() -> ObservationRegistry.NOOP),
                context.getBean(ErrorMessages.class));
        FlashRouteRegistrar registrar = new FlashRouteRegistrar(
                handlerMapping, crudService, serviceResolver, exportHandler, bulkHandler,
                relationExpander, cacheManager, securityEvaluator, context.getBean(ImportHandler.class), gate,
                featureGuardHandler, properties.getBasePath(),
                properties.getDefaultPageSize(), properties.getMaxPageSize(), properties.isStrictFilters());
        Map<Class<?>, FlashController> controllers = registrar.registerAll(entities);
        context.getBean(FlashRouteInterceptor.class).start(handlerMapping, controllers, gate, featureGuardHandler);

        Set<EntityMetadata> withStats = entities.stream()
                .filter(entity -> registrar.hasStats(entity, controllers.get(entity.entityClass())))
                .collect(Collectors.toSet());
        if (properties.isDescribe() && entities.stream().noneMatch(entity -> "describe".equals(entity.path()))) {
            registrar.registerDescribe(new DescribeEndpoint(entities, gate, securityEvaluator,
                    withStats::contains, context.containsBean("flashWebSocketHandler")));
        }

        if (properties.getMcp().isEnabled()) {
            if (entities.stream().anyMatch(entity -> "mcp".equals(entity.path()))) {
                throw new IllegalStateException("FlashAPI: the path 'mcp' is taken by an entity, "
                        + "flashapi.mcp.enabled needs it. Set another path on this entity.");
            }
            registrar.registerMcp(controllers.values(), properties.getMcp(), context.getBean(ErrorMessages.class),
                    Map.of("name", properties.getOpenapi().getTitle(), "version", properties.getOpenapi().getVersion()),
                    context.getBeanProvider(ApprovalPolicy.class).getIfAvailable());
        }

        List<ExportDataset<?>> datasets = exportDatasets();
        ExportJobs jobs = context.getBeanProvider(ExportJobs.class).getIfAvailable();
        if (properties.getExport().isEnabled() && (jobs != null || !datasets.isEmpty())) {
            if (entities.stream().anyMatch(entity -> "exports".equals(entity.path()))) {
                throw new IllegalStateException("FlashAPI: the path 'exports' is taken by an entity, "
                        + "ExportDataset beans and background exports need it. Set another path on this entity.");
            }
            if (jobs != null) {
                registrar.registerExportJobs(
                        new ExportJobsEndpoint(jobs, exportHandler, securityEvaluator, partition));
            }
            if (!datasets.isEmpty()) {
                registrar.registerExports(new ExportEndpoint(
                        datasets, exportHandler, securityEvaluator, gate));
            }
        }

        AuditChain chain = context.getBeanProvider(AuditChain.class).getIfAvailable();
        if (chain != null) {
            if (entities.stream().anyMatch(entity -> "audit".equals(entity.path()))) {
                throw new IllegalStateException("FlashAPI: the path 'audit' is taken by an entity, "
                        + "the verification of the audit chain needs it. Set another path on this entity.");
            }
            registrar.registerAudit(new AuditEndpoint(
                    chain, securityEvaluator, properties.getAudit().getVerifyPermission()));
        }

        List<ImportDataset> imports = context.getBeanProvider(ImportDataset.class).orderedStream().toList();
        if (properties.getImport().isEnabled() && !imports.isEmpty()) {
            if (entities.stream().anyMatch(entity -> "imports".equals(entity.path()))) {
                throw new IllegalStateException("FlashAPI: the path 'imports' is taken by an entity, "
                        + "ImportDataset beans need it. Set another path on this entity.");
            }
            registrar.registerImports(imports);
        }

        log.info("FlashAPI: {} entities registered, endpoints available at {}/",
                entities.size(), properties.getBasePath());

        if (properties.getOpenapi().isEnabled()) {
            boolean exports = properties.getExport().isEnabled();
            registerOpenApiRoutes(entities, new OpenApiGenerator.Extras(exports ? datasets : List.of(),
                    properties.getImport().isEnabled() ? imports : List.of(), exports && jobs != null, chain != null,
                    withStats::contains));
        }

        if (properties.getDashboard().isEnabled()) {
            registerDashboardRoutes(entities);
        }

        wireWebSocketHandler(entities);
        warnIfSpringSecurityMayBlock();
    }

    /** Null when no entity declares a scopeField. */
    private ScopeResolver scopeResolver(List<EntityMetadata> entities) {
        if (entities.stream().noneMatch(EntityMetadata::isScoped)) return null;
        ScopeResolver resolver = context.getBeanProvider(ScopeResolver.class).getIfAvailable();
        if (resolver == null) {
            throw new IllegalStateException("FlashAPI: entities declare a scopeField but there is no "
                    + "ScopeResolver. Declare one, or add spring-security-oauth2-core to read token claims.");
        }
        return resolver;
    }

    private List<ExportDataset<?>> exportDatasets() {
        List<ExportDataset<?>> datasets = new java.util.ArrayList<>();
        context.getBeanProvider(ExportDataset.class).orderedStream().forEach(datasets::add);
        return datasets;
    }

    private void wireWebSocketHandler(List<EntityMetadata> entities) {
        // the WebSocket and the application's own broadcasters all hear about every event
        List<FlashEventBroadcaster> broadcasters =
                context.getBeanProvider(FlashEventBroadcaster.class).orderedStream().toList();
        if (broadcasters.isEmpty()) return;
        if (ClassUtils.isPresent("org.springframework.web.socket.WebSocketSession", getClass().getClassLoader())) {
            WebSocketAccess.grant(broadcasters, entities, context.getBean(SecurityEvaluator.class));
        }
        context.getBean(GenericCrudService.class).setEventBroadcaster(new FlashEventBroadcaster() {
            @Override
            public void broadcast(String entity, String type, Map<String, Object> data) {
                broadcast(entity, type, data, null);
            }

            @Override
            public void broadcast(String entity, String type, Map<String, Object> data, String owner) {
                for (FlashEventBroadcaster broadcaster : broadcasters) {
                    try {
                        broadcaster.broadcast(entity, type, data, owner);
                    } catch (RuntimeException e) {
                        // the change is committed: one failing listener must not hide it from the others
                        log.error("FlashAPI: {} failed on {} {}", broadcaster.getClass().getSimpleName(), type, entity, e);
                    }
                }
            }
        });
        log.info("FlashAPI: entity events enabled for {} broadcaster(s)", broadcasters.size());
    }

    /** Apart, because Spring MVC asks for its configurers before the entity manager can exist. */
    @Configuration(proxyBeanMethods = false)
    static class CustomRoutes implements WebMvcConfigurer {

        private final FlashRouteInterceptor interceptor = new FlashRouteInterceptor();

        @Bean
        FlashRouteInterceptor flashRouteInterceptor() {
            return interceptor;
        }

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            registry.addInterceptor(interceptor).order(1); // after the idempotency, like the generated routes
        }

        @Override
        public void extendHandlerExceptionResolvers(List<HandlerExceptionResolver> resolvers) {
            interceptor.addErrorFormat(resolvers);
        }
    }

    /** Apart, because WebSocket is optional. */
    private static final class WebSocketAccess {
        static void grant(List<FlashEventBroadcaster> broadcasters, List<EntityMetadata> entities,
                          SecurityEvaluator securityEvaluator) {
            for (FlashEventBroadcaster broadcaster : broadcasters) {
                if (broadcaster instanceof io.github.hackermanme.flashapi.websocket.FlashWebSocketHandler handler) {
                    handler.setAccessRules(entities, securityEvaluator);
                }
            }
        }
    }

    private void warnIfSpringSecurityMayBlock() {
        if (!CurrentAuthentication.isSecurityPresent()) return;

        try {
            context.getBean("springSecurityFilterChain");
        } catch (Exception e) {
            return;
        }

        String basePath = properties.getBasePath();
        String docsPath = properties.getOpenapi().getDocsPath();
        log.warn("FlashAPI: Spring Security detected. Make sure your SecurityFilterChain " +
                "permits access to FlashAPI endpoints ({}/** and {}).\n" +
                "  Example:\n" +
                "    http.authorizeHttpRequests(auth -> auth\n" +
                "        .requestMatchers(\"{}/**\").permitAll()\n" +
                "        .requestMatchers(\"{}/**\").permitAll()\n" +
                "        // ... your other rules\n" +
                "    );",
                basePath, docsPath, basePath, docsPath);
    }

    private void wirePrincipalResolver(List<EntityMetadata> entities) {
        SecurityEvaluator securityEvaluator = context.getBean(SecurityEvaluator.class);

        // getIfAvailable fails on two candidates: silently ignoring them would grant too much
        PermissionResolver permissions = context.getBeanProvider(PermissionResolver.class).getIfAvailable();
        if (permissions != null) {
            securityEvaluator.setPermissionResolver(permissions, properties.getPermissions().getCacheSeconds());
            log.info("FlashAPI: custom PermissionResolver detected - role checks will use it");
        }

        FlashPrincipalResolver resolver = context.getBeanProvider(FlashPrincipalResolver.class).getIfAvailable();

        if (resolver != null) {
            securityEvaluator.setPrincipalResolver(resolver);
            log.info("FlashAPI: custom FlashPrincipalResolver detected - ownership checks will use it");
        } else {
            boolean anyOwnerField = entities.stream().anyMatch(EntityMetadata::hasOwnerField);
            if (anyOwnerField) {
                entities.stream()
                        .filter(EntityMetadata::hasOwnerField)
                        .forEach(meta -> {
                            String comparison = meta.ownerFieldIsRelation()
                                    ? meta.ownerFieldName() + ".@Id.toString()"
                                    : meta.ownerFieldName() + ".toString()";
                            log.warn("FlashAPI: entity '{}' has ownerField='{}'. " +
                                    "Ownership check compares {} with auth.getName(). " +
                                    "If auth.getName() returns a username/email instead of the entity ID, " +
                                    "register a FlashPrincipalResolver bean. See docs/security.md",
                                    meta.entityName(), meta.ownerFieldName(), comparison);
                        });
            }
        }
    }

    private void validateSecuritySetup(List<EntityMetadata> entities) {
        boolean anySecured = entities.stream()
                .anyMatch(e -> e.entityClass().isAnnotationPresent(FlashSecured.class));
        if (anySecured && !CurrentAuthentication.isSecurityPresent()) {
            throw new IllegalStateException(
                    "FlashAPI: @FlashSecured is used but Spring Security is not on the classpath. " +
                    "Add spring-boot-starter-security to your dependencies.");
        }
    }

    private void registerOpenApiRoutes(List<EntityMetadata> entities, OpenApiGenerator.Extras extras) {
        try {
            RequestMappingHandlerMapping handlerMapping = context.getBean(
                    "requestMappingHandlerMapping", RequestMappingHandlerMapping.class);

            List<ControllerEndpoint> controllerEndpoints = scanCustomControllers(handlerMapping);
            if (!controllerEndpoints.isEmpty()) {
                log.info("FlashAPI: detected {} custom controller endpoint(s) for OpenAPI documentation",
                        controllerEndpoints.size());
            }

            OpenApiGenerator generator = new OpenApiGenerator(properties, entities, controllerEndpoints, extras);
            Map<String, Object> spec = generator.generate();

            // Apply registered customizers
            try {
                Map<String, FlashOpenApiCustomizer> customizers = context.getBeansOfType(FlashOpenApiCustomizer.class);
                for (FlashOpenApiCustomizer customizer : customizers.values()) {
                    customizer.customize(spec);
                }
                if (!customizers.isEmpty()) {
                    log.info("FlashAPI: applied {} OpenAPI customizer(s)", customizers.size());
                }
            } catch (Exception e) {
                log.warn("FlashAPI: error applying OpenAPI customizers", e);
            }

            String docsPath = properties.getOpenapi().getDocsPath();
            if (docsPath.endsWith("/")) docsPath = docsPath.substring(0, docsPath.length() - 1);
            if (!docsPath.startsWith("/")) docsPath = "/" + docsPath;
            OpenApiController controller = new OpenApiController(spec, docsPath);

            var handleSpec = OpenApiController.class.getMethod("serveSpec",
                    jakarta.servlet.http.HttpServletRequest.class,
                    jakarta.servlet.http.HttpServletResponse.class);
            var handleUi = OpenApiController.class.getMethod("serveUi",
                    jakarta.servlet.http.HttpServletRequest.class,
                    jakarta.servlet.http.HttpServletResponse.class);
            log.debug("FlashAPI: registering OpenAPI routes at {}", docsPath);

            handlerMapping.registerMapping(
                    RequestMappingInfo.paths(docsPath + "/openapi.json").methods(RequestMethod.GET).build(),
                    controller, handleSpec);
            handlerMapping.registerMapping(
                    RequestMappingInfo.paths(docsPath).methods(RequestMethod.GET).build(),
                    controller, handleUi);
            handlerMapping.registerMapping(
                    RequestMappingInfo.paths(docsPath + "/index.html").methods(RequestMethod.GET).build(),
                    controller, handleUi);

            log.info("FlashAPI: OpenAPI docs available at {}", docsPath);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException("FlashAPI internal error: OpenAPI handler method missing", e);
        } catch (Exception e) {
            log.error("FlashAPI: failed to register OpenAPI routes", e);
        }
    }

    private void registerDashboardRoutes(List<EntityMetadata> entities) {
        try {
            RequestMappingHandlerMapping handlerMapping = context.getBean(
                    "requestMappingHandlerMapping", RequestMappingHandlerMapping.class);

            MetricsCollector metricsCollector = new MetricsCollector(
                    entities, properties.getWebhook().getUrls());
            // Register as singleton so GenericCrudService can use it
            context.getAutowireCapableBeanFactory()
                    .initializeBean(metricsCollector, "flashMetricsCollector");
            ((org.springframework.beans.factory.config.ConfigurableListableBeanFactory)
                    context.getAutowireCapableBeanFactory())
                    .registerSingleton("flashMetricsCollector", metricsCollector);

            GenericCrudService crudService = context.getBean(GenericCrudService.class);
            crudService.setMetricsCollector(metricsCollector);

            BulkHandler bulkHandler = context.getBean(BulkHandler.class);
            bulkHandler.setMetricsCollector(metricsCollector);

            WebhookDispatcher webhookDispatcher = context.getBean(WebhookDispatcher.class);
            webhookDispatcher.setMetricsCollector(metricsCollector);

            String dashPath = properties.getDashboard().getPath();
            if (dashPath.endsWith("/")) dashPath = dashPath.substring(0, dashPath.length() - 1);
            if (!dashPath.startsWith("/")) dashPath = "/" + dashPath;
            DashboardController controller = new DashboardController(
                    metricsCollector, properties.getDashboard().getRole(), dashPath);

            var handleMetrics = DashboardController.class.getMethod("serveMetrics",
                    jakarta.servlet.http.HttpServletRequest.class,
                    jakarta.servlet.http.HttpServletResponse.class);
            var handleUi = DashboardController.class.getMethod("serveUi",
                    jakarta.servlet.http.HttpServletRequest.class,
                    jakarta.servlet.http.HttpServletResponse.class);

            handlerMapping.registerMapping(
                    RequestMappingInfo.paths(dashPath + "/metrics.json").methods(RequestMethod.GET).build(),
                    controller, handleMetrics);
            handlerMapping.registerMapping(
                    RequestMappingInfo.paths(dashPath).methods(RequestMethod.GET).build(),
                    controller, handleUi);
            handlerMapping.registerMapping(
                    RequestMappingInfo.paths(dashPath + "/index.html").methods(RequestMethod.GET).build(),
                    controller, handleUi);

            log.info("FlashAPI: Dashboard available at {} (role required: {})",
                    dashPath, properties.getDashboard().getRole());
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException("FlashAPI internal error: Dashboard handler method missing", e);
        } catch (Exception e) {
            log.error("FlashAPI: failed to register dashboard routes", e);
        }
    }

    private List<ControllerEndpoint> scanCustomControllers(RequestMappingHandlerMapping handlerMapping) {
        Set<String> excludedPrefixes = new LinkedHashSet<>();
        String docsPath = properties.getOpenapi().getDocsPath();
        if (!docsPath.startsWith("/")) docsPath = "/" + docsPath;
        excludedPrefixes.add(docsPath);
        String dashPath = properties.getDashboard().getPath();
        if (!dashPath.startsWith("/")) dashPath = "/" + dashPath;
        excludedPrefixes.add(dashPath);
        excludedPrefixes.add("/error");

        ControllerScanner scanner = new ControllerScanner(handlerMapping, excludedPrefixes);
        return scanner.scan();
    }
}
