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
    InMemoryServerEventLog serverEventLog() {
        return new InMemoryServerEventLog();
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
    NoOpTransactionManager transactionManager() {
        return new NoOpTransactionManager();
    }

    /** The core's in-memory security log, which can be emptied between tests. */
    public static final class ResettableSecurityLogRepository implements model.persistence.SecurityLogRepository {
        private volatile InMemorySecurityLogRepository delegate = new InMemorySecurityLogRepository();

        public void clear() {
            delegate = new InMemorySecurityLogRepository();
        }

        @Override
        public model.security.SecurityEvent append(java.time.Instant occurredAt,
                                                   model.security.SecurityEventType type, String actor,
                                                   String subject, String detail) {
            return delegate.append(occurredAt, type, actor, subject, detail);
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
