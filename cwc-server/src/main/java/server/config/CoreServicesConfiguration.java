package server.config;

import model.persistence.SecurityLogRepository;
import model.security.LockoutPolicy;
import model.security.PasswordHasher;
import model.service.AccessControl;
import model.service.AccountService;
import model.service.AuthService;
import model.service.SecurityLog;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import server.persistence.ServerAccountRepository;

import java.time.Clock;

/**
 * The shared core services (cwc-core), wired to the server's repositories: the same
 * registration, login, lockout, permission and security-log rules as the desktop app.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CwcProperties.class)
public class CoreServicesConfiguration {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    PasswordHasher passwordHasher(CwcProperties properties) {
        return new PasswordHasher(properties.getPasswordIterations());
    }

    @Bean
    LockoutPolicy lockoutPolicy() {
        return LockoutPolicy.DEFAULT;
    }

    @Bean
    SecurityLog securityLog(SecurityLogRepository repository, Clock clock) {
        return new SecurityLog(repository, clock);
    }

    @Bean
    AccessControl accessControl(SecurityLog log) {
        return new AccessControl(log);
    }

    @Bean
    AuthService authService(ServerAccountRepository accounts, PasswordHasher hasher, SecurityLog log,
                            LockoutPolicy lockout) {
        return new AuthService(accounts, hasher, log, lockout);
    }

    @Bean
    AccountService accountService(ServerAccountRepository accounts, AccessControl access, SecurityLog log) {
        return new AccountService(accounts, access, log);
    }
}
