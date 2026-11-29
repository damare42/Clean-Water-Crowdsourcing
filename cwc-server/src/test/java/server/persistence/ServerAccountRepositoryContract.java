package server.persistence;

import model.Account;
import model.AccountType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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
}
