package io.github.hackermanme.flashapi.idempotency;

import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.exception.FlashApiException;
import io.github.hackermanme.flashapi.exception.ProblemWriter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;
import org.springframework.web.util.WebUtils;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

/** Buffers requests carrying an Idempotency-Key so that both bodies can be read by the interceptor. */
public class IdempotencyFilter extends OncePerRequestFilter {

    private static final Set<String> MUTABLE_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");

    private final int maxBodySize;
    private final ProblemWriter problems;

    public IdempotencyFilter(int maxBodySize, ProblemWriter problems) {
        this.maxBodySize = maxBodySize;
        this.problems = problems;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String key = request.getHeader(IdempotencyInterceptor.IDEMPOTENCY_KEY_HEADER);
        if (key == null || key.isEmpty() || !MUTABLE_METHODS.contains(request.getMethod())) return true;
        String type = String.valueOf(request.getContentType()).toLowerCase(Locale.ROOT);
        return type.startsWith("multipart/") || type.startsWith("application/x-www-form-urlencoded");
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!isAsyncDispatch(request)) {
            byte[] body = request.getInputStream().readNBytes(maxBodySize + 1);
            if (body.length > maxBodySize) {
                problems.write(request, response, new FlashApiException(ErrorCode.BODY_TOO_LARGE));
                return;
            }
            request.setAttribute(IdempotencyInterceptor.ATTR_BODY, new String(body, StandardCharsets.UTF_8));
            request = new BufferedBodyRequest(request, body);
            response = new ContentCachingResponseWrapper(response);
        }

        chain.doFilter(request, response);

        ContentCachingResponseWrapper wrapper =
                WebUtils.getNativeResponse(response, ContentCachingResponseWrapper.class);
        if (wrapper != null && !isAsyncStarted(request)) {
            wrapper.copyBodyToResponse();
        }
    }

    private static final class BufferedBodyRequest extends HttpServletRequestWrapper {

        private final ByteArrayInputStream body;

        BufferedBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = new ByteArrayInputStream(body);
        }

        @Override
        public ServletInputStream getInputStream() {
            return new ServletInputStream() {
                @Override public int read() { return body.read(); }
                @Override public int read(byte[] target, int offset, int length) {
                    return body.read(target, offset, length);
                }
                @Override public boolean isFinished() { return body.available() == 0; }
                @Override public boolean isReady() { return true; }
                @Override public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException();
                }
            };
        }

        @Override
        public BufferedReader getReader() throws IOException {
            String encoding = getCharacterEncoding();
            return new BufferedReader(new InputStreamReader(getInputStream(),
                    encoding == null ? StandardCharsets.UTF_8.name() : encoding));
        }
    }
}
