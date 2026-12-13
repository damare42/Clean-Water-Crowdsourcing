package server.persistence.jdbc;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import server.config.CwcProperties;

import java.time.Clock;

/**
 * The PostgreSQL repositories (the default storage). The schema is created and upgraded by
 * Flyway from {@code db/migration} at start-up. Hermetic tests replace this configuration
 * with in-memory repositories by setting {@code cwc.storage} to something else.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "cwc", name = "storage", havingValue = "postgres", matchIfMissing = true)
@EnableScheduling
public class JdbcPersistenceConfiguration {

    /** Flyway as the migration role, grants for the runtime role (see {@link DatabaseRoles}). */
    @Bean
    DatabaseRoles databaseRoles(Environment environment) {
        return DatabaseRoles.from(environment);
    }

    /** Warns at start-up if the server's role could change the security log. */
    @Bean
    SmartInitializingSingleton databaseRoleCheck(JdbcClient jdbc) {
        return () -> DatabaseRoles.check(jdbc);
    }

    @Bean
    JdbcAccountRepository accountRepository(JdbcClient jdbc, PlatformTransactionManager txManager, Clock clock) {
        return new JdbcAccountRepository(jdbc, new TransactionTemplate(txManager), clock);
    }

    @Bean
    JdbcSessionRepository sessionRepository(JdbcClient jdbc) {
        return new JdbcSessionRepository(jdbc);
    }

    @Bean
    JdbcSecurityLogRepository securityLogRepository(JdbcClient jdbc, PlatformTransactionManager txManager,
                                                    Clock clock) {
        return new JdbcSecurityLogRepository(jdbc, new TransactionTemplate(txManager), clock);
    }

    @Bean
    JdbcSourceReportRepository sourceReportRepository(JdbcClient jdbc, PlatformTransactionManager txManager) {
        return new JdbcSourceReportRepository(jdbc, new TransactionTemplate(txManager));
    }

    @Bean
    JdbcPurityReportRepository purityReportRepository(JdbcClient jdbc, PlatformTransactionManager txManager) {
        return new JdbcPurityReportRepository(jdbc, new TransactionTemplate(txManager));
    }

    @Bean
    JdbcImportStore importStore(JdbcClient jdbc) {
        return new JdbcImportStore(jdbc);
    }

    @Bean
    JdbcSettingsRepository settingsRepository(JdbcClient jdbc) {
        return new JdbcSettingsRepository(jdbc);
    }

    @Bean
    MaintenanceJob maintenanceJob(JdbcSessionRepository sessions, JdbcSecurityLogRepository log, Clock clock,
                                  CwcProperties properties) {
        return new MaintenanceJob(sessions, log, clock, properties);
    }
}
