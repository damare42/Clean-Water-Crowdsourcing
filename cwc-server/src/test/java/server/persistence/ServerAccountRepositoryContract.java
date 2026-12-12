package server.persistence;

import model.Account;
import model.AccountType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.OptionalInt;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The server's additions to the account repository: updates by stable id only ever reach
 * that account, never a newer one that has since taken over its username.
 */
abstract class ServerAccountRepositoryContract {

    protected ServerAccountRepository repository;

    protected abstract ServerAccountRepository createRepository();

    /** @return the sessions stored with the repository last created */
    protected abstract SessionRepository sessions();

    @BeforeEach
    void setUp() {
        repository = createRepository();
    }

    private static Account alice(String email) {
        return Account.create(AccountType.User, "alice", "Alice", "Smith", email);
    }

    @Test
    void updatesByIdNeverReachANewerAccountWithTheSameUsername() {
        repository.add(alice("old@example.org"), "hash-old");
        UUID old = repository.findUuid("alice").orElseThrow();
        assertTrue(repository.delete("alice"));
        repository.add(alice("new@example.org"), "hash-new");
        UUID current = repository.findUuid("ALICE").orElseThrow();
        assertNotEquals(old, current);

        assertFalse(repository.updatePasswordHash(old, "hash-evil"));
        assertFalse(repository.updateProfile(old, alice("evil@example.org")));
        assertTrue(repository.findPasswordHash(old).isEmpty());
        assertTrue(repository.findActive(old).isEmpty());
        assertEquals("hash-new", repository.findPasswordHash(current).orElseThrow());
        assertEquals("new@example.org", repository.findById("alice").orElseThrow().getEmail());

        assertTrue(repository.updatePasswordHash(current, "hash-2"));
        assertEquals("hash-2", repository.findPasswordHash("alice").orElseThrow());
        Account profile = Account.create(AccountType.Admin, "someone-else", "Alicia", "Jones", "a@example.org",
                "555", "1 Main St");
        assertTrue(repository.updateProfile(current, profile));
        Account stored = repository.findById("alice").orElseThrow();
        assertEquals("alice", stored.getId(), "the username is not changed");
        assertEquals(AccountType.User, stored.getType(), "the type is not changed");
        assertEquals("Alicia", stored.getFname());
        assertEquals("1 Main St", stored.getAddress());
        assertFalse(repository.updatePasswordHash(UUID.randomUUID(), "x"));
    }

    private UUID addUser(String username) {
        repository.add(Account.create(AccountType.User, username, "First", "Last", username + "@example.org"), "hash");
        return repository.findUuid(username).orElseThrow();
    }

    private void openSession(UUID account) {
        byte[] hash = new byte[32];
        new SecureRandom().nextBytes(hash);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        sessions().create(new StoredSession(UUID.randomUUID(), hash, account, ClientType.DESKTOP, now, now,
                now.plus(1, ChronoUnit.DAYS), null, ""));
    }

    @Test
    void accountsArePagedInByteWiseUsernameOrder() {
        for (String name : List.of("delta", "Alpha", "charlie", "Bravo", "echo")) {
            addUser(name);
        }
        assertTrue(repository.delete("charlie"));
        List<StoredAccount> first = repository.pageByUsername(null, 2);
        assertEquals(List.of("Alpha", "Bravo"), first.stream().map(a -> a.account().getId()).toList());
        List<StoredAccount> second = repository.pageByUsername(first.get(1).account().getIdKey(), 2);
        assertEquals(List.of("delta", "echo"), second.stream().map(a -> a.account().getId()).toList(),
                "deleted accounts are not listed");
        assertTrue(repository.pageByUsername("echo", 2).isEmpty());
    }

    @Test
    void banAndDeleteByIdEndTheSessionsOfExactlyThatAccount() {
        UUID alice = addUser("alice");
        UUID bob = addUser("bob");
        openSession(alice);
        openSession(alice);
        openSession(bob);

        assertEquals(OptionalInt.of(2), repository.setBanned(alice, true));
        assertTrue(repository.findActive(alice).orElseThrow().banned());
        assertEquals(0, sessions().countForAccount(alice));
        assertEquals(1, sessions().countForAccount(bob));
        assertEquals(OptionalInt.of(0), repository.setBanned(alice, false));
        assertFalse(repository.findActive(alice).orElseThrow().banned());

        assertEquals(OptionalInt.of(1), repository.delete(bob));
        assertTrue(repository.findActive(bob).isEmpty());
        assertEquals(0, sessions().countForAccount(bob));
        assertEquals(OptionalInt.empty(), repository.delete(bob), "deleted already");
        assertEquals(OptionalInt.empty(), repository.setBanned(bob, true), "a deleted account cannot be banned");
        assertEquals(OptionalInt.empty(), repository.setBanned(UUID.randomUUID(), true));

        UUID newBob = addUser("bob");
        assertEquals(OptionalInt.empty(), repository.delete(bob), "the old id never reaches the new account");
        assertTrue(repository.findActive(newBob).isPresent());
    }
}
