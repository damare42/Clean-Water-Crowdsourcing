package server.persistence;

import java.util.Locale;

/**
 * The kind of client a session belongs to. It decides how the session token travels and how
 * long the session lasts (see {@code server.config.CwcProperties.Sessions}).
 */
public enum ClientType {
    /** A browser: the token is in an HttpOnly cookie, and state-changing requests need a CSRF token. */
    WEB,
    /** The desktop app: the token is sent as {@code Authorization: Bearer}; no cookie, no CSRF token. */
    DESKTOP;

    /**
     * @return the value stored in {@code sessions.client}: "web" or "desktop"
     */
    public String dbValue() {
        return name().toLowerCase(Locale.ROOT);
    }

    /**
     * @param value a stored {@code sessions.client} value
     * @return the client type
     * @throws IllegalArgumentException if the value is unknown
     */
    public static ClientType fromDbValue(String value) {
        return valueOf(value.toUpperCase(Locale.ROOT));
    }
}
