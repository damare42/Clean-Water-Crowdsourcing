package server.web.pages;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.csrf.CsrfToken;
import server.auth.CurrentSession;

import java.util.HashMap;
import java.util.Map;

/**
 * What every page's layout needs: the signed-in account (or none), the navigation it may use
 * and the CSRF token, which the page's scripts send in {@code X-CSRF-TOKEN} with every
 * state-changing request (sign-in, registration, sign-out).
 */
final class PageModel {

    private PageModel() {
    }

    /**
     * @return the signed-in session of the request, or null
     */
    static CurrentSession session() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getPrincipal() instanceof CurrentSession session
                ? session : null;
    }

    /**
     * @param request the page request
     * @param current the id of the navigation entry of this page, or ""
     * @param assets   where the page's files are ({@code assets}: e.g. "/assets/0123456789abcdef")
     * @return the layout's attributes
     */
    static Map<String, Object> common(HttpServletRequest request, String current, WebAssets assets) {
        CurrentSession session = session();
        Map<String, Object> model = new HashMap<>();
        model.put("account", session == null ? null : session.account());
        model.put("nav", NavItem.forAccount(session == null ? null : session.account()));
        model.put("current", current);
        model.put("assets", assets.base());
        // Loading the deferred token creates it (and its cookie) if the browser has none yet.
        model.put("csrfToken", request.getAttribute(CsrfToken.class.getName()) instanceof CsrfToken token
                ? token.getToken() : "");
        return model;
    }
}
