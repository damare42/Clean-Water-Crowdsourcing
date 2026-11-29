package server.persistence;

import model.persistence.AccountRepository;

import java.util.Optional;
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
}
