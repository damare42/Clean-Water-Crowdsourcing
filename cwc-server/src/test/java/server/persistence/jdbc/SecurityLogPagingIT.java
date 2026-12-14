package server.persistence.jdbc;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import server.persistence.LoggedEvent;
import server.persistence.ServerEventLog;
import server.persistence.ServerEventType;
import server.support.TestDatabase;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Paging the security log with {@code before} while several writers append, in transactions
 * that hold their new row uncommitted for a while: every walk from the newest page down is
 * strictly descending and has exactly the rows that exist below its first id, with no
 * duplicates and no gaps.
 */
class SecurityLogPagingIT {

    private static final int WRITERS = 6;
    private static final int PAGE = 7;

    private JdbcClient db;
    private TransactionTemplate tx;
    private JdbcSecurityLogRepository log;

    @BeforeEach
    void setUp() {
        TestDatabase.reset();
        db = TestDatabase.runtimeJdbc();
        tx = TestDatabase.runtimeTransactions();
        log = new JdbcSecurityLogRepository(db, tx, Clock.systemUTC());
    }

    @Test
    void pagesHaveNoDuplicatesOrGapsWhileEventsAreWritten() throws Exception {
        AtomicBoolean writing = new AtomicBoolean(true);
        ExecutorService pool = Executors.newFixedThreadPool(WRITERS + 1);
        try {
            List<Future<?>> writers = new ArrayList<>();
            for (int w = 0; w < WRITERS; w++) {
                String name = "writer" + w;
                writers.add(pool.submit(() -> {
                    while (writing.get()) {
                        tx.executeWithoutResult(status -> {
                            log.record(ServerEventType.RATE_LIMITED, name, name, "first");
                            pause();
                            if (ThreadLocalRandom.current().nextBoolean()) {
                                log.record(ServerEventType.SESSION_REVOKED,
                                        new ServerEventLog.Party(null, name), new ServerEventLog.Party(null, name),
                                        "second");
                            }
                        });
                    }
                    return null;
                }));
            }
            Future<List<List<Long>>> reader = pool.submit(() -> {
                List<List<Long>> walks = new ArrayList<>();
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
                while (System.nanoTime() < until) {
                    walks.add(walk());
                }
                return walks;
            });

            List<List<Long>> walks = reader.get(60, TimeUnit.SECONDS);
            writing.set(false);
            for (Future<?> writer : writers) {
                writer.get(30, TimeUnit.SECONDS);
            }

            int checked = 0;
            for (List<Long> walk : walks) {
                if (walk.isEmpty()) {
                    continue;
                }
                for (int i = 1; i < walk.size(); i++) {
                    assertTrue(walk.get(i) < walk.get(i - 1), "strictly descending: " + walk);
                }
                long top = walk.get(0);
                List<Long> expected = db.sql("select id from security_log where id <= :top order by id desc")
                        .param("top", top).query(Long.class).list();
                assertEquals(expected, walk, "the walk from " + top + " has every row below it, once");
                checked++;
            }
            assertTrue(checked >= 5, "enough walks ran during the writes: " + checked);
            assertTrue(new TreeSet<>(db.sql("select event_type from security_log").query(String.class).list())
                    .containsAll(List.of("RATE_LIMITED", "SESSION_REVOKED")));
        } finally {
            writing.set(false);
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
        }
    }

    /** From the newest page down to the oldest, as the admin page's "Load older" does. */
    private List<Long> walk() {
        List<Long> ids = new ArrayList<>();
        long before = Long.MAX_VALUE;
        while (true) {
            List<LoggedEvent> page = log.newestFirst(before, PAGE);
            for (LoggedEvent event : page) {
                ids.add(event.id());
            }
            if (page.size() < PAGE) {
                return ids;
            }
            before = page.get(page.size() - 1).id();
            pause();
        }
    }

    private static void pause() {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextInt(3));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
