package io.github.hackermanme.flashapi.controller;

import io.github.hackermanme.flashapi.bulk.BulkHandler;
import io.github.hackermanme.flashapi.cache.FlashCacheManager;
import io.github.hackermanme.flashapi.dataimport.ImportDataset;
import io.github.hackermanme.flashapi.dataimport.ImportHandler;
import io.github.hackermanme.flashapi.export.ExportHandler;
import io.github.hackermanme.flashapi.autoconfigure.FlashProperties.McpProperties;
import io.github.hackermanme.flashapi.exception.ErrorMessages;
import io.github.hackermanme.flashapi.guard.FeatureGuardHandler;
import io.github.hackermanme.flashapi.registry.CrudOperation;
import io.github.hackermanme.flashapi.registry.EntityMetadata;
import io.github.hackermanme.flashapi.relation.RelationExpander;
import io.github.hackermanme.flashapi.security.ApprovalPolicy;
import io.github.hackermanme.flashapi.security.SecurityEvaluator;
import io.github.hackermanme.flashapi.service.FlashCrudOperations;
import io.github.hackermanme.flashapi.service.FlashWriteOperations;
import io.github.hackermanme.flashapi.service.GenericCrudService;
import io.github.hackermanme.flashapi.service.ServiceResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Registers dynamic REST endpoints for each @FlashEntity.
 * Detects existing user mappings and skips conflicts.
 * Uses Spring MVC's programmatic route registration.
 */
public final class FlashRouteRegistrar {

    private static final Logger log = LoggerFactory.getLogger(FlashRouteRegistrar.class);

    private final RequestMappingHandlerMapping handlerMapping;
    private final GenericCrudService crudService;
    private final ServiceResolver serviceResolver;
    private final ExportHandler exportHandler;
    private final BulkHandler bulkHandler;
    private final RelationExpander relationExpander;
    private final FlashCacheManager cacheManager;
    private final SecurityEvaluator securityEvaluator;
    private final ImportHandler importHandler;
    private final RequestGate gate;
    private final FeatureGuardHandler featureGuardHandler;
    private final String basePath;
    private final int defaultPageSize;
    private final int maxPageSize;
    private final boolean strictFilters;
    private final Set<String> existingMappings;

    public FlashRouteRegistrar(RequestMappingHandlerMapping handlerMapping,
                               GenericCrudService crudService,
                               ServiceResolver serviceResolver,
                               ExportHandler exportHandler,
                               BulkHandler bulkHandler,
                               RelationExpander relationExpander,
                               FlashCacheManager cacheManager,
                               SecurityEvaluator securityEvaluator,
                               ImportHandler importHandler,
                               RequestGate gate,
                               FeatureGuardHandler featureGuardHandler,
                               String basePath, int defaultPageSize, int maxPageSize,
                               boolean strictFilters) {
        this.handlerMapping = handlerMapping;
        this.crudService = crudService;
        this.serviceResolver = serviceResolver;
        this.exportHandler = exportHandler;
        this.bulkHandler = bulkHandler;
        this.relationExpander = relationExpander;
        this.cacheManager = cacheManager;
        this.securityEvaluator = securityEvaluator;
        this.importHandler = importHandler;
        this.gate = gate;
        this.featureGuardHandler = featureGuardHandler;
        this.basePath = normalizePath(basePath);
        this.defaultPageSize = defaultPageSize;
        this.maxPageSize = maxPageSize;
        this.strictFilters = strictFilters;
        this.existingMappings = snapshotExistingMappings();
    }

    /** @return the controller of each entity */
    public Map<Class<?>, FlashController> registerAll(List<EntityMetadata> entities) {
        Map<Class<?>, FlashController> controllers = new java.util.LinkedHashMap<>();
        for (EntityMetadata meta : entities) {
            FlashWriteOperations<Object, Object> custom = serviceResolver.resolve(meta);
            if (meta.ownerReads() && custom instanceof FlashCrudOperations<?, ?>) {
                throw new IllegalStateException("FlashAPI: " + meta.entityName() + " has ownerReads=true, but "
                        + custom.getClass().getSimpleName() + " reads the records itself. Implement FlashWriteOperations "
                        + "to keep the generated reads, or filter by owner there and remove ownerReads");
            }
            FlashController controller = new FlashController(
                    meta, crudService, custom, exportHandler, bulkHandler, relationExpander, cacheManager,
                    securityEvaluator, defaultPageSize, maxPageSize, strictFilters);
            registerEntity(meta, controller);
            controllers.put(meta.entityClass(), controller);
        }
        return controllers;
    }

