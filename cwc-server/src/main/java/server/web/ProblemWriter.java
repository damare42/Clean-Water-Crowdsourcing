package server.web;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.Map;

/**
 * Writes RFC 9457 {@code application/problem+json} responses from servlet filters and
 * Spring Security handlers, where no MVC exception handler runs.
 */
public final class ProblemWriter {

    /** The problem media type. */
    public static final String PROBLEM_JSON = "application/problem+json";

    private final JsonMapper json;

    public ProblemWriter(JsonMapper json) {
        this.json = json;
    }

    /**
     * @param status the status
     * @param detail a message for the client; never a stack trace or exception text
     * @return the problem body
     */
    public static ProblemDetail problem(HttpStatus status, String detail) {
        ProblemDetail problem = ProblemDetail.forStatus(status);
        problem.setTitle(status.getReasonPhrase());
        if (detail != null) {
            problem.setDetail(detail);
        }
        return problem;
    }

    /**
     * Writes the problem unless the response is already committed.
     */
    public void write(HttpServletResponse response, HttpStatus status, String detail) throws IOException {
        write(response, status, detail, Map.of());
    }

    /**
     * Writes the problem, with extra members (e.g. {@code reason}), unless the response is
     * already committed.
     */
    public void write(HttpServletResponse response, HttpStatus status, String detail, Map<String, Object> properties)
            throws IOException {
        if (response.isCommitted()) {
            return;
        }
        ProblemDetail problem = problem(status, detail);
        properties.forEach(problem::setProperty);
        response.setStatus(status.value());
        // JSON is always UTF-8 (RFC 8259), so no charset parameter, as on the MVC responses.
        response.setContentType(PROBLEM_JSON);
        response.getOutputStream().write(json.writeValueAsBytes(problem));
        response.flushBuffer();
    }
}
