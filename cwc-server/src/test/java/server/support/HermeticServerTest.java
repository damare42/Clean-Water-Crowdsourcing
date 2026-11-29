package server.support;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The whole server on a random port with in-memory storage instead of PostgreSQL, a
 * {@link SettableClock}, fast password hashing, and 127.0.0.1 as a trusted proxy (so a
 * test can pick its client address with X-Forwarded-For).
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "cwc.storage=memory",
        "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
        "cwc.password-iterations=1000",
        "cwc.trusted-proxies=127.0.0.1,::1",
        "springdoc.api-docs.enabled=true",
        // No database, so no "db" health contributor.
        "management.endpoint.health.group.readiness.include=readinessState"})
@Import(InMemoryStorageConfiguration.class)
public @interface HermeticServerTest {
}