    public void registerExportJobs(ExportJobsEndpoint endpoint) {
        String path = basePath + "/exports/jobs";
        var request = jakarta.servlet.http.HttpServletRequest.class;
        try {
            registerGet(path, endpoint, ExportJobsEndpoint.class.getMethod("list", request));
            registerGet(path + "/{id}", endpoint, ExportJobsEndpoint.class.getMethod("get", request, String.class));
            registerGet(path + "/{id}/file", endpoint,
                    ExportJobsEndpoint.class.getMethod("download", request, String.class));
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException("FlashAPI internal error: missing handler method", e);
        }
    }

    private void registerGet(String path, Object endpoint, java.lang.reflect.Method method) {
        handlerMapping.registerMapping(
                RequestMappingInfo.paths(path).methods(RequestMethod.GET).build(), endpoint, method);
    }

    public void registerAudit(AuditEndpoint endpoint) {
        try {
            registerGet(basePath + "/audit/verify", endpoint, AuditEndpoint.class.getMethod("verify"));
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException("FlashAPI internal error: missing handler method", e);
        }
    }

    /** Nothing to do when the application has its own route there. */
    public void registerDescribe(DescribeEndpoint endpoint) {
        String path = basePath + "/describe";
        if (isAlreadyMapped(path, RequestMethod.GET)) return;
        try {
            registerGet(path, endpoint,
                    DescribeEndpoint.class.getMethod("describe", jakarta.servlet.http.HttpServletRequest.class));
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException("FlashAPI internal error: missing handler method", e);
        }
    }

    /** @param policy null for the default: the user the agent works for confirms */
    public void registerMcp(Collection<FlashController> controllers, McpProperties options, ErrorMessages errors,
                            Map<String, String> serverInfo, ApprovalPolicy policy) {
        if (options.hasSecret() && options.getSecret().length() < 32) {
            throw new IllegalStateException("FlashAPI: flashapi.mcp.secret needs at least 32 characters");
        }
        Set<CrudOperation> approve = options.getApprove().stream()
                .map(operation -> CrudOperation.valueOf(operation.trim().toUpperCase(java.util.Locale.ROOT)))
                .collect(Collectors.toSet());
        if (!Set.of(CrudOperation.UPDATE, CrudOperation.DELETE).containsAll(approve)) {
            throw new IllegalStateException("FlashAPI: flashapi.mcp.approve accepts update and delete");
        }
        List<McpTools.Tool> tools = new ArrayList<>();
        for (FlashController controller : controllers) {
            EntityMetadata meta = controller.getMetadata();
            Set<CrudOperation> offered = new HashSet<>(meta.agentOperations());
            if (!options.hasSecret()) offered.removeAll(approve); // nobody could approve them
            tools.addAll(new McpTools(controller, featureGuardHandler, errors, approve, defaultPageSize, maxPageSize)
                    .build(offered, operation -> isGenerated(meta, operation)));
        }
        if (!options.hasSecret() && !approve.isEmpty()) {
            log.warn("FlashAPI: AI agents are not offered {}, which needs an approval: set flashapi.mcp.secret", approve);
        }
        var endpoint = new McpEndpoint(tools, gate, securityEvaluator, errors, options, serverInfo, policy);
        var request = jakarta.servlet.http.HttpServletRequest.class;
        var response = jakarta.servlet.http.HttpServletResponse.class;
        try {
            handlerMapping.registerMapping(RequestMappingInfo.paths(basePath + "/mcp").methods(RequestMethod.POST).build(),
                    endpoint, McpEndpoint.class.getMethod("handle", request, response));
            registerGet(basePath + "/mcp/approvals", endpoint, McpEndpoint.class.getMethod("showApproval", request));
            handlerMapping.registerMapping(
                    RequestMappingInfo.paths(basePath + "/mcp/approvals").methods(RequestMethod.POST).build(),
                    endpoint, McpEndpoint.class.getMethod("approve", request, response));
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException("FlashAPI internal error: missing handler method", e);
        }
        log.info("FlashAPI: MCP server at {}/mcp with {} tools", basePath, tools.size());
    }

