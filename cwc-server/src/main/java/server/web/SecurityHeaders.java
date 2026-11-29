package server.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.header.HeaderWriter;
import org.springframework.security.web.header.writers.CacheControlHeadersWriter;
import org.springframework.security.web.header.writers.ContentSecurityPolicyHeaderWriter;
import org.springframework.security.web.header.writers.HstsHeaderWriter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.security.web.header.writers.XContentTypeOptionsHeaderWriter;
import org.springframework.security.web.header.writers.frameoptions.XFrameOptionsHeaderWriter;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import server.config.CwcProperties;

import java.util.List;

/**
 * The security headers of every response, in one place: the security filter chain writes
 * them, and so do the responses written before it runs (the body size limit) or instead of
 * it (requests the firewall rejects).
 */
public final class SecurityHeaders {

    /** Permissions-Policy for every response. */
    static final String PERMISSIONS_POLICY = "geolocation=(self), camera=(), microphone=()";

    private final List<HeaderWriter> writers;

    public SecurityHeaders(CwcProperties properties) {
        HstsHeaderWriter hsts = new HstsHeaderWriter();
        hsts.setIncludeSubDomains(true);
        hsts.setMaxAgeInSeconds(31_536_000);
        if (properties.getWeb().isSecureCookies()) {
            // Production runs behind a TLS proxy, so the request itself may look like plain
            // http; browsers ignore HSTS on real http anyway.
            hsts.setRequestMatcher(AnyRequestMatcher.INSTANCE);
        }
        this.writers = List.of(
                new ContentSecurityPolicyHeaderWriter(contentSecurityPolicy(properties)),
                new XContentTypeOptionsHeaderWriter(),
                new ReferrerPolicyHeaderWriter(ReferrerPolicyHeaderWriter.ReferrerPolicy.SAME_ORIGIN),
                new XFrameOptionsHeaderWriter(XFrameOptionsHeaderWriter.XFrameOptionsMode.DENY),
                new StaticHeadersWriter("Permissions-Policy", PERMISSIONS_POLICY),
                hsts,
                new CacheControlHeadersWriter());
    }

    /**
     * @return the header writers, for the security filter chain
     */
    public List<HeaderWriter> writers() {
        return writers;
    }

    /**
     * Writes the headers on a response that is written outside the security filter chain.
     */
    public void write(HttpServletRequest request, HttpServletResponse response) {
        for (HeaderWriter writer : writers) {
            writer.writeHeaders(request, response);
        }
    }

    /**
     * @return the Content-Security-Policy: same-origin only, plus the configured map tile host
     */
    static String contentSecurityPolicy(CwcProperties properties) {
        String tileHost = properties.getWeb().getTileHost();
        String images = tileHost.isEmpty() ? "'self' data:" : "'self' data: https://" + tileHost;
        return "default-src 'self'; script-src 'self'; style-src 'self'; img-src " + images
                + "; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self';"
                + " object-src 'none'";
    }
}
