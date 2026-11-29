package server;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import server.support.ApiClient;
import server.support.InMemoryStorageConfiguration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static server.support.ApiClient.json;

/**
 * On a detected cloud platform (here Kubernetes) Spring Boot would let Tomcat trust
 * X-Forwarded-For from any private address. The server switches that off: with no trusted
 * proxies configured, spoofed X-Forwarded-For headers are ignored and every request from one
 * connection address shares one limit.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.main.cloud-platform=kubernetes",
        "cwc.storage=memory",
        "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
        "cwc.password-iterations=1000",
        "management.endpoint.health.group.readiness.include=readinessState"})
@Import(InMemoryStorageConfiguration.class)
class CloudPlatformForwardedHeadersTest {

    @LocalServerPort
    int port;

    @Test
    void spoofedForwardedForDoesNotEscapeTheRateLimit() {
        for (int i = 1; i <= 10; i++) {
            ApiClient spoofer = ApiClient.desktop(port, "10.0." + i + ".1");
            assertEquals(401, spoofer.post("/api/v1/auth/login", json("username", "ghost" + i, "password", "Wrong999"))
                    .status());
        }
        ApiClient eleventh = ApiClient.desktop(port, "10.0.99.1");
        assertEquals(429, eleventh.post("/api/v1/auth/login", json("username", "ghost11", "password", "Wrong999"))
                .status());
    }
}
