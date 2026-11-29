package server.web;

import jakarta.servlet.http.HttpServletRequest;
import server.persistence.ClientType;

/**
 * Tells desktop requests from browser requests.
 * <p>
 * A request is a desktop request if it carries an {@code Authorization} header or
 * {@code X-CWC-Client: desktop}. Browsers cannot add either header to a cross-site request
 * without a CORS preflight, which this server never grants, so a forged cross-site request
 * is always a web request. Desktop requests are authenticated only by their Bearer token
 * (never by a cookie) and need no CSRF token; web requests only by the session cookie, and
 * every state-changing web request needs the CSRF token.
 */
public final class RequestClient {

    /** Header the desktop app sends on requests that carry no token yet (login, register). */
    public static final String CLIENT_HEADER = "X-CWC-Client";

    private RequestClient() {
    }

    /**
     * @return the kind of client that sent the request
     */
    public static ClientType of(HttpServletRequest request) {
        if (request.getHeader("Authorization") != null
                || "desktop".equalsIgnoreCase(request.getHeader(CLIENT_HEADER))) {
            return ClientType.DESKTOP;
        }
        return ClientType.WEB;
    }

    /**
     * @return the Bearer token of the request, or null if there is none
     */
    static String bearerToken(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || header.length() < 7 || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        return header.substring(7).strip();
    }
}
