package server.web.dto;

import server.persistence.LoggedEvent;

import java.time.Instant;
import java.util.UUID;

/**
 * One security log event.
 *
 * @param id          the event's id; higher is newer
 * @param occurredAt  when it happened (server clock)
 * @param eventType   what happened: a core type (LOGIN_SUCCESS, LOGIN_FAILURE, LOGIN_LOCKED,
 *                    REGISTRATION, ADMIN_CREATED, ACCOUNT_BANNED, ACCOUNT_UNBANNED,
 *                    ACCOUNT_DELETED, PERMISSION_DENIED) or a server one (PASSWORD_CHANGED,
 *                    SESSION_REVOKED, RATE_LIMITED, IMPORTED)
 * @param actorId     the account that acted, if known
 * @param actorName   the name it acted under ("" if none)
 * @param subjectId   the account acted on, if known
 * @param subjectName the name or attempted username acted on ("" if none)
 * @param ip          the client address, if the event came from a request
 * @param detail      more information ("" if none)
 */
public record SecurityLogEntry(long id, Instant occurredAt, String eventType, UUID actorId, String actorName,
                               UUID subjectId, String subjectName, String ip, String detail) {

    /**
     * @param event a stored event
     * @return its description
     */
    public static SecurityLogEntry of(LoggedEvent event) {
        return new SecurityLogEntry(event.id(), event.occurredAt(), event.eventType(), event.actorId(),
                event.actorName(), event.subjectId(), event.subjectName(), event.ip(), event.detail());
    }
}
