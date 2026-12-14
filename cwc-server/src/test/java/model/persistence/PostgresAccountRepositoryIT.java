package model.persistence;

import server.persistence.jdbc.JdbcAccountRepository;
import server.support.TestDatabase;

import java.time.Clock;

/**
 * The core's account repository contract against PostgreSQL.
 */
class PostgresAccountRepositoryIT extends AccountRepositoryContract {

    @Override
    protected AccountRepository createRepository() {
        TestDatabase.reset();
        return new JdbcAccountRepository(TestDatabase.runtimeJdbc(), TestDatabase.runtimeTransactions(), Clock.systemUTC());
    }
}
