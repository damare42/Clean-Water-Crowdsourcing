package server.persistence;

/**
 * Appends server-only events ({@link ServerEventType}) to the security log, stamped with the
 * server clock and the current client address ({@link server.context.CurrentRequest}). Text
 * is cleaned like the core's {@link model.security.SecurityEvent}: never a password or token.
 */
public interface ServerEventLog {

    /**
     * @param type what happened
     * @param actor the username that acted, or null
     * @param subject the username or other key acted on, or null
     * @param detail more information, or null
     */
    void record(ServerEventType type, String actor, String subject, String detail);
}
