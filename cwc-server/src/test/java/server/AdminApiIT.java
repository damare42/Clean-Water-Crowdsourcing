package server;

import model.AccountType;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import server.support.ApiClient;
import server.support.TestClockConfiguration;
import server.support.TestDatabase;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The P4.4 admin scenarios against PostgreSQL 16, plus what only the database shows: the
 * stored actor and subject ids and client address of admin actions, and two administrators
 * banning each other at the same moment.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "cwc.password-iterations=1000",
        "cwc.trusted-proxies=127.0.0.1,::1"})
@Import(TestClockConfiguration.class)
class AdminApiIT extends AdminApiScenarios {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", TestDatabase::url);
    }

    @Override
    protected void resetStorage() {
        TestDatabase.reset();
    }

    @Test
    void adminActionsAreStoredWithBothAccountIdsAndTheClientAddress() {
        ApiClient root = admin("root");
        UUID rootId = idOf(root);
        UUID bob = idOf(user("bob", AccountType.User));
        assertEquals(200, root.post(path(bob, "ban"), null).status());
        assertEquals(200, root.post(path(bob, "sessions/revoke"), null).status());
        assertEquals(204, root.send("DELETE", path(bob, ""), null).status());
        user("bob", AccountType.User);   // a new account takes the username over

        List<Map<String, Object>> rows = TestDatabase.jdbc().sql("""
                        select event_type, actor_id, actor_name, subject_id, subject_name, host(ip) as ip
                        from security_log
                        where event_type in ('ACCOUNT_BANNED', 'SESSION_REVOKED', 'ACCOUNT_DELETED') order by id""")
                .query().listOfRows();
        assertEquals(List.of("ACCOUNT_BANNED", "SESSION_REVOKED", "ACCOUNT_DELETED"),
                rows.stream().map(r -> r.get("event_type")).toList());
        for (Map<String, Object> row : rows) {
            assertEquals(rootId, row.get("actor_id"), row::toString);
            assertEquals("root", row.get("actor_name"));
            assertEquals(bob, row.get("subject_id"), "the exact account, not the new bob: " + row);
            assertEquals("bob", row.get("subject_name"));
            assertEquals(root.clientIp(), row.get("ip"));
        }
    }

    @Test
    void twoAdministratorsCannotBanEachOtherAtTheSameMoment() throws Exception {
        ApiClient root = admin("root");
        admin("anna");
        admin("bert");
        UUID anna = idOf("anna");
        UUID bert = idOf("bert");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 10; round++) {
                ApiClient a = login("anna");
                ApiClient b = login("bert");
                CyclicBarrier start = new CyclicBarrier(2);
                CompletableFuture<Integer> aBansB = CompletableFuture.supplyAsync(() -> {
                    await(start);
                    return a.post(path(bert, "ban"), null).status();
                }, pool);
                CompletableFuture<Integer> bBansA = CompletableFuture.supplyAsync(() -> {
                    await(start);
                    return b.post(path(anna, "ban"), null).status();
                }, pool);
                int first = aBansB.get();
                int second = bBansA.get();
                boolean annaBanned = accounts.findActive(anna).orElseThrow().banned();
                boolean bertBanned = accounts.findActive(bert).orElseThrow().banned();
                assertFalse(annaBanned && bertBanned, "round " + round + ": both banned (" + first + ", " + second + ")");
                assertTrue(annaBanned || bertBanned, "round " + round + ": one ban went through");
                assertEquals(1, (first == 200 ? 1 : 0) + (second == 200 ? 1 : 0), "round " + round + ": " + first
                        + ", " + second);
                assertEquals(200, root.post(path(annaBanned ? anna : bert, "unban"), null).status());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
