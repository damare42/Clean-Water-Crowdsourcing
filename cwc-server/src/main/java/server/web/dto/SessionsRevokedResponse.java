package server.web.dto;

/**
 * The answer to "sign out everywhere".
 *
 * @param revoked how many sessions were ended
 */
public record SessionsRevokedResponse(int revoked) {
}
