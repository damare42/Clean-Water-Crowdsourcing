package server.auth;

import model.Validation;
import model.security.PasswordHasher;
import model.service.AuthService;
import model.service.LoginResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import server.persistence.Revocation;
import server.persistence.ServerAccountRepository;
import server.persistence.ServerEventLog;
import server.persistence.ServerEventType;
import server.persistence.SessionRepository;

import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Changes the password of the signed-in account and signs out its other sessions in the
 * same transaction. Passwords are taken as {@code char[]}, never logged, and only stored as
 * PBKDF2 hashes.
 * <p>
 * The current password is checked like a login ({@link AuthService#verifyPassword}): a wrong
 * one counts towards the account's lockout and is recorded in the security log, and a locked
 * account cannot change its password either; a correct one is not recorded as a new login.
 * The change is made by the session's account id, never by username.
 */
public class PasswordChangeService {

    private static final Logger LOGGER = LoggerFactory.getLogger(PasswordChangeService.class);

    /** Shown when the current password given is wrong. */
    public static final String MSG_WRONG_CURRENT_PASSWORD = "The current password is not correct";

    private final AuthService auth;
    private final ServerAccountRepository accounts;
    private final SessionRepository sessions;
    private final ServerEventLog events;
    private final PasswordHasher hasher;
    private final TransactionTemplate tx;
    private final Clock clock;

    public PasswordChangeService(AuthService auth, ServerAccountRepository accounts, SessionRepository sessions,
                                 ServerEventLog events, PasswordHasher hasher,
                                 PlatformTransactionManager txManager, Clock clock) {
        this.auth = Objects.requireNonNull(auth, "auth");
        this.accounts = Objects.requireNonNull(accounts, "accounts");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.events = Objects.requireNonNull(events, "events");
        this.hasher = Objects.requireNonNull(hasher, "hasher");
        this.tx = new TransactionTemplate(txManager);
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * @param session the signed-in session; it stays signed in
     * @param current the current password; not modified
     * @param replacement the new password; not modified
     * @return how many other sessions were signed out
     * @throws IllegalArgumentException with a user-facing message if the current password is
     *         wrong (or the account locked) or the new one is invalid; nothing is changed then
     */
    public int change(CurrentSession session, char[] current, char[] replacement) {
        String id = session.account().getId();
        UUID accountId = session.accountId();
        LoginResult check = auth.verifyPassword(id, current);
        Optional<UUID> checked = check.getAccount().flatMap(a -> accounts.findUuid(a.getId()));
        if (!check.isSuccess() || !checked.equals(Optional.of(accountId))) {
            LOGGER.info("Refused password change for account {}: {}", accountId, check.getStatus());
            throw new IllegalArgumentException(check.getStatus() == LoginResult.Status.LOCKED
                    ? check.message(clock.instant()) : MSG_WRONG_CURRENT_PASSWORD);
        }
        if (!Validation.isValidPassword(replacement)) {
            throw new IllegalArgumentException(Validation.MSG_INVALID_PASSWORD);
        }
        String newHash = hasher.hash(replacement);
        Integer revoked = tx.execute(status -> {
            if (!accounts.updatePasswordHash(accountId, newHash)) {
                throw new IllegalStateException("The account disappeared during the password change");
            }
            int count = sessions.revokeOthersForAccount(accountId, session.sessionId(),
                    Revocation.PASSWORD_CHANGED, clock.instant());
            events.record(ServerEventType.PASSWORD_CHANGED, id, id,
                    count + (count == 1 ? " other session" : " other sessions") + " signed out");
            return count;
        });
        LOGGER.info("Changed the password of account {}; signed out {} other sessions", accountId, revoked);
        return revoked == null ? 0 : revoked;
    }
}
