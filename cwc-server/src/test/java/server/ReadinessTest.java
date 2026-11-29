package server;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import server.support.ApiClient;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * With the database unreachable the server is alive but not ready, so a load balancer
 * stops sending it traffic. (No database is needed: the address points at a closed port.)
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:postgresql://127.0.0.1:9/nothing",
        "spring.datasource.hikari.initialization-fail-timeout=-1",
        "spring.datasource.hikari.connection-timeout=250",
        "spring.flyway.enabled=false",
        "cwc.password-iterations=1000"})
class ReadinessTest {

    @LocalServerPort
    int port;

    @Test
    void readinessIsDownWhileTheDatabaseIsUnreachable() {
        ApiClient client = ApiClient.desktop(port, "203.0.113.5");
        assertEquals(200, client.get("/actuator/health/liveness").status());
        ApiClient.Response ready = client.get("/actuator/health/readiness");
        assertEquals(503, ready.status(), ready::toString);
        assertEquals("{\"status\":\"DOWN\"}", ready.body());
    }
}