    /** Never when the application answers the list itself: the figures would tell more than its rules allow. */
    public boolean hasStats(EntityMetadata meta, FlashController controller) {
        return controller.hasStats() && isGenerated(meta, "stats");
    }

    /** False when the application answers this route itself: its rules are not ours to skip. */
    private boolean isGenerated(EntityMetadata meta, String operation) {
        String collection = basePath + "/" + meta.path();
        String item = collection + "/{id}";
        return !switch (operation) {
            case "list" -> isAlreadyMapped(collection, RequestMethod.GET);
            case "stats" -> isAlreadyMapped(collection, RequestMethod.GET)
                    || isAlreadyMapped(collection + "/stats", RequestMethod.GET);
            case "create" -> isAlreadyMapped(collection, RequestMethod.POST);
            case "getById" -> isAlreadyMapped(item, RequestMethod.GET);
            case "update" -> isAlreadyMapped(item, RequestMethod.PUT);
            case "delete" -> isAlreadyMapped(item, RequestMethod.DELETE);
            case "restore" -> isAlreadyMapped(item + "/restore", RequestMethod.POST);
            case "history" -> isAlreadyMapped(item + "/history", RequestMethod.GET);
            default -> throw new IllegalStateException("Unknown operation: " + operation);
        };
    }

    public void registerExports(ExportEndpoint endpoint) {
        try {
            registerGet(basePath + "/exports/{dataset}", endpoint, ExportEndpoint.class.getMethod("export",
                            jakarta.servlet.http.HttpServletRequest.class,
                            jakarta.servlet.http.HttpServletResponse.class, String.class, java.util.Map.class));
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException("FlashAPI internal error: missing handler method", e);
        }
    }

    public void registerImports(List<ImportDataset> datasets) {
        Set<String> ids = new HashSet<>();
        for (ImportDataset dataset : datasets) {
            String id = dataset.id();
            if (id == null || !id.matches("[A-Za-z0-9_-]+") || !ids.add(id)) {
                throw new IllegalStateException("FlashAPI: invalid or duplicate import dataset id '" + id + "'");
            }
            if (dataset.permission() == null || dataset.permission().isBlank()) {
                throw new IllegalStateException("FlashAPI: import dataset '" + id + "' must declare a permission");
            }
            try {
                registerImport(basePath + "/imports/" + id, dataset, null, () -> { });
            } catch (NoSuchMethodException e) {
                throw new IllegalStateException("FlashAPI internal error: missing handler method", e);
            }
        }
    }

    private void registerImport(String path, ImportDataset dataset, EntityMetadata meta,
                                Runnable afterImport) throws NoSuchMethodException {
        var endpoint = new ImportEndpoint(dataset, meta, gate, importHandler, exportHandler, securityEvaluator,
                featureGuardHandler, afterImport);
        var request = jakarta.servlet.http.HttpServletRequest.class;
        var response = jakarta.servlet.http.HttpServletResponse.class;
        registerGet(path + "/template", endpoint,
                ImportEndpoint.class.getMethod("template", request, response, String.class));
        handlerMapping.registerMapping(RequestMappingInfo.paths(path).methods(RequestMethod.POST).build(), endpoint,
                ImportEndpoint.class.getMethod("load", request, response,
                        org.springframework.web.multipart.MultipartFile.class,
                        String.class, String.class, String.class));
    }

