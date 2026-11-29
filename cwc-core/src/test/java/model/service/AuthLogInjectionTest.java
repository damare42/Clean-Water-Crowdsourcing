package model.service;

import model.AccountType;
import model.persistence.InMemoryAccountRepository;
import model.persistence.InMemorySecurityLogRepository;
import model.security.LockoutPolicy;
import model.security.PasswordHasher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import testutil.MutableClock;

import java.text.MessageFormat;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Ids typed at login go to the application log; control characters in them (e.g. a line
 * break) must not be able to forge or garble log lines.
 */
class AuthLogInjectionTest {

    private final Logger logger = Logger.getLogger(AuthService.class.getName());
    private final List<String> messages = new ArrayList<>();
    private final Handler capture = new Handler() {
        @Override
        public void publish(LogRecord record) {
            Object[] params = record.getParameters();
            messages.add(params == null ? record.getMessage() : MessageFormat.format(record.getMessage(), params));
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };
    private Level previous;
    private AuthService auth;

    @BeforeEach
    void setUp() {
        previous = logger.getLevel();
        logger.setLevel(Level.ALL);
        logger.addHandler(capture);
        auth = new AuthService(new InMemoryAccountRepository(), new PasswordHasher(PasswordHasher.MIN_ITERATIONS),
                new SecurityLog(new InMemorySecurityLogRepository(), new MutableClock(Instant.parse("2026-03-01T10:00:00Z"))),
                LockoutPolicy.DEFAULT);
    }

    @AfterEach
    void tearDown() {
        logger.removeHandler(capture);
        logger.setLevel(previous);
    }

    @Test
    void controlCharactersInAttemptedIdsAreNeutralizedInTheLog() {
        String forged = "alice\n2026-03-01 INFO model.service.AuthService Logged in admin\r\u001b[2J";
        for (int i = 0; i < 5; i++) {
            auth.authenticate(forged, "wrong123".toCharArray());
        }
        auth.authenticate(forged, "wrong123".toCharArray());
        assertTrue(messages.size() >= 6, messages::toString);
        for (String message : messages) {
            assertFalse(message.contains("\n") || message.contains("\r") || message.contains("\u001b"), message);
        }
        assertTrue(messages.stream().anyMatch(m -> m.startsWith("Failed login for alice 2026-03-01 info")), messages::toString);
        assertTrue(messages.stream().anyMatch(m -> m.startsWith("Locked id alice ")), messages::toString);
    }

    @Test
    void forLogCleansLikeTheSecurityLog() {
        assertEquals("a b", AuthService.forLog("a\tb"));
        assertEquals("", AuthService.forLog(null));
        assertEquals(200, AuthService.forLog("x".repeat(500)).length());
        assertFalse(auth.isIdAvailable(null));
        assertTrue(AccountType.selfRegistrable().contains(AccountType.User));
    }
}
