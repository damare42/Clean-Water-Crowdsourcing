package server.admin;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import server.persistence.SecurityLogReader;
import server.persistence.ServerAccountRepository;
import server.persistence.ServerEventLog;
import server.persistence.SessionRepository;
import server.reports.DenialThrottle;

import java.time.Clock;

/**
 * The administrators' API service.
 */
@Configuration(proxyBeanMethods = false)
public class AdminConfiguration {

    @Bean
    AdminService adminService(ServerAccountRepository accounts, SessionRepository sessions, ServerEventLog events,
                              SecurityLogReader log, DenialThrottle denials, PlatformTransactionManager txManager,
                              Clock clock) {
        return new AdminService(accounts, sessions, events, log, denials, txManager, clock);
    }
}
