package server;

import org.springframework.beans.factory.annotation.Autowired;
import server.auth.SessionTokens;
import server.persistence.StoredSession;
import server.support.HermeticServerTest;
import server.support.InMemoryServerAccountRepository;
import server.support.InMemoryServerEventLog;
import server.support.InMemorySessionRepository;
import server.support.InMemoryStorageConfiguration;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * The P4.1 acceptance scenarios with in-memory storage (default build, no database).
 */
@HermeticServerTest
class AuthApiTest extends AuthApiScenarios {

    @Autowired
    InMemorySessionRepository memorySessions;
    @Autowired
    InMemoryServerAccountRepository memoryAccounts;
    @Autowired
    InMemoryStorageConfiguration.ResettableSecurityLogRepository memoryLog;
    @Autowired
    InMemoryServerEventLog memoryEvents;

    @Override
    protected void resetStorage() {
        memorySessions.clear();
        memoryAccounts.clear();
        memoryLog.clear();
        memoryEvents.clear();
    }

    @Override
    protected int countServerEvents(String type) {
        return (int) memoryEvents.all().stream().filter(e -> e.type().name().equals(type)).count();
    }

    @Override
    protected boolean failStorage(boolean failing) {
        memorySessions.setFailing(failing);
        return true;
    }

    @Override
    protected void assertRawTokenNotStored(String token) {
        byte[] raw = token.getBytes(StandardCharsets.US_ASCII);
        for (StoredSession s : memorySessions.all()) {
            assertFalse(Arrays.equals(raw, s.tokenHash()));
        }
        assertArrayEquals(SessionTokens.hash(token),
                memorySessions.all().get(memorySessions.all().size() - 1).tokenHash());
    }
}
