package server.web;

import model.service.PermissionDeniedException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import server.persistence.ServerBusyException;

/**
 * Turns exceptions into problem responses. Clients get a status and a message meant for
 * them; unexpected errors give a generic message, and their details (stack traces,
 * exception text) only go to the server log.
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(ApiExceptionHandler.class);

    /** The detail of every 404. */
    public static final String MSG_NOT_FOUND = "There is nothing at this address";

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ProblemDetail> api(ApiException e) {
        HttpHeaders headers = new HttpHeaders();
        if (e instanceof RateLimitedException limited) {
            headers.set(HttpHeaders.RETRY_AFTER, Long.toString(limited.getRetryAfterSeconds()));
        }
        return response(e.getStatus(), e.getMessage(), headers);
    }

    @ExceptionHandler(PermissionDeniedException.class)
    ResponseEntity<ProblemDetail> denied(PermissionDeniedException e) {
        // The core has recorded the denial in the security log (with the client address).
        return response(HttpStatus.FORBIDDEN, e.getMessage(), new HttpHeaders());
    }

    @ExceptionHandler(ServerBusyException.class)
    ResponseEntity<ProblemDetail> busy(ServerBusyException e) {
        LOGGER.warn("A request gave up waiting for a lock held by a running import");
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.RETRY_AFTER, Long.toString(ServerBusyException.RETRY_AFTER_SECONDS));
        return response(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage(), headers);
    }

    @ExceptionHandler(DataAccessResourceFailureException.class)
    ResponseEntity<ProblemDetail> unavailable(DataAccessResourceFailureException e) {
        LOGGER.error("The database is not available", e);
        return response(HttpStatus.SERVICE_UNAVAILABLE, "The service is temporarily unavailable", new HttpHeaders());
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> unexpected(Exception e) {
        LOGGER.error("Unexpected error", e);
        return response(HttpStatus.INTERNAL_SERVER_ERROR, ErrorGuardFilter.MSG_UNEXPECTED, new HttpHeaders());
    }

    @Override
    protected @Nullable ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        // Parser messages can quote the input: never send them back.
        return new ResponseEntity<>(ProblemWriter.problem(HttpStatus.BAD_REQUEST,
                "The request body is missing, is not valid JSON, or has unknown or wrongly typed fields"),
                HttpStatus.BAD_REQUEST);
    }

    @Override
    protected @Nullable ResponseEntity<Object> handleNoResourceFoundException(NoResourceFoundException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return notFound();
    }

    @Override
    protected @Nullable ResponseEntity<Object> handleNoHandlerFoundException(NoHandlerFoundException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return notFound();
    }

    /** The same answer for every unknown path, without echoing it. */
    private static ResponseEntity<Object> notFound() {
        return new ResponseEntity<>(ProblemWriter.problem(HttpStatus.NOT_FOUND, MSG_NOT_FOUND), HttpStatus.NOT_FOUND);
    }

    private static ResponseEntity<ProblemDetail> response(HttpStatus status, String detail, HttpHeaders headers) {
        return ResponseEntity.status(status).headers(headers)
                .contentType(org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON)
                .body(ProblemWriter.problem(status, detail));
    }
}
