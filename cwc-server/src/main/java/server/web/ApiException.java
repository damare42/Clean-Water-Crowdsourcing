package server.web;

import org.springframework.http.HttpStatus;

/**
 * An error answered with a problem response: the status and a message for the client.
 * Carries no stack trace: these are expected outcomes, not bugs.
 */
public class ApiException extends RuntimeException {

    private final HttpStatus status;

    /**
     * @param status the response status
     * @param detail a message for the client
     */
    public ApiException(HttpStatus status, String detail) {
        super(detail, null, false, false);
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
