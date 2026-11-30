package server;

import org.springframework.beans.factory.annotation.Autowired;
import server.support.HermeticServerTest;
import server.support.InMemoryServerAccountRepository;
import server.support.InMemoryServerEventLog;
import server.support.InMemoryServerPurityReportRepository;
import server.support.InMemoryServerReportRepository;
import server.support.InMemorySessionRepository;
import server.support.InMemoryStorageConfiguration;

/**
 * The P4.2 report scenarios with in-memory storage (default build, no database).
 */
@HermeticServerTest
class ReportsApiTest extends ReportsApiScenarios {

    @Autowired
    InMemorySessionRepository memorySessions;
    @Autowired
    InMemoryServerAccountRepository memoryAccounts;
    @Autowired
    InMemoryStorageConfiguration.ResettableSecurityLogRepository memoryLog;
    @Autowired
    InMemoryServerEventLog memoryEvents;
    @Autowired
    InMemoryServerReportRepository memorySourceReports;
    @Autowired
    InMemoryServerPurityReportRepository memoryPurityReports;

    @Override
    protected void resetStorage() {
        memorySessions.clear();
        memoryAccounts.clear();
        memoryLog.clear();
        memoryEvents.clear();
        memorySourceReports.clear();
        memoryPurityReports.clear();
    }

    @Override
    protected int countSecurityEvents(String type) {
        return (int) memoryLog.findNewestFirst(100_000).stream().filter(e -> e.type().name().equals(type)).count();
    }

    @Override
    protected int countServerEvents(String type) {
        return (int) memoryEvents.all().stream().filter(e -> e.type().name().equals(type)).count();
    }
}
