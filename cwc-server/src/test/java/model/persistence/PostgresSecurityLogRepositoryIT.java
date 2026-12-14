package model.persistence;

import server.persistence.jdbc.JdbcSecurityLogRepository;
import server.support.TestDatabase;

import java.time.Clock;

/**
 * The core's security log contract against PostgreSQL (failed logins counted from
 * login_failures).
 */
class PostgresSecurityLogRepositoryIT extends SecurityLogRepositoryContract {

    @Override
    protected SecurityLogRepository createRepository() {
        TestDatabase.reset();
        return new JdbcSecurityLogRepository(TestDatabase.runtimeJdbc(), TestDatabase.runtimeTransactions(), Clock.systemUTC());
    }
}
