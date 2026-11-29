package server.config;

import model.security.PasswordHasher;
import model.service.AuthService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.transaction.PlatformTransactionManager;
import server.auth.PasswordChangeService;
import server.auth.SessionService;
import server.persistence.ServerAccountRepository;
import server.persistence.ServerEventLog;
import server.persistence.SessionRepository;
import server.web.ClientAddressResolver;
import server.web.RateLimiter;

import java.time.Clock;
import java.time.Duration;

/**
 * Sessions, password changes, request limits and the CSRF token store (§3.4 of the Phase 4
 * plan).
 */
@Configuration(proxyBeanMethods = false)
public class AuthConfiguration {

    /** Header the web client sends the CSRF token in. */
    public static final String CSRF_HEADER = "X-CSRF-TOKEN";

    @Bean
    SessionService sessionService(SessionRepository sessions, ServerAccountRepository accounts,
                                  CwcProperties properties, Clock clock) {
        return new SessionService(sessions, accounts, properties, clock);
    }

    @Bean
    PasswordChangeService passwordChangeService(AuthService auth, ServerAccountRepository accounts,
                                                SessionRepository sessions, ServerEventLog events,
                                                PasswordHasher hasher, PlatformTransactionManager txManager,
                                                Clock clock) {
        return new PasswordChangeService(auth, accounts, sessions, events, hasher, txManager, clock);
    }

    @Bean
    RateLimiter loginRateLimiter(CwcProperties properties, Clock clock, ServerEventLog events) {
        return new RateLimiter("login", properties.getRateLimits().getLoginPerMinute(), Duration.ofMinutes(1),
                clock, events);
    }

    @Bean
    RateLimiter registerRateLimiter(CwcProperties properties, Clock clock, ServerEventLog events) {
        return new RateLimiter("register", properties.getRateLimits().getRegisterPerHour(), Duration.ofHours(1),
                clock, events);
    }

    @Bean
    ClientAddressResolver clientAddressResolver(CwcProperties properties) {
        return new ClientAddressResolver(properties.getTrustedProxies());
    }

    /**
     * The CSRF token lives in an HttpOnly cookie (double-submit): the web client reads it
     * from {@code GET /api/v1/auth/csrf} and sends it back in {@value #CSRF_HEADER}.
     */
    @Bean
    CookieCsrfTokenRepository csrfTokenRepository(CwcProperties properties) {
        CwcProperties.Web web = properties.getWeb();
        CookieCsrfTokenRepository repository = new CookieCsrfTokenRepository();
        repository.setCookieName(web.csrfCookieName());
        repository.setHeaderName(CSRF_HEADER);
        repository.setCookiePath("/");
        repository.setCookieCustomizer(cookie -> cookie.httpOnly(true).secure(web.isSecureCookies())
                .sameSite("Strict").path("/"));
        return repository;
    }
}
