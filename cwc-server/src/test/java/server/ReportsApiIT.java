package server;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import server.support.ApiClient;
import server.support.TestClockConfiguration;
import server.support.TestDatabase;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The P4.2 report scenarios against PostgreSQL 16, plus a check that denials carry the
 * client address in the security log.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "cwc.password-iterations=1000",
        "cwc.trusted-proxies=127.0.0.1,::1"})
@Import(TestClockConfiguration.class)
class ReportsApiIT extends ReportsApiScenarios {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", TestDatabase::url);
    }

    @Override
    protected void resetStorage() {
        TestDatabase.reset();
    }

    @Override
    protected int countSecurityEvents(String type) {
        return TestDatabase.jdbc().sql("select count(*) from security_log where event_type = :type")
                .param("type", type).query(Integer.class).single();
    }

    @Test
    void permissionDenialsAreRecordedWithTheClientAddress() {
        ApiClient user = signedIn("user", model.AccountType.User);
        assertEquals(403, user.get("/api/v1/purity-reports").status());
        assertEquals(user.clientIp(), TestDatabase.jdbc().sql(
                        "select host(ip) from security_log where event_type = 'PERMISSION_DENIED' and actor_name = 'user'")
                .query(String.class).single());
        assertEquals("User lacks VIEW_PURITY_REPORTS", TestDatabase.jdbc().sql(
                        "select detail from security_log where event_type = 'PERMISSION_DENIED'")
                .query(String.class).single());
    }

    @Override
    protected int countServerEvents(String type) {
        return countSecurityEvents(type);
    }
}
