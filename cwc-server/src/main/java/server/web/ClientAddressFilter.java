package server.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;
import server.context.CurrentRequest;

import java.io.IOException;

/**
 * Resolves the client address once per request and makes it available as a request
 * attribute and to the security log ({@link CurrentRequest}).
 */
public final class ClientAddressFilter extends OncePerRequestFilter {

    /** Request attribute holding the client address (String, or absent if unknown). */
    public static final String ATTRIBUTE = ClientAddressFilter.class.getName() + ".ip";

    private final ClientAddressResolver resolver;

    public ClientAddressFilter(ClientAddressResolver resolver) {
        this.resolver = resolver;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String ip = resolver.resolve(request);
        if (ip != null) {
            request.setAttribute(ATTRIBUTE, ip);
        }
        String previous = CurrentRequest.enter(ip);
        try {
            chain.doFilter(request, response);
        } finally {
            CurrentRequest.restore(previous);
        }
    }

    /**
     * @return the client address of the request, or null if unknown
     */
    public static String clientIp(HttpServletRequest request) {
        Object ip = request.getAttribute(ATTRIBUTE);
        return ip instanceof String s ? s : null;
    }
}
