package server.auth;

import model.Validation;
import model.security.PasswordHasher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import server.persistence.ServerAccountRepository;
import server.persistence.ServerEventLog;
import server.persistence.ServerEventType;
import server.persistence.SessionRepository;

import java.util.Objects;
import java.util.Optional;

/**
 * Changes the password of the signed-in account and signs out its other sessions in the
 * same transaction. Passwords are taken as {@code char[]}, never logged, and only stored as
 * PBKDF2 hashes.
 */
public class PasswordChangeService {

    private static final Logger LOGGER = LoggerFactory.getLogger(PasswordChangeService.class);

    /** Shown when the current password given is wrong. */
    public static final String MSG_WRONG_CURRENT_PASSWORD = "The current password is not correct";

    private final ServerAccountRepository accounts;
    private final SessionRepository sessions;
    private final ServerEventLog events;
    private final PasswordHasher hasher;
    private final TransactionTemplate tx;

    public PasswordChangeService(ServerAccountRepository accounts, SessionRepository sessions,
                                 ServerEventLog events, PasswordHasher hasher,
                                 PlatformTransactionManager txManager) {
        this.accounts = Objects.requireNonNull(accounts, "accounts");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.events = Objects.requireNonNull(events, "events");
        this.hasher = Objects.requireNonNull(hasher, "hasher");
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * @param session the signed-in session; it stays signed in
     * @param current the current password; not modified
     * @param replacement the new password; not modified
     * @return how many other sessions were signed out
     * @throws IllegalArgumentException with a user-facing message if the current password is
     *         wrong or the new one is invalid; nothing is changed then
     */
    public int change(CurrentSession session, char[] current, char[] replacement) {
        String id = session.account().getId();
        Optional<String> stored = accounts.findPasswordHash(id);
        if (stored.isEmpty() || !hasher.verify(current, stored.get())) {
            LOGGER.info("Refused password change for {}: wrong current password", id);
            throw new IllegalArgumentException(MSG_WRONG_CURRENT_PASSWORD);
        }
        if (!Validation.isValidPassword(replacement)) {
            throw new IllegalArgumentException(Validation.MSG_INVALID_PASSWORD);
        }
        String newHash = hasher.hash(replacement);
        Integer revoked = tx.execute(status -> {
            if (!accounts.updatePasswordHash(id, newHash)) {
                throw new IllegalStateException("The account disappeared during the password change");
            }
            int count = sessions.deleteOthersForAccount(session.accountId(), session.sessionId());
            events.record(ServerEventType.PASSWORD_CHANGED, id, id,
                    count + (count == 1 ? " other session" : " other sessions") + " signed out");
            return count;
        });
        LOGGER.info("Changed the password of {}; signed out {} other sessions", id, revoked);
        return revoked == null ? 0 : revoked;
    }
}
