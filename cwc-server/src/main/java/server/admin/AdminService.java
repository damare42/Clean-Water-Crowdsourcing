package server.admin;

import model.Permission;
import model.security.SecurityEventType;
import model.service.AccountService;
import model.service.PermissionDeniedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import server.auth.CurrentSession;
import server.persistence.LoggedEvent;
import server.persistence.Revocation;
import server.persistence.SecurityLogReader;
import server.persistence.ServerAccountRepository;
import server.persistence.ServerEventLog;
import server.persistence.ServerEventLog.Party;
import server.persistence.ServerEventType;
import server.persistence.SessionRepository;
import server.persistence.StoredAccount;
import server.reports.DenialThrottle;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiFunction;

/**
 * The administrators' API (P4.4): accounts, ban, unban, delete, "sign out everywhere", and
 * the security log. Everything needs {@link Permission#MANAGE_USERS}; denials are recorded
 * like those of the report endpoints ({@link DenialThrottle}).
 * <p>
 * Every action works on the account's stable id, never its username, and runs in one
 * transaction with its security log entry (actor and subject ids, client address): if the
 * entry cannot be written, nothing is changed. Administrators cannot act on themselves, so
 * the administrator acting always remains able to sign in; actions are serialized
 * ({@link ServerAccountRepository#lockAdministration}) and the actor is re-read inside the
 * transaction, so two administrators cannot ban or delete each other at the same moment.
 */
public class AdminService {

    private static final Logger LOGGER = LoggerFactory.getLogger(AdminService.class);

    /** The most rows one page may hold. */
    public static final int MAX_PAGE = 200;

    /** Shown when an administrator tries to sign out their own account everywhere. */
    public static final String MSG_CANNOT_REVOKE_SELF =
            "You cannot sign out your own account everywhere; use Log out instead";
    /** Shown when the account to ban is banned already. */
    public static final String MSG_ALREADY_BANNED = "This account is already banned";
    /** Shown when the account to unban is not banned. */
    public static final String MSG_NOT_BANNED = "This account is not banned";

    /**
     * One page of accounts in username order.
     *
     * @param items     the accounts
     * @param nextAfter pass as {@code after} for the next page; null on the last page
     */
    public record AccountPage(List<StoredAccount> items, String nextAfter) {
        public AccountPage {
            items = List.copyOf(items);
        }
    }

    /**
     * One page of the security log, newest first.
     *
     * @param items      the events
     * @param nextBefore pass as {@code before} for the next (older) page; null on the last page
     */
    public record LogPage(List<LoggedEvent> items, Long nextBefore) {
        public LogPage {
            items = List.copyOf(items);
        }
    }

    private final ServerAccountRepository accounts;
    private final SessionRepository sessions;
    private final ServerEventLog events;
    private final SecurityLogReader log;
    private final DenialThrottle access;
    private final TransactionTemplate tx;
    private final Clock clock;

