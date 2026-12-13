package server.support;

import model.security.SecurityEvent;
import model.security.SecurityEventType;
import server.context.CurrentRequest;
import server.persistence.ServerEventLog;
import server.persistence.ServerEventType;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * Server events in memory, for hermetic tests. Thread-safe. Every event is also added to the
 * shared row sequence of the {@link InMemoryStorageConfiguration.ResettableSecurityLogRepository};
 * admin actions with core types go to that core log.
 */
public final class InMemoryServerEventLog implements ServerEventLog {

    /** One recorded server event. */
    public record Recorded(ServerEventType type, String actor, String subject, String detail, String ip) {
    }

    private final InMemoryStorageConfiguration.ResettableSecurityLogRepository log;
    private final List<Recorded> events = new ArrayList<>();

    public InMemoryServerEventLog(InMemoryStorageConfiguration.ResettableSecurityLogRepository log) {
        this.log = log;
    }

    @Override
    public synchronized void record(ServerEventType type, String actor, String subject, String detail) {
        record(type, new Party(null, actor), new Party(null, subject), detail);
    }

    @Override
    public synchronized void recordByTool(ServerEventType type, String tool, String subject, String detail) {
        record(type, new Party(null, tool), new Party(null, subject), detail);
    }

    @Override
    public synchronized void record(ServerEventType type, Party actor, Party subject, String detail) {
        Recorded recorded = new Recorded(type, SecurityEvent.clean(actor.name()), SecurityEvent.clean(subject.name()),
                SecurityEvent.clean(detail), CurrentRequest.clientIp());
        events.add(recorded);
        log.addRow(now(), type.name(), actor.id(), recorded.actor(), subject.id(), recorded.subject(),
                recorded.detail());
    }

    @Override
    public synchronized void record(SecurityEventType type, Party actor, Party subject, String detail) {
        log.appendWithIds(now(), type, actor.id(), actor.name(), subject.id(), subject.name(), detail);
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MILLIS);
    }

    public synchronized List<Recorded> all() {
        return List.copyOf(events);
    }

    public synchronized void clear() {
        events.clear();
    }
}
