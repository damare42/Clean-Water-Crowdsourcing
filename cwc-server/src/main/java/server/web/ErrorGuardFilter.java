package server.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Catches exceptions thrown by filters (e.g. a database failure while checking a session)
 * and answers with the same generic 500 problem as the MVC exception handler, inside the
 * security filter chain, so the response still carries the security headers. Details only
 * go to the server log.
 */
public final class ErrorGuardFilter extends OncePerRequestFilter {

    private static final Logger LOGGER = LoggerFactory.getLogger(ErrorGuardFilter.class);

    /** The message of every unexpected error. */
    public static final String MSG_UNEXPECTED = "An unexpected error occurred";

    private final ProblemWriter problems;

    public ErrorGuardFilter(ProblemWriter problems) {
        this.problems = problems;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            chain.doFilter(request, response);
        } catch (RuntimeException | ServletException e) {
            LOGGER.error("Unexpected error", e);
            problems.write(response, HttpStatus.INTERNAL_SERVER_ERROR, MSG_UNEXPECTED);
        }
    }
}
