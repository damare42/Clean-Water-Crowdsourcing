package model.persistence;

import server.persistence.jdbc.JdbcSettingsRepository;
import server.support.TestDatabase;

/**
 * The core's settings contract against PostgreSQL.
 */
class PostgresSettingsRepositoryIT extends SettingsRepositoryContract {

    @Override
    protected SettingsRepository createRepository() {
        TestDatabase.reset();
        return new JdbcSettingsRepository(TestDatabase.runtimeJdbc());
    }
}
