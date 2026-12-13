package model.persistence;

import server.persistence.jdbc.JdbcPurityReportRepository;
import server.support.TestDatabase;

/**
 * The core's water purity report contract (numbering, time range, concurrency) against PostgreSQL.
 */
class PostgresPurityReportRepositoryIT extends PurityReportRepositoryContract {

    @Override
    protected PurityReportRepository createRepository() {
        TestDatabase.reset();
        return new JdbcPurityReportRepository(TestDatabase.runtimeJdbc(), TestDatabase.runtimeTransactions());
    }
}
