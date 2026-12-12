package server.support;

import model.Account;
import model.AccountSummary;
import model.AccountType;
import model.Validation;
import model.persistence.InMemoryAccountRepository;
import server.persistence.Revocation;
import server.persistence.ServerAccountRepository;
import server.persistence.StoredAccount;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The core's in-memory account repository plus stable ids and session revocation on ban
 * and delete, for hermetic tests. Thread-safe.
 */
public final class InMemoryServerAccountRepository implements ServerAccountRepository {

    private final InMemorySessionRepository sessions;
    private InMemoryAccountRepository delegate = new InMemoryAccountRepository();
    private final Map<String, UUID> ids = new HashMap<>();

    public InMemoryServerAccountRepository(InMemorySessionRepository sessions) {
        this.sessions = sessions;
    }

    public synchronized void clear() {
        delegate = new InMemoryAccountRepository();
        ids.clear();
    }

    @Override
    public synchronized void add(Account account, String passwordHash) {
        delegate.add(account, passwordHash);
        ids.put(account.getIdKey(), UUID.randomUUID());
    }

    @Override
    public synchronized Optional<Account> findById(String id) {
        return delegate.findById(id);
    }

    @Override
    public synchronized boolean existsById(String id) {
        return delegate.existsById(id);
    }

    @Override
    public synchronized Optional<String> findPasswordHash(String id) {
        return delegate.findPasswordHash(id);
    }

    @Override
    public synchronized boolean updateProfile(Account account) {
        return delegate.updateProfile(account);
    }

    @Override
    public synchronized boolean updatePasswordHash(String id, String passwordHash) {
        return delegate.updatePasswordHash(id, passwordHash);
    }

    @Override
    public synchronized boolean addFirstOfType(Account account, String passwordHash) {
        if (delegate.existsByType(account.getType())) {
            return false;
        }
        add(account, passwordHash);
        return true;
    }

    @Override
    public synchronized boolean existsByType(AccountType type) {
        return delegate.existsByType(type);
    }

    @Override
    public synchronized boolean isBanned(String id) {
        return delegate.isBanned(id);
    }

    @Override
    public synchronized boolean setBanned(String id, boolean banned) {
        boolean changed = delegate.setBanned(id, banned);
        UUID uuid = ids.get(Validation.idKey(id));
        if (changed && banned) {
            sessions.revokeAllForAccount(uuid, Revocation.BANNED, java.time.Instant.now());
        } else if (changed) {
            sessions.clearRevocations(uuid, Revocation.BANNED);
        }
        return changed;
    }

    @Override
    public synchronized boolean delete(String id) {
        UUID uuid = id == null ? null : ids.get(Validation.idKey(id));
        boolean deleted = delegate.delete(id);
        if (deleted) {
            ids.remove(Validation.idKey(id));
            sessions.revokeAllForAccount(uuid, Revocation.DELETED, java.time.Instant.now());
        }
        return deleted;
    }

    @Override
    public synchronized List<AccountSummary> findAllSummaries() {
        return delegate.findAllSummaries();
    }

    @Override
    public synchronized Optional<UUID> findUuid(String id) {
        return id == null ? Optional.empty() : Optional.ofNullable(ids.get(Validation.idKey(id)));
    }

    @Override
    public synchronized Optional<String> findPasswordHash(UUID id) {
        return keyOf(id).flatMap(delegate::findPasswordHash);
    }

    @Override
    public synchronized boolean updatePasswordHash(UUID id, String passwordHash) {
        return keyOf(id).map(key -> delegate.updatePasswordHash(key, passwordHash)).orElse(false);
    }

    @Override
    public synchronized boolean updateProfile(UUID id, Account profile) {
        return keyOf(id).flatMap(delegate::findById)
                .map(stored -> delegate.updateProfile(Account.create(stored.getType(), stored.getId(),
                        profile.getFname(), profile.getLname(), profile.getEmail(), profile.getPhone(),
                        profile.getAddress())))
                .orElse(false);
    }

    private Optional<String> keyOf(UUID id) {
        return ids.entrySet().stream().filter(e -> e.getValue().equals(id)).map(Map.Entry::getKey).findFirst();
    }

    @Override
    public synchronized Optional<StoredAccount> findActive(UUID id) {
        return ids.entrySet().stream().filter(e -> e.getValue().equals(id)).findFirst()
                .flatMap(e -> delegate.findById(e.getKey())
                        .map(a -> new StoredAccount(id, a, delegate.isBanned(e.getKey()))));
    }

    @Override
    public synchronized List<StoredAccount> pageByUsername(String afterKey, int limit) {
        return ids.entrySet().stream()
                .filter(e -> afterKey == null || e.getKey().compareTo(afterKey) > 0)
                .sorted(Map.Entry.comparingByKey())
                .limit(limit)
                .map(e -> findActive(e.getValue()).orElseThrow())
                .toList();
    }

    @Override
    public synchronized java.util.OptionalInt setBanned(UUID id, boolean banned) {
        Optional<String> key = keyOf(id);
        if (key.isEmpty() || !delegate.setBanned(key.get(), banned)) {
            return java.util.OptionalInt.empty();
        }
        if (banned) {
            return java.util.OptionalInt.of(sessions.revokeAllForAccount(id, Revocation.BANNED, java.time.Instant.now()));
        }
        sessions.clearRevocations(id, Revocation.BANNED);
        return java.util.OptionalInt.of(0);
    }

    @Override
    public synchronized java.util.OptionalInt delete(UUID id) {
        Optional<String> key = keyOf(id);
        if (key.isEmpty() || !delegate.delete(key.get())) {
            return java.util.OptionalInt.empty();
        }
        ids.remove(key.get());
        return java.util.OptionalInt.of(sessions.revokeAllForAccount(id, Revocation.DELETED, java.time.Instant.now()));
    }

    @Override
    public void lockAdministration() {
        // Hermetic tests run administrator actions one at a time.
    }
}
