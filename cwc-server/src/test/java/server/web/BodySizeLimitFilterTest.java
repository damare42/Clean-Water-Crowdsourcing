package server.web;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import server.config.CwcProperties;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BodySizeLimitFilterTest {

    private final BodySizeLimitFilter filter = new BodySizeLimitFilter(new ProblemWriter(JsonMapper.builder().build()),
            new SecurityHeaders(new CwcProperties()));

    /** A chunked body of the given size that counts how much of it was read. */
    private static final class EndlessBody extends ServletInputStream {
        final long size;
        long read;

        EndlessBody(long size) {
            this.size = size;
        }

        @Override
        public int read() {
            if (read >= size) {
                return -1;
            }
            read++;
            return 'a';
        }

        @Override
        public boolean isFinished() {
            return read >= size;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener listener) {
        }
    }

    private static HttpServletRequest chunked(MockHttpServletRequest base, ServletInputStream body) {
        base.addHeader("Transfer-Encoding", "chunked");
        return new HttpServletRequestWrapper(base) {
            @Override
            public ServletInputStream getInputStream() {
                return body;
            }

            @Override
            public long getContentLengthLong() {
                return -1;
            }

            @Override
            public int getContentLength() {
                return -1;
            }
        };
    }

    @Test
    void aHugeChunkedBodyIsRefusedAfterReadingOnlyTheLimit() throws Exception {
        EndlessBody body = new EndlessBody(250L * 1024 * 1024);
        MockHttpServletRequest base = new MockHttpServletRequest("DELETE", "/api/v1/me");
        base.setContentType("application/x-www-form-urlencoded");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(chunked(base, body), response, chain);

        assertEquals(413, response.getStatus());
        assertEquals(BodySizeLimitFilter.MAX_BYTES + 1, body.read, "only the limit plus one byte is read");
        assertNull(chain.getRequest(), "the rest of the chain never sees the request");
        assertEquals("nosniff", response.getHeader("X-Content-Type-Options"));
        assertTrue(response.getHeader("Content-Security-Policy").contains("default-src 'self'"));
        assertEquals("application/problem+json", response.getContentType());
    }

    @Test
    void aDeclaredLengthOverTheLimitIsRefusedWithoutReading() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        request.setContent(new byte[BodySizeLimitFilter.MAX_BYTES + 1]);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        assertEquals(413, response.getStatus());
    }

    @Test
    void smallBodiesArePassedOnAndFormsAreNeverParsed() throws Exception {
        byte[] body = "phone=12&_csrf=abc".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = new MockHttpServletRequest("PATCH", "/api/v1/me");
        request.setContentType("application/x-www-form-urlencoded");
        request.setContent(body);
        request.setQueryString("a=1&b=%20x");
        request.addParameter("phone", "12");    // what a container would parse from the form body
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        HttpServletRequest passed = (HttpServletRequest) chain.getRequest();
        assertArrayEquals(body, passed.getInputStream().readAllBytes());
        assertNull(passed.getParameter("phone"), "form fields are not parameters");
        assertNull(passed.getParameter("_csrf"));
        assertEquals("1", passed.getParameter("a"));
        assertEquals(" x", passed.getParameter("b"));
    }
}
