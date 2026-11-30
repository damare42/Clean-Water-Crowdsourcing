package model.persistence;

import server.persistence.jdbc.JdbcSourceReportRepository;
import server.support.TestDatabase;

/**
 * The core's water source report contract (numbering, concurrency) against PostgreSQL.
 */
class PostgresReportRepositoryIT extends ReportRepositoryContract {

    @Override
    protected ReportRepository createRepository() {
        TestDatabase.reset();
        return new JdbcSourceReportRepository(TestDatabase.jdbc(), TestDatabase.transactions());
    }
}
