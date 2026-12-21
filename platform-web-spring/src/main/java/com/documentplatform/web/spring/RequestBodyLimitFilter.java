package com.documentplatform.web.spring;

import com.documentplatform.web.RequestTooLargeException;
import com.documentplatform.web.WebCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Every request body that is not a file has a size limit, whatever endpoint it is for and whether or not its length was
 * announced. A body whose announced length is over the limit is refused before it is read; one that comes without a
 * length, or with a wrong one, is refused as soon as more than the limit has been read. A body of a file type (the
 * exempt content types) has the larger file limit instead: the caller chooses the content type, so no body is ever
 * unlimited, and an endpoint for files sets its own, smaller limit.
 *
 * <p>The refusal is a {@link RequestTooLargeException} ({@link WebCode#WEB_REQUEST_TOO_LARGE}, HTTP 413). Before the
 * body is read it goes to the app's {@link HandlerExceptionResolver}, so the app's own error handler answers in the
 * app's error format; with none, or when none handles it, the answer is a bare 413. While the body is read it is thrown
 * from the read, and the app's handler finds the code with {@code HasPlatformCode.codeOf}. Runs after sign-in.
 */
@Order(Ordered.LOWEST_PRECEDENCE - 10)
public final class RequestBodyLimitFilter extends OncePerRequestFilter {

    private final long limit;
    private final long fileLimit;
    private final List<String> exemptTypes;
    private final HandlerExceptionResolver errors;

    /**
     * @param limit       the largest body in bytes, at least 1
     * @param fileLimit   the largest body of a file type in bytes, at least {@code limit}
     * @param exemptTypes the file types: lower-case {@code type/subtype} or {@code type/*}
     * @param errors      the app's resolver; null answers a bare 413
     */
    public RequestBodyLimitFilter(long limit, long fileLimit, List<String> exemptTypes, HandlerExceptionResolver errors) {
        if (limit < 1) throw new IllegalArgumentException("the limit must be at least one byte");
        if (fileLimit < limit) throw new IllegalArgumentException("the file limit must be at least the limit");
        this.limit = limit;
        this.fileLimit = fileLimit;
        this.exemptTypes = List.copyOf(exemptTypes);
        this.errors = errors;
    }

    /** The limit in bytes. */
    public long limit() {
        return limit;
    }

    /** The limit in bytes for a body of a file type. */
    public long fileLimit() {
        return fileLimit;
    }

    /** The file types, which have the file limit. */
    public List<String> exemptTypes() {
        return exemptTypes;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long applies = isFile(request.getContentType()) ? fileLimit : limit;
        if (request.getContentLengthLong() > applies) {
            refuse(request, response, applies);
        } else {
            chain.doFilter(new Limited(request, applies), response);
        }
    }

    private void refuse(HttpServletRequest request, HttpServletResponse response, long applies) throws IOException {
        RequestTooLargeException refused = new RequestTooLargeException(applies);
        ModelAndView handled = errors == null ? null : errors.resolveException(request, response, null, refused);
        if (handled == null && !response.isCommitted()) {
            response.sendError(WebCode.WEB_REQUEST_TOO_LARGE.httpStatus().orElse(413));
        }
    }

    private boolean isFile(String contentType) {
        if (contentType == null) return false;
        String type = contentType.toLowerCase(Locale.ROOT);
        int semicolon = type.indexOf(';');
        if (semicolon >= 0) type = type.substring(0, semicolon);
        type = type.strip();
        for (String exempt : exemptTypes) {
            if (exempt.endsWith("/*") ? type.startsWith(exempt.substring(0, exempt.length() - 1)) : type.equals(exempt)) {
                return true;
            }
        }
        return false;
    }

    private static final class Limited extends HttpServletRequestWrapper {
        private final long limit;
        private ServletInputStream stream;
        private BufferedReader reader;

        Limited(HttpServletRequest request, long limit) {
            super(request);
            this.limit = limit;
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (stream == null) stream = new Counted(super.getInputStream(), limit);
            return stream;
        }

        @Override
        public BufferedReader getReader() throws IOException {
            if (reader == null) {
                String charset = Objects.requireNonNullElse(getCharacterEncoding(), StandardCharsets.UTF_8.name());
                reader = new BufferedReader(new InputStreamReader(getInputStream(), charset));
            }
            return reader;
        }
    }

    private static final class Counted extends ServletInputStream {
        private final ServletInputStream in;
        private final long limit;
        private long read;

        Counted(ServletInputStream in, long limit) {
            this.in = in;
            this.limit = limit;
        }

        private int counted(int bytes) throws IOException {
            if (bytes > 0) read += bytes;
            if (read > limit) throw new RequestTooLargeException(limit);
            return bytes;
        }

        @Override
        public int read() throws IOException {
            int value = in.read();
            if (value >= 0) counted(1);
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            return counted(in.read(buffer, offset, length));
        }

        @Override
        public boolean isFinished() {
            return in.isFinished();
        }

        @Override
        public boolean isReady() {
            return in.isReady();
        }

        @Override
        public void setReadListener(ReadListener listener) {
            in.setReadListener(listener);
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }
}
