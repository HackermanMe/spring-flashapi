package io.github.hackermanme.flashapi.idempotency;

import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.exception.FlashApiException;
import io.github.hackermanme.flashapi.exception.ProblemWriter;
import io.github.hackermanme.flashapi.tenant.TenantResolver;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.ContentCachingResponseWrapper;
import org.springframework.web.util.WebUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.*;

public class IdempotencyInterceptor implements HandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyInterceptor.class);
    static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";
    private static final String IDEMPOTENCY_REPLAY_HEADER = "Idempotency-Replay";
    /** Set by {@link IdempotencyFilter} for the requests it buffers. */
    static final String ATTR_BODY = "idempotency.body";
    private static final String ATTR_KEY = "idempotency.key";
    private static final String ATTR_PATH = "idempotency.path";

    private final IdempotencyService idempotencyService;
    private final ObjectProvider<TenantResolver> tenantResolver;
    private final EntityManager entityManager;
    private final ProblemWriter problems;

    public IdempotencyInterceptor(IdempotencyService idempotencyService,
                                  ObjectProvider<TenantResolver> tenantResolver,
                                  EntityManager entityManager, ProblemWriter problems) {
        this.idempotencyService = idempotencyService;
        this.tenantResolver = tenantResolver;
        this.entityManager = entityManager;
        this.problems = problems;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String body = (String) request.getAttribute(ATTR_BODY);
        if (body == null || request.getDispatcherType() != DispatcherType.REQUEST) {
            return true;
        }

        String rawKey = request.getHeader(IDEMPOTENCY_KEY_HEADER);
        String key = scopedKey(request, rawKey);
        String query = request.getQueryString();
        String path = query == null ? request.getRequestURI() : request.getRequestURI() + "?" + query;
        if (path.length() > 500) { // column size
            path = path.substring(0, 436) + IdempotencyService.sha256(path);
        }

        Optional<IdempotencyRecord> existing;
        try {
            existing = idempotencyService.reserve(key, path, request.getMethod(), body);
        } catch (IdempotencyConflictException e) {
            problems.write(request, response, new FlashApiException(ErrorCode.IDEMPOTENCY_CONFLICT));
            return false;
        } catch (PersistenceException | DataIntegrityViolationException | ConcurrencyFailureException e) {
            // another request reserved the same key between the lookup and the insert
            log.debug("Could not reserve idempotency key '{}'", rawKey, e);
            writeInProgress(request, response);
            return false;
        }

        if (existing.isPresent()) {
            if (existing.get().getResponseStatus() == IdempotencyService.PENDING) {
                writeInProgress(request, response);
            } else {
                replayResponse(response, existing.get());
            }
            return false;
        }

        request.setAttribute(ATTR_KEY, key);
        request.setAttribute(ATTR_PATH, path);
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        String key = (String) request.getAttribute(ATTR_KEY);
        if (key == null) {
            return;
        }

        // with open-in-view, a rolled back request can leave changes that our commit would flush
        entityManager.clear();

        int status = response.getStatus();
        if (ex != null || status < 200 || status >= 300) {
            idempotencyService.release(key);
            return;
        }

        idempotencyService.storeResponse(key, (String) request.getAttribute(ATTR_PATH), request.getMethod(),
                (String) request.getAttribute(ATTR_BODY), status,
                extractResponseBody(response), extractResponseHeaders(response));
    }

    /** A key only means something for the user and tenant that sent it. */
    private String scopedKey(HttpServletRequest request, String rawKey) {
        Principal user = request.getUserPrincipal();
        TenantResolver resolver = tenantResolver.getIfAvailable();
        return IdempotencyService.sha256((user == null ? "" : user.getName()) + "\n"
                + (resolver == null ? "" : resolver.resolve(request)) + "\n" + rawKey);
    }

    private void replayResponse(HttpServletResponse response, IdempotencyRecord record) throws IOException {
        response.setStatus(record.getResponseStatus());
        response.setContentType("application/json");
        idempotencyService.parseResponseHeaders(record.getResponseHeaders()).forEach(response::setHeader);
        response.setHeader(IDEMPOTENCY_REPLAY_HEADER, "true");

        if (record.getResponseBody() != null) {
            response.getOutputStream().write(record.getResponseBody().getBytes(StandardCharsets.UTF_8));
        }
    }

    private void writeInProgress(HttpServletRequest request, HttpServletResponse response) throws IOException {
        problems.write(request, response, new FlashApiException(ErrorCode.IDEMPOTENCY_IN_PROGRESS));
    }

    // shortcut: responses are stored as UTF-8 text, binary responses would need a byte column
    private String extractResponseBody(HttpServletResponse response) {
        ContentCachingResponseWrapper wrapper =
                WebUtils.getNativeResponse(response, ContentCachingResponseWrapper.class);
        return wrapper == null ? "" : new String(wrapper.getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    private Map<String, String> extractResponseHeaders(HttpServletResponse response) {
        Map<String, String> headers = new HashMap<>();
        for (String name : response.getHeaderNames()) {
            // these belong to the original caller's connection, not to the result
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.equals("set-cookie") || lower.equals("vary") || lower.startsWith("access-control-")) continue;
            headers.put(name, response.getHeader(name));
        }
        return headers;
    }
}
