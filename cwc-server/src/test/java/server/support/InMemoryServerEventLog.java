package server.support;

import model.security.SecurityEvent;
import server.context.CurrentRequest;
import server.persistence.ServerEventLog;
import server.persistence.ServerEventType;

import java.util.ArrayList;
import java.util.List;

/**
 * Server events in memory, for hermetic tests. Thread-safe.
 */
public final class InMemoryServerEventLog implements ServerEventLog {

    /** One recorded event. */
    public record Recorded(ServerEventType type, String actor, String subject, String detail, String ip) {
    }

    private final List<Recorded> events = new ArrayList<>();

    @Override
    public synchronized void record(ServerEventType type, String actor, String subject, String detail) {
        events.add(new Recorded(type, SecurityEvent.clean(actor), SecurityEvent.clean(subject),
                SecurityEvent.clean(detail), CurrentRequest.clientIp()));
    }

    public synchronized List<Recorded> all() {
        return List.copyOf(events);
    }

    public synchronized void clear() {
        events.clear();
    }
}
