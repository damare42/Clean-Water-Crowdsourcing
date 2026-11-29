package server.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The first filter of every request (a servlet filter at the highest precedence, before
 * Spring Security and anything else that could read the body): request bodies are limited
 * to {@value #MAX_BYTES} bytes.
 * <ul>
 *     <li>A larger Content-Length is refused with 413 without reading anything.</li>
 *     <li>Otherwise the body is read here, at most {@value #MAX_BYTES} + 1 bytes (so a
 *         chunked body of any size costs at most that much memory), and refused with 413 if
 *         it is longer.</li>
 *     <li>The rest of the request sees the buffered body. Its parameters are those of the
 *         query string only: form bodies are never parsed (the API is JSON).</li>
 * </ul>
 * The 413 response carries the same security headers as every other response.
 */
public final class BodySizeLimitFilter extends OncePerRequestFilter {

    /** The largest accepted request body. */
    public static final int MAX_BYTES = 16 * 1024;

    private final ProblemWriter problems;
    private final SecurityHeaders headers;

    public BodySizeLimitFilter(ProblemWriter problems, SecurityHeaders headers) {
        this.problems = problems;
        this.headers = headers;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long declared = request.getContentLengthLong();
        if (declared > MAX_BYTES) {
            reject(request, response);
            return;
        }
        byte[] body = new byte[0];
        if (declared > 0 || request.getHeader("Transfer-Encoding") != null) {
            try (InputStream in = request.getInputStream()) {
                body = in.readNBytes(MAX_BYTES + 1);
            }
            if (body.length > MAX_BYTES) {
                reject(request, response);
                return;
            }
        }
        chain.doFilter(new BufferedRequest(request, body), response);
    }

    private void reject(HttpServletRequest request, HttpServletResponse response) throws IOException {
        headers.write(request, response);
        problems.write(response, HttpStatus.CONTENT_TOO_LARGE, tooLargeDetail());
    }

    /**
     * @return the problem detail for a body over the limit
     */
    static String tooLargeDetail() {
        return "The request body is larger than " + MAX_BYTES + " bytes";
    }

    /** The request with its body already read; parameters from the query string only. */
    static final class BufferedRequest extends HttpServletRequestWrapper {
        private final byte[] body;
        private final Map<String, String[]> parameters;
        private boolean used;

        BufferedRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
            this.parameters = Collections.unmodifiableMap(queryParameters(request.getQueryString()));
        }

        @Override
        public ServletInputStream getInputStream() {
            used = true;
            return new BufferedStream(new ByteArrayInputStream(body));
        }

        @Override
        public BufferedReader getReader() {
            String encoding = getCharacterEncoding();
            Charset charset;
            try {
                charset = encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
            } catch (IllegalArgumentException e) {
                charset = StandardCharsets.UTF_8;
            }
            return new BufferedReader(new InputStreamReader(getInputStream(), charset));
        }

        @Override
        public int getContentLength() {
            return body.length;
        }

        @Override
        public long getContentLengthLong() {
            return body.length;
        }

        @Override
        public String getParameter(String name) {
            String[] values = parameters.get(name);
            return values == null ? null : values[0];
        }

        @Override
        public Map<String, String[]> getParameterMap() {
            return parameters;
        }

        @Override
        public Enumeration<String> getParameterNames() {
            return Collections.enumeration(parameters.keySet());
        }

        @Override
        public String[] getParameterValues(String name) {
            String[] values = parameters.get(name);
            return values == null ? null : values.clone();
        }

        boolean bodyWasRead() {
            return used;
        }

        private static Map<String, String[]> queryParameters(String query) {
            Map<String, String[]> result = new LinkedHashMap<>();
            if (query == null || query.isEmpty()) {
                return result;
            }
            UriComponentsBuilder.newInstance().query(query).build().getQueryParams().forEach((name, values) -> {
                String key = decode(name);
                if (key != null) {
                    List<String> decoded = values.stream().map(v -> v == null ? "" : decode(v))
                            .filter(v -> v != null).toList();
                    result.put(key, decoded.toArray(String[]::new));
                }
            });
            return result;
        }

        private static String decode(String text) {
            try {
                return URLDecoder.decode(text, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    private static final class BufferedStream extends ServletInputStream {
        private final ByteArrayInputStream in;

        BufferedStream(ByteArrayInputStream in) {
            this.in = in;
        }

        @Override
        public int read() {
            return in.read();
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            return in.read(buffer, offset, length);
        }

        @Override
        public boolean isFinished() {
            return in.available() == 0;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener listener) {
            throw new UnsupportedOperationException("Non-blocking reads are not supported");
        }
    }
}
