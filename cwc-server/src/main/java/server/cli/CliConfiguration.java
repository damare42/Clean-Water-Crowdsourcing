package server.cli;

import model.service.AuthService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import server.importer.ImportService;
import server.importer.ImportStore;
import server.persistence.ServerEventLog;

import java.time.Clock;

/**
 * Administration commands run from the command line (see {@code server.ServerApplication}).
 */
@Configuration(proxyBeanMethods = false)
public class CliConfiguration {

    @Bean
    CreateAdminCommand createAdminCommand(AuthService auth) {
        return new CreateAdminCommand(auth);
    }

    @Bean
    ImportService importService(ImportStore store, ServerEventLog log, PlatformTransactionManager transactions,
                                Clock clock) {
        return new ImportService(store, log, transactions, clock);
    }

    @Bean
    ImportSqliteCommand importSqliteCommand(ImportService imports, Clock clock) {
        return new ImportSqliteCommand(imports, clock);
    }
}
