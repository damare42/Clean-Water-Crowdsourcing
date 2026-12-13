package server;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import server.persistence.ServerBusyException;
import server.persistence.jdbc.JdbcImportStore;
import server.support.ApiClient;
import server.support.TestClockConfiguration;
import server.support.TestDatabase;

import java.sql.Connection;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    @Test
    void filingDuringAnImportIsRefusedQuicklyAsBusy() throws Exception {
        ApiClient manager = signedIn("manny", model.AccountType.Manager);
        try (Connection importing = TestDatabase.dataSource().getConnection()) {
            importing.setAutoCommit(false);
            // What import-sqlite holds for its whole transaction.
            new JdbcImportStore(JdbcClient.create(new SingleConnectionDataSource(importing, true))).lock();
            try {
                for (String[] filing : new String[][]{{"/api/v1/source-reports", source(33.75, -84.39)},
                        {"/api/v1/purity-reports", purity(33.75, -84.39, 10, 20)}}) {
                    long start = System.nanoTime();
                    ApiClient.Response busy = manager.post(filing[0], filing[1]);
                    Duration took = Duration.ofNanos(System.nanoTime() - start);
                    assertEquals(503, busy.status(), busy::toString);
                    assertTrue(took.compareTo(Duration.ofSeconds(10)) < 0, "took " + took);
                    assertEquals("5", busy.header("Retry-After").orElse(null), busy::toString);
                    assertTrue(busy.header("Content-Type").orElse("").startsWith("application/problem+json"),
                            busy::toString);
                    assertEquals(ServerBusyException.MSG_BUSY, busy.detail());
                }
            } finally {
                importing.rollback();
            }
        }
        assertEquals(0, TestDatabase.jdbc().sql("select count(*) from source_reports").query(Integer.class).single());
        assertEquals(201, manager.post("/api/v1/source-reports", source(33.75, -84.39)).status());
        assertEquals(201, manager.post("/api/v1/purity-reports", purity(33.75, -84.39, 10, 20)).status());
    }

    @Override
    protected int countServerEvents(String type) {
        return countSecurityEvents(type);
    }
}
