package server.persistence;

import server.persistence.jdbc.JdbcAccountRepository;
import server.persistence.jdbc.JdbcSessionRepository;
import server.support.TestDatabase;

import java.time.Clock;

class JdbcServerAccountRepositoryIT extends ServerAccountRepositoryContract {

    @Override
    protected ServerAccountRepository createRepository() {
        TestDatabase.reset();
        return new JdbcAccountRepository(TestDatabase.runtimeJdbc(), TestDatabase.runtimeTransactions(), Clock.systemUTC());
    }

    @Override
    protected SessionRepository sessions() {
        return new JdbcSessionRepository(TestDatabase.runtimeJdbc());
    }
}
