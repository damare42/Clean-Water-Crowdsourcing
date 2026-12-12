package model.client;

import model.Account;
import model.AccountSummary;

import java.util.List;
import java.util.Objects;

/**
 * The administrator's account management: the account list, ban, unban, delete and (on a
 * server) "sign out everywhere". Accounts are named by their username, as in the list.
 * Administrators cannot act on their own account. Slow on a server: call off the UI thread.
 * <p>
 * Every method throws {@link model.service.PermissionDeniedException} if the actor may not
 * manage users, {@link IllegalArgumentException} with a message for the user if the action
 * is refused (the actor's own account, no such account, already banned ...) and
 * {@link model.persistence.DataAccessException} if the storage or server fails.
 */
public interface AdminClient {

    /**
     * One page of the account list, in username order.
     *
     * @param items     the accounts
     * @param nextAfter pass this to {@link #accounts} for the next page; null if this is the last
     */
    record AccountPage(List<AccountSummary> items, String nextAfter) {
        public AccountPage {
            items = List.copyOf(Objects.requireNonNull(items, "items"));
        }
    }

    /**
     * @param viewer the signed-in administrator
     * @param after  null for the first page, otherwise the previous page's {@code nextAfter}
     * @return the page
     */
    AccountPage accounts(Account viewer, String after);

    /**
     * Bans an account (its sessions end at once) or lifts its ban.
     *
     * @return the account as it is now
     */
    AccountSummary setBanned(Account actor, String id, boolean banned);

    /**
     * Deletes an account; its reports are kept.
     */
    void delete(Account actor, String id);

    /**
     * @return true if {@link #signOutEverywhere} is available (on a server)
     */
    boolean canSignOutEverywhere();

    /**
     * Ends all sessions of an account.
     *
     * @return how many sessions were ended
     * @throws UnsupportedOperationException if {@link #canSignOutEverywhere()} is false
     */
    int signOutEverywhere(Account actor, String id);
}
