package model.persistence;

import org.junit.jupiter.api.Test;
import server.persistence.jdbc.JdbcSourceReportRepository;
import server.support.TestDatabase;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The core's water source report contract (numbering, concurrency) against PostgreSQL.
 */
class PostgresReportRepositoryIT extends ReportRepositoryContract {

    @Override
    protected ReportRepository createRepository() {
        TestDatabase.reset();
        return new JdbcSourceReportRepository(TestDatabase.jdbc(), TestDatabase.transactions());
    }

    @Test
    void filingInsideALongerTransactionLeavesItsLockTimeoutAsItWas() {
        String after = TestDatabase.transactions().execute(status -> {
            TestDatabase.jdbc().sql("select set_config('lock_timeout', '7s', true)").query(String.class).single();
            repository.add(draft("alice"));
            return TestDatabase.jdbc().sql("select current_setting('lock_timeout')").query(String.class).single();
        });
        assertEquals("7s", after);
    }
}
