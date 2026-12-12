package server.persistence;

import model.persistence.AccountRepository;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;

/**
 * The core {@link AccountRepository} plus what the server needs on top: stable account ids,
 * and session revocation tied to bans and deletes.
 * <p>
 * Implementations must, in the same transaction as the change:
 * <ul>
 *     <li>delete the account's sessions when {@link #setBanned} bans it;</li>
 *     <li>delete the account's sessions when {@link #delete} deletes it.</li>
 * </ul>
 * The variants by stable id ({@link #setBanned(UUID, boolean)}, {@link #delete(UUID)}) do
 * the same with the same statements, for the admin API (P4.4), and report how many sessions
 * they ended.
 * {@link #delete} is a soft delete: the account keeps its id (so reports keep their link),
 * its personal fields and password hash are cleared, and its username becomes free again.
 * Every other method only sees accounts that are not deleted.
 */
public interface ServerAccountRepository extends AccountRepository {

    /**
     * @param id the username, in any case
     * @return the stable id of the (not deleted) account with this username
     */
    Optional<UUID> findUuid(String id);

    /**
     * @param id a stable account id
     * @return the account, if it exists and is not deleted (banned accounts are returned)
     */
    Optional<StoredAccount> findActive(UUID id);

    /**
     * @param id a stable account id
     * @return the password hash of the (not deleted) account
     */
    Optional<String> findPasswordHash(UUID id);

    /**
     * Replaces the password hash of exactly this account: never of a newer account that
     * has since taken over its username.
     *
     * @return true if the (not deleted) account was updated
     */
    boolean updatePasswordHash(UUID id, String passwordHash);

    /**
     * Overwrites the profile fields of exactly this account with those of {@code profile}
     * (its username and type are ignored).
     *
     * @return true if the (not deleted) account was updated
     */
    boolean updateProfile(UUID id, model.Account profile);

    /**
     * One page of the (not deleted) accounts in username order (byte-wise order of the
     * lower-case username, like {@link #findAllSummaries}).
     *
     * @param afterKey only accounts whose username key ({@link model.Validation#idKey}) comes
     *                 after this one; null for the first page
     * @param limit at most this many accounts
     * @return the accounts, banned ones included
     */
    List<StoredAccount> pageByUsername(String afterKey, int limit);

    /**
     * Bans or unbans exactly this account. A ban ends its sessions (keeping their token hashes
     * with the reason "banned") in the same statement; lifting a ban forgets those reasons.
     *
     * @return how many sessions were ended, or empty if there is no such (not deleted) account
     */
    OptionalInt setBanned(UUID id, boolean banned);

    /**
     * Soft-deletes exactly this account and ends its sessions in the same statement (keeping
     * their token hashes with the reason "deleted").
     *
     * @return how many sessions were ended, or empty if there is no such (not deleted) account
     */
    OptionalInt delete(UUID id);

    /**
     * Serializes administrator actions until the current transaction ends, so that two
     * administrators can never ban or delete each other at the same moment (which could leave
     * no administrator who can sign in). Must be called inside a transaction.
     */
    void lockAdministration();
}
