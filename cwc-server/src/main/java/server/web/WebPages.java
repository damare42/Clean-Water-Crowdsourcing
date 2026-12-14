package server.web;

import jakarta.servlet.http.HttpServletRequest;
import server.persistence.ClientType;
import server.persistence.Revocation;

import java.util.List;

/**
 * Tells requests for the web client's pages from everything else (the API, its files under
 * {@code /assets/}, health and API docs). A signed-out visitor of a page is sent to the
 * sign-in page instead of getting a 401 problem, and a page's errors are pages too; the API
 * answers exactly as before.
 */
public final class WebPages {

    /** The sign-in page. */
    public static final String SIGN_IN = "/signin";
    /** The {@code reason} of the sign-in page when a session is no longer valid (e.g. expired). */
    public static final String REASON_EXPIRED = "expired";
    /** The {@code reason} of the sign-in page after signing out. */
    public static final String REASON_LOGGED_OUT = "logged_out";

    private static final List<String> NOT_PAGES = List.of("/api/", "/assets/", "/actuator", "/v3/", "/error");

    private WebPages() {
    }

    /**
     * @return whether the request is a browser's GET or HEAD of a page (desktop requests, see
     *         {@link RequestClient}, are always API requests)
     */
    public static boolean isPage(HttpServletRequest request) {
        String method = request.getMethod();
        if (!"GET".equals(method) && !"HEAD".equals(method) || RequestClient.of(request) != ClientType.WEB) {
            return false;
        }
        String path = request.getRequestURI().substring(request.getContextPath().length());
        for (String prefix : NOT_PAGES) {
            if (path.startsWith(prefix) || path.equals(prefix.replaceAll("/$", ""))) {
                return false;
            }
        }
        return true;
    }

    /**
     * @return where a signed-out page request goes: the sign-in page, with the reason if the
     *         request carried a session the server ended (e.g. banned) or that has expired
     */
    public static String signInLocation(HttpServletRequest request) {
        String location = request.getContextPath() + SIGN_IN;
        if (request.getAttribute(SessionAuthenticationFilter.REVOCATION) instanceof Revocation reason) {
            return location + "?reason=" + reason.code();
        }
        if (Boolean.TRUE.equals(request.getAttribute(SessionAuthenticationFilter.STALE_TOKEN))) {
            return location + "?reason=" + REASON_EXPIRED;
        }
        return location;
    }
}
