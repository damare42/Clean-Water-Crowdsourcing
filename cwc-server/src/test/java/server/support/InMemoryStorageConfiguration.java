package server.support;

import model.persistence.InMemorySecurityLogRepository;
import model.persistence.InMemorySettingsRepository;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * In-memory storage for hermetic server tests (no database): use with
 * {@link HermeticServerTest}.
 */
@TestConfiguration(proxyBeanMethods = false)
@Import(TestClockConfiguration.class)
public class InMemoryStorageConfiguration {

    @Bean
    InMemorySessionRepository sessionRepository() {
        return new InMemorySessionRepository();
    }

    @Bean
    InMemoryServerAccountRepository accountRepository(InMemorySessionRepository sessions) {
        return new InMemoryServerAccountRepository(sessions);
    }

    @Bean
    ResettableSecurityLogRepository securityLogRepository() {
        return new ResettableSecurityLogRepository();
    }

    @Bean
    InMemoryServerEventLog serverEventLog(ResettableSecurityLogRepository log) {
        return new InMemoryServerEventLog(log);
    }

    @Bean
    InMemoryServerReportRepository sourceReportRepository(InMemoryServerAccountRepository accounts) {
        return new InMemoryServerReportRepository(accounts);
    }

    @Bean
    InMemoryServerPurityReportRepository purityReportRepository(InMemoryServerAccountRepository accounts) {
        return new InMemoryServerPurityReportRepository(accounts);
    }

    @Bean
    InMemorySettingsRepository settingsRepository() {
        return new InMemorySettingsRepository();
    }

    @Bean
    InMemoryImportStore importStore() {
        return new InMemoryImportStore();
    }

    @Bean
    NoOpTransactionManager transactionManager() {
        return new NoOpTransactionManager();
    }

    /**
     * The core's in-memory security log, which can be emptied between tests. It also keeps
     * every row (core and server events, see {@link InMemoryServerEventLog}) in one sequence
     * for the admin API's keyset pages.
     */
    public static final class ResettableSecurityLogRepository implements model.persistence.SecurityLogRepository,
            server.persistence.SecurityLogReader {
        private volatile InMemorySecurityLogRepository delegate = new InMemorySecurityLogRepository();
        private final java.util.List<server.persistence.LoggedEvent> rows = new java.util.ArrayList<>();

        public synchronized void clear() {
            delegate = new InMemorySecurityLogRepository();
            rows.clear();
        }

        @Override
        public synchronized model.security.SecurityEvent append(java.time.Instant occurredAt,
                                                                model.security.SecurityEventType type, String actor,
                                                                String subject, String detail) {
            model.security.SecurityEvent event = delegate.append(occurredAt, type, actor, subject, detail);
            addRow(event.occurredAt(), type.name(), null, event.actor(), null, event.subject(), event.detail());
            return event;
        }

        /** Appends a core event with exact account ids (admin actions). */
        synchronized void appendWithIds(java.time.Instant occurredAt, model.security.SecurityEventType type,
                                        java.util.UUID actorId, String actor, java.util.UUID subjectId,
                                        String subject, String detail) {
            model.security.SecurityEvent event = delegate.append(occurredAt, type, actor, subject, detail);
            addRow(event.occurredAt(), type.name(), actorId, event.actor(), subjectId, event.subject(),
                    event.detail());
        }

        synchronized void addRow(java.time.Instant at, String type, java.util.UUID actorId, String actor,
                                 java.util.UUID subjectId, String subject, String detail) {
            rows.add(new server.persistence.LoggedEvent(rows.size() + 1L, at, type, actorId, actor, subjectId,
                    subject, server.context.CurrentRequest.clientIp(), detail));
        }

        @Override
        public synchronized java.util.List<server.persistence.LoggedEvent> newestFirst(long before, int limit) {
            java.util.List<server.persistence.LoggedEvent> page = new java.util.ArrayList<>();
            for (int i = rows.size() - 1; i >= 0 && page.size() < limit; i--) {
                if (rows.get(i).id() < before) {
                    page.add(rows.get(i));
                }
            }
            return page;
        }

        @Override
        public java.util.List<model.security.SecurityEvent> findNewestFirst(int limit) {
            return delegate.findNewestFirst(limit);
        }

        @Override
        public java.util.Optional<java.time.Instant> findLatest(model.security.SecurityEventType type,
                                                                String subject) {
            return delegate.findLatest(type, subject);
        }

        @Override
        public int countAfter(model.security.SecurityEventType type, String subject, java.time.Instant after) {
            return delegate.countAfter(type, subject, after);
        }
    }
}
