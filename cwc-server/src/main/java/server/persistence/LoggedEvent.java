package server.persistence;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One row of the security log as the administrators see it: a core event type
 * ({@link model.security.SecurityEventType}) or a server one ({@link ServerEventType}).
 *
 * @param id          the row id; higher ids are newer
 * @param occurredAt  when it happened (server clock)
 * @param eventType   the type's name
 * @param actorId     the account that acted, if known
 * @param actorName   the name it acted under ("" if none)
 * @param subjectId   the account acted on, if known
 * @param subjectName the name or key acted on ("" if none)
 * @param ip          the client address of the request, if any
 * @param detail      more information ("" if none)
 */
public record LoggedEvent(long id, Instant occurredAt, String eventType, UUID actorId, String actorName,
                          UUID subjectId, String subjectName, String ip, String detail) {

    public LoggedEvent {
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(eventType, "eventType");
        actorName = actorName == null ? "" : actorName;
        subjectName = subjectName == null ? "" : subjectName;
        detail = detail == null ? "" : detail;
    }
}