    private void registerEntity(EntityMetadata meta, FlashController controller) {
        String collectionPath = basePath + "/" + meta.path();
        String itemPath = collectionPath + "/{id}";

        try {
            if (meta.isOperationAllowed(CrudOperation.LIST)) {
                register(collectionPath, RequestMethod.GET, controller, "list");
            }
            if (meta.isOperationAllowed(CrudOperation.CREATE)) {
                register(collectionPath, RequestMethod.POST, controller, "create");
            }
            if (meta.isOperationAllowed(CrudOperation.READ)) {
                register(itemPath, RequestMethod.GET, controller, "getById");
            }
            if (meta.isOperationAllowed(CrudOperation.UPDATE)) {
                register(itemPath, RequestMethod.PUT, controller, "update");
            }
            if (meta.isOperationAllowed(CrudOperation.DELETE)) {
                register(itemPath, RequestMethod.DELETE, controller, "delete");
            }
            if (meta.isRestorable()) {
                register(itemPath + "/restore", RequestMethod.POST, controller, "restore");
            }
            if (meta.auditEnabled()) {
                register(itemPath + "/history", RequestMethod.GET, controller, "history");
            }
            if (meta.exportEnabled() && meta.isOperationAllowed(CrudOperation.LIST)) {
                register(collectionPath + "/export", RequestMethod.GET, controller, "export");
            }
            if (hasStats(meta, controller)) {
                register(collectionPath + "/stats", RequestMethod.GET, controller, "stats");
            }
            if (meta.importable()) {
                registerImport(collectionPath + "/import", controller.importDataset(), meta, controller::evictCache);
            }
            if (meta.bulkEnabled() && meta.isOperationAllowed(CrudOperation.CREATE)) {
                registerBulk(collectionPath + "/bulk", RequestMethod.POST, controller, "bulkCreate");
            }
            if (meta.bulkEnabled() && meta.isOperationAllowed(CrudOperation.UPDATE)) {
                registerBulk(collectionPath + "/bulk", RequestMethod.PUT, controller, "bulkUpdate");
            }
            if (meta.bulkEnabled() && meta.isOperationAllowed(CrudOperation.DELETE)) {
                registerBulk(collectionPath + "/bulk", RequestMethod.DELETE, controller, "bulkDelete");
            }
            log.info("FlashAPI: routes registered for {} at {}", meta.entityName(), collectionPath);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException("FlashAPI internal error: missing handler method", e);
        }
    }

    private void register(String path, RequestMethod method,
                          FlashController controller, String handlerMethodName)
            throws NoSuchMethodException {

        String mappingKey = method.name() + " " + path;
        if (isAlreadyMapped(path, method)) {
            log.debug("FlashAPI: skipping {} - already mapped by user", mappingKey);
            return;
        }

        RequestMappingInfo info = RequestMappingInfo
                .paths(path)
                .methods(method)
                .build();

        var handler = new FlashEndpointHandler(controller, handlerMethodName, gate, featureGuardHandler);
        var handleMethod = FlashEndpointHandler.class.getMethod("handle",
                jakarta.servlet.http.HttpServletRequest.class,
                jakarta.servlet.http.HttpServletResponse.class,
                java.util.Map.class, java.util.Map.class);

        handlerMapping.registerMapping(info, handler, handleMethod);
    }

    private void registerBulk(String path, RequestMethod method,
                              FlashController controller, String handlerMethodName)
            throws NoSuchMethodException {

        String mappingKey = method.name() + " " + path;
        if (isAlreadyMapped(path, method)) {
            log.debug("FlashAPI: skipping {} - already mapped by user", mappingKey);
            return;
        }

        RequestMappingInfo info = RequestMappingInfo
                .paths(path)
                .methods(method)
                .build();

        var handler = new FlashBulkEndpointHandler(controller, handlerMethodName, gate, featureGuardHandler);
        var handleMethod = FlashBulkEndpointHandler.class.getMethod("handle",
                jakarta.servlet.http.HttpServletRequest.class,
                jakarta.servlet.http.HttpServletResponse.class, Object.class);

        handlerMapping.registerMapping(info, handler, handleMethod);
    }

    private boolean isAlreadyMapped(String path, RequestMethod method) {
        // Normalize: /api/products/{id} matches /api/products/{anything}
        String normalized = " " + path.replaceAll("\\{[^}]+}", "{*}");
        return existingMappings.contains(method.name() + normalized) || existingMappings.contains("ALL" + normalized);
    }

    private Set<String> snapshotExistingMappings() {
        return handlerMapping.getHandlerMethods().keySet().stream()
                .flatMap(info -> {
                    Set<String> patterns = info.getPatternValues();
                    Set<RequestMethod> methods = info.getMethodsCondition().getMethods();
                    if (methods.isEmpty()) {
                        return patterns.stream().map(p -> "ALL " + p.replaceAll("\\{[^}]+}", "{*}"));
                    }
                    return methods.stream()
                            .flatMap(m -> patterns.stream().map(p -> m.name() + " " + p.replaceAll("\\{[^}]+}", "{*}")));
                })
                .collect(Collectors.toUnmodifiableSet());
    }

    private String normalizePath(String path) {
        if (path.endsWith("/")) path = path.substring(0, path.length() - 1);
        if (!path.startsWith("/")) path = "/" + path;
        return path;
    }
}
