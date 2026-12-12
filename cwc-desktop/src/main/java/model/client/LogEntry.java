package model.client;

import model.security.SecurityEvent;
import model.security.SecurityEventType;

import java.time.Instant;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * One row of the security log as the app shows it. A server also logs events of its own
 * (password changes, sessions signed out, rate limits, imports), so the type is kept as text,
 * with the core's {@link SecurityEventType} when it is one.
 *
 * @param sequence   the event's number; higher is newer
 * @param occurredAt when it happened
 * @param type       the event type's name, e.g. LOGIN_SUCCESS or SESSION_REVOKED
 * @param actor      who acted ("" if nobody)
 * @param subject    the account acted on, or the username tried ("" if none)
 * @param address    the client address, if the server knows it ("" otherwise)
 * @param detail     more information ("" if none)
 */
public record LogEntry(long sequence, Instant occurredAt, String type, String actor, String subject, String address,
                       String detail) {

    /** Labels of the server's own event types. */
    private static final Map<String, String> SERVER_LABELS = Map.of(
            "PASSWORD_CHANGED", "Password changed",
            "SESSION_REVOKED", "Signed out everywhere",
            "RATE_LIMITED", "Rate limited",
            "IMPORTED", "Imported");

    public LogEntry {
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(type, "type");
        actor = actor == null ? "" : actor;
        subject = subject == null ? "" : subject;
        address = address == null ? "" : address;
        detail = detail == null ? "" : detail;
    }

    /**
     * @param event an event of the local log
     * @return it as a row
     */
    public static LogEntry of(SecurityEvent event) {
        return new LogEntry(event.sequence(), event.occurredAt(), event.type().name(), event.actor(), event.subject(),
                "", event.detail());
    }

    /**
     * @return the core's type, if this is one of the core's events
     */
    public Optional<SecurityEventType> coreType() {
        return Arrays.stream(SecurityEventType.values()).filter(t -> t.name().equals(type)).findFirst();
    }

    /**
     * @return a label for the user, e.g. "Login succeeded"; an unknown type is shown readably
     */
    public String label() {
        return coreType().map(SecurityEventType::label).orElseGet(() -> {
            String known = SERVER_LABELS.get(type);
            if (known != null) {
                return known;
            }
            String words = type.toLowerCase(Locale.ROOT).replace('_', ' ');
            return words.isEmpty() ? "?" : Character.toUpperCase(words.charAt(0)) + words.substring(1);
        });
    }
}
