package server.web.pages;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import model.service.PermissionDeniedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import server.web.ErrorGuardFilter;
import server.web.WebPages;

import java.util.Map;

/**
 * Errors of page requests ({@link WebPages#isPage}) as pages: 403 for a page the account
 * type may not see, 404 for an unknown page or report number, 500 otherwise (details only in
 * the log). Every other request is left to the API's problem responses.
 */
final class PageExceptionResolver implements HandlerExceptionResolver, Ordered {

    private static final Logger LOGGER = LoggerFactory.getLogger(PageExceptionResolver.class);

    private final WebAssets assets;

    PageExceptionResolver(WebAssets assets) {
        this.assets = assets;
    }

    /** Thrown by a page for an unknown report number. */
    static final class PageNotFoundException extends RuntimeException {
        PageNotFoundException() {
            super("No such page", null, false, false);
        }
    }

    @Override
    public ModelAndView resolveException(HttpServletRequest request, HttpServletResponse response, Object handler,
                                         Exception ex) {
        if (!WebPages.isPage(request) || response.isCommitted()) {
            return null;
        }
        HttpStatus status;
        String message;
        if (ex instanceof PermissionDeniedException) {
            status = HttpStatus.FORBIDDEN;
            message = "Your account type may not see this page.";
        } else if (ex instanceof PageNotFoundException || ex instanceof NoResourceFoundException
                || ex instanceof NoHandlerFoundException) {
            status = HttpStatus.NOT_FOUND;
            message = "There is no such page.";
        } else {
            LOGGER.error("Unexpected error", ex);
            status = HttpStatus.INTERNAL_SERVER_ERROR;
            message = ErrorGuardFilter.MSG_UNEXPECTED + ".";
        }
        Map<String, Object> model = PageModel.common(request, "", assets);
        model.put("status", status.value());
        model.put("heading", status.getReasonPhrase());
        model.put("message", message);
        return new ModelAndView("page-error", model, status);
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
