package server.web.dto;

/**
 * The CSRF token for web clients: send it back in the named header with every POST, PATCH,
 * PUT and DELETE. Fetch a new one after logging in or out.
 *
 * @param headerName the header name
 * @param token      the token value
 */
public record CsrfResponse(String headerName, String token) {
}
