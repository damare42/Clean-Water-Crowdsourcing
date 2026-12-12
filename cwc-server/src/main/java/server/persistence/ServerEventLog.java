package server.persistence;

import model.security.SecurityEventType;

import java.util.UUID;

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

    /**
     * Records an event done by a command-line tool rather than an account (e.g.
     * {@link ServerEventType#IMPORTED} by {@code import-sqlite}), in the current transaction if
     * there is one. Actor and subject are names only: unlike {@link #record(ServerEventType,
     * String, String, String)} they are never linked to an account, even one with that username.
     *
     * @param type what happened
     * @param tool the tool's name (the actor)
     * @param subject what it acted on, or null
     * @param detail more information, or null
     */
    void recordByTool(ServerEventType type, String tool, String subject, String detail);

    /**
     * An account named in an event: its stable id (exact, even after its username is taken
     * by a newer account) and the name it had.
     *
     * @param id   the account id, or null if there is none
     * @param name the username ("" if none)
     */
    record Party(UUID id, String name) {
    }

    /**
     * Records an administrator action on an account (P4.4), with the exact account ids, in the
     * current transaction if there is one.
     *
     * @param type ACCOUNT_BANNED, ACCOUNT_UNBANNED or ACCOUNT_DELETED
     * @param actor the administrator
     * @param subject the account acted on
     * @param detail more information, or null
     */
    void record(SecurityEventType type, Party actor, Party subject, String detail);

    /**
     * Like {@link #record(SecurityEventType, Party, Party, String)}, for a server event type
     * (e.g. {@link ServerEventType#SESSION_REVOKED}).
     */
    void record(ServerEventType type, Party actor, Party subject, String detail);
}
