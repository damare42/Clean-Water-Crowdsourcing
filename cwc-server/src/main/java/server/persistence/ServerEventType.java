package server.persistence;

/**
 * Security log events that only the server records, next to the core's
 * {@link model.security.SecurityEventType}s. The names are stored in
 * {@code security_log.event_type} (checked by the schema): do not rename or remove them.
 */
public enum ServerEventType {
    /** A password was changed; the account's other sessions were signed out. */
    PASSWORD_CHANGED,
    /** Sessions were revoked, e.g. "sign out everywhere" (admin, P4.4). */
    SESSION_REVOKED,
    /** A client went over a request limit (recorded once per episode, not per request). */
    RATE_LIMITED,
    /** Data was imported from a desktop database (P4.5). */
    IMPORTED
}
