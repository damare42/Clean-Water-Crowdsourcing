package server.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestHandler;
import org.springframework.security.web.csrf.XorCsrfTokenRequestAttributeHandler;

import java.util.function.Supplier;

/**
 * Spring Security's default CSRF handling (BREACH-safe masked tokens), except that the
 * token is only accepted from the {@code X-CSRF-TOKEN} header, never from a request or
 * query parameter such as {@code ?_csrf=}: a token in a URL can leak through logs and
 * Referer headers, and reading a parameter could mean parsing a request body.
 */
public final class HeaderOnlyCsrfTokenRequestHandler implements CsrfTokenRequestHandler {

    private final XorCsrfTokenRequestAttributeHandler delegate = new XorCsrfTokenRequestAttributeHandler();

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, Supplier<CsrfToken> csrfToken) {
        delegate.handle(request, response, csrfToken);
    }

    @Override
    public String resolveCsrfTokenValue(HttpServletRequest request, CsrfToken csrfToken) {
        String parameterName = csrfToken.getParameterName();
        HttpServletRequest headerOnly = new HttpServletRequestWrapper(request) {
            @Override
            public String getParameter(String name) {
                return name.equals(parameterName) ? null : super.getParameter(name);
            }
        };
        return delegate.resolveCsrfTokenValue(headerOnly, csrfToken);
    }
}
