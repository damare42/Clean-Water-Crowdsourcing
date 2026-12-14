package server.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestHandler;
import org.springframework.security.web.csrf.XorCsrfTokenRequestAttributeHandler;

import java.util.function.Supplier;

/**
 * Spring Security's default CSRF handling (BREACH-safe masked tokens), except that the
 * token is only accepted from the {@code X-CSRF-TOKEN} header, never from a request or
 * query parameter such as {@code ?_csrf=}: a token in a URL can leak through logs and
 * Referer headers, and reading a parameter could mean parsing a request body.
 * <p>
 * A token that cannot be un-masked (e.g. right length, but not UTF-8 afterwards) counts as
 * missing: the request gets the ordinary 403, not a 500.
 */
public final class HeaderOnlyCsrfTokenRequestHandler implements CsrfTokenRequestHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(HeaderOnlyCsrfTokenRequestHandler.class);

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
        try {
            return delegate.resolveCsrfTokenValue(headerOnly, csrfToken);
        } catch (IllegalArgumentException e) {
            // Spring's un-masking throws "Decoding failed" for bytes that are not UTF-8.
            LOGGER.debug("Ignoring a CSRF token that cannot be decoded");
            return null;
        }
    }
}
