package server.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.web.filter.OncePerRequestFilter;
import server.auth.CurrentSession;
import server.auth.SessionAuthentication;
import server.auth.SessionService;
import server.persistence.ClientType;

import java.io.IOException;
import java.util.Optional;

/**
 * Authenticates a request by its session token: the Bearer header for desktop requests,
 * the session cookie for web requests (see {@link RequestClient}). An unknown, expired or
 * revoked token leaves the request anonymous, so protected endpoints answer 401.
 */
public final class SessionAuthenticationFilter extends OncePerRequestFilter {

    /**
     * Request attribute: the {@link server.persistence.Revocation} of a refused token, if the
     * server ended its session (the 401 then says why).
     */
    public static final String REVOCATION = SessionAuthenticationFilter.class.getName() + ".revocation";

    /**
     * Request attribute: {@code Boolean.TRUE} if the request carried a token that is not (or no
     * longer) valid, e.g. an expired session; a web page then says that the session ended.
     */
    public static final String STALE_TOKEN = SessionAuthenticationFilter.class.getName() + ".stale";

    private final SessionService sessions;
    private final String cookieName;
    private final SecurityContextHolderStrategy contexts = SecurityContextHolder.getContextHolderStrategy();

    public SessionAuthenticationFilter(SessionService sessions, String cookieName) {
        this.sessions = sessions;
        this.cookieName = cookieName;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        ClientType client = RequestClient.of(request);
        String token = client == ClientType.DESKTOP ? RequestClient.bearerToken(request) : cookie(request);
        if (token != null) {
            Optional<CurrentSession> session = sessions.resolve(token, client);
            if (session.isPresent()) {
                SecurityContext context = contexts.createEmptyContext();
                context.setAuthentication(new SessionAuthentication(session.get()));
                contexts.setContext(context);
            } else {
                request.setAttribute(STALE_TOKEN, Boolean.TRUE);
                sessions.revocation(token).ifPresent(reason -> request.setAttribute(REVOCATION, reason));
            }
        }
        chain.doFilter(request, response);
    }

    private String cookie(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (cookieName.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }
}