    public AdminService(ServerAccountRepository accounts, SessionRepository sessions, ServerEventLog events,
                        SecurityLogReader log, DenialThrottle access, PlatformTransactionManager txManager,
                        Clock clock) {
        this.accounts = Objects.requireNonNull(accounts, "accounts");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.events = Objects.requireNonNull(events, "events");
        this.log = Objects.requireNonNull(log, "log");
        this.access = Objects.requireNonNull(access, "access");
        this.tx = new TransactionTemplate(Objects.requireNonNull(txManager, "txManager"));
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Checks that the session may administer, before anything about the request is looked
     * at: a request's parameters are only checked (400, 404) for administrators, and every
     * other account gets 403, recorded like the other denials.
     *
     * @throws PermissionDeniedException without {@link Permission#MANAGE_USERS}
     */
    public void requireAdministrator(CurrentSession viewer) {
        access.require(viewer, Permission.MANAGE_USERS);
    }

    /**
     * @param after the {@code nextAfter} of the previous page, or null for the first
     * @param limit 1 to {@link #MAX_PAGE}
     * @throws PermissionDeniedException without {@link Permission#MANAGE_USERS}
     */
    public AccountPage accounts(CurrentSession viewer, String after, int limit) {
        access.require(viewer, Permission.MANAGE_USERS);
        checkLimit(limit);
        List<StoredAccount> fetched = accounts.pageByUsername(after == null ? null : model.Validation.idKey(after),
                limit + 1);
        if (fetched.size() <= limit) {
            return new AccountPage(fetched, null);
        }
        List<StoredAccount> items = fetched.subList(0, limit);
        return new AccountPage(items, items.get(limit - 1).account().getIdKey());
    }

    /**
     * Bans an account and ends its sessions.
     *
     * @return the banned account
     * @throws AdminRefusal NOT_FOUND, or CONFLICT for oneself or an account already banned
     */
    public StoredAccount ban(CurrentSession actor, UUID target) {
        return act(actor, target, AccountService.MSG_CANNOT_BAN_SELF, (me, account) -> {
            if (account.banned()) {
                throw new AdminRefusal(AdminRefusal.Kind.CONFLICT, MSG_ALREADY_BANNED);
            }
            int ended = accounts.setBanned(account.id(), true).orElseThrow(AdminService::notFound);
            events.record(SecurityEventType.ACCOUNT_BANNED, me, party(account), signedOut(ended));
            LOGGER.info("{} banned account {}; {} sessions ended", me.id(), account.id(), ended);
            return new StoredAccount(account.id(), account.account(), true);
        });
    }

    /**
     * Lifts a ban.
     *
     * @return the account, no longer banned
     * @throws AdminRefusal NOT_FOUND, or CONFLICT for oneself or an account that is not banned
     */
    public StoredAccount unban(CurrentSession actor, UUID target) {
        return act(actor, target, AccountService.MSG_CANNOT_UNBAN_SELF, (me, account) -> {
            if (!account.banned()) {
                throw new AdminRefusal(AdminRefusal.Kind.CONFLICT, MSG_NOT_BANNED);
            }
            accounts.setBanned(account.id(), false).orElseThrow(AdminService::notFound);
            events.record(SecurityEventType.ACCOUNT_UNBANNED, me, party(account), "");
            LOGGER.info("{} unbanned account {}", me.id(), account.id());
            return new StoredAccount(account.id(), account.account(), false);
        });
    }

    /**
     * Deletes an account (soft delete: its reports keep their link) and ends its sessions.
     *
     * @throws AdminRefusal NOT_FOUND, or CONFLICT for oneself
     */
    public void delete(CurrentSession actor, UUID target) {
        act(actor, target, AccountService.MSG_CANNOT_DELETE_SELF, (me, account) -> {
            int ended = accounts.delete(account.id()).orElseThrow(AdminService::notFound);
            events.record(SecurityEventType.ACCOUNT_DELETED, me, party(account),
                    account.account().getType().name() + "; " + signedOut(ended));
            LOGGER.info("{} deleted account {}; {} sessions ended", me.id(), account.id(), ended);
            return Boolean.TRUE;
        });
    }

    /**
     * "Sign out everywhere": ends all sessions of an account. Their next request is told
     * why (reason {@code signed_out}).
     *
     * @return how many sessions were ended
     * @throws AdminRefusal NOT_FOUND, or CONFLICT for oneself
     */
    public int revokeSessions(CurrentSession actor, UUID target) {
        return act(actor, target, MSG_CANNOT_REVOKE_SELF, (me, account) -> {
            int ended = sessions.revokeAllForAccount(account.id(), Revocation.SIGNED_OUT, clock.instant());
            events.record(ServerEventType.SESSION_REVOKED, me, party(account), signedOut(ended));
            LOGGER.info("{} signed out account {} everywhere; {} sessions ended", me.id(), account.id(), ended);
            return ended;
        });
    }

    /**
     * @param before the {@code nextBefore} of the previous page, or {@link Long#MAX_VALUE} for the newest
     * @param limit 1 to {@link #MAX_PAGE}
     * @throws PermissionDeniedException without {@link Permission#MANAGE_USERS}
     */
    public LogPage securityLog(CurrentSession viewer, long before, int limit) {
        access.require(viewer, Permission.MANAGE_USERS);
        checkLimit(limit);
        List<LoggedEvent> fetched = log.newestFirst(before, limit + 1);
        if (fetched.size() <= limit) {
            return new LogPage(fetched, null);
        }
        List<LoggedEvent> items = fetched.subList(0, limit);
        return new LogPage(items, items.get(limit - 1).id());
    }

    private <T> T act(CurrentSession actor, UUID target, String selfMessage,
                      BiFunction<Party, StoredAccount, T> action) {
        access.require(actor, Permission.MANAGE_USERS);
        if (actor.accountId().equals(target)) {
            throw new AdminRefusal(AdminRefusal.Kind.CONFLICT, selfMessage);
        }
        return tx.execute(status -> {
            accounts.lockAdministration();
            // Re-read inside the lock: another administrator may have banned or deleted this one.
            StoredAccount me = accounts.findActive(actor.accountId())
                    .filter(a -> !a.banned() && a.account().hasPermission(Permission.MANAGE_USERS))
                    .orElseThrow(() -> new PermissionDeniedException(Permission.MANAGE_USERS,
                            actor.account().getType()));
            StoredAccount account = accounts.findActive(target).orElseThrow(AdminService::notFound);
            return action.apply(party(me), account);
        });
    }

    private static Party party(StoredAccount account) {
        return new Party(account.id(), account.account().getId());
    }

    private static String signedOut(int sessions) {
        return sessions + (sessions == 1 ? " session" : " sessions") + " signed out";
    }

    private static AdminRefusal notFound() {
        return new AdminRefusal(AdminRefusal.Kind.NOT_FOUND, AccountService.MSG_NO_SUCH_ACCOUNT);
    }

    private static void checkLimit(int limit) {
        if (limit < 1 || limit > MAX_PAGE) {
            throw new IllegalArgumentException("limit must be a whole number from 1 to " + MAX_PAGE);
        }
    }
}
