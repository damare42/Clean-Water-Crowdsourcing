package server;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import server.support.TestDatabase;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the V1 schema itself guarantees, whatever the Java code does.
 */
class SchemaIT {

    private static final String HASH = "pbkdf2-sha256$1000$c2FsdHNhbHRzYWx0c2FsdA==$aGFzaGhhc2hoYXNoaGFzaA==";

    private final JdbcClient db = TestDatabase.jdbc();

    @BeforeEach
    void empty() {
        TestDatabase.reset();
    }

    private UUID account(String username) {
        return db.sql("""
                        insert into accounts (username, username_key, account_type, password_hash)
                        values (:u, lower(:u), 'User', :h) returning id""")
                .param("u", username).param("h", HASH).query(UUID.class).single();
    }

    @Test
    void securityLogIsAppendOnly() {
        db.sql("insert into security_log (event_type, subject_name) values ('LOGIN_FAILURE', 'alice')").update();
        DataAccessException update = assertThrows(DataAccessException.class,
                () -> db.sql("update security_log set detail = 'changed'").update());
        assertTrue(update.getMostSpecificCause().getMessage().contains("append-only"), update::getMessage);
        assertThrows(DataAccessException.class, () -> db.sql("delete from security_log").update());
        assertThrows(DataAccessException.class, () -> db.sql("truncate security_log").update());
        assertEquals(1, db.sql("select count(*) from security_log").query(Integer.class).single());

        // Only the retention job's transaction may delete.
        Integer deleted = TestDatabase.transactions().execute(status -> {
            db.sql("set local cwc.retention_job = 'on'").update();
            return db.sql("delete from security_log").update();
        });
        assertEquals(1, deleted);
        assertThrows(DataIntegrityViolationException.class,
                () -> db.sql("insert into security_log (event_type) values ('NOT_A_TYPE')").update());
    }

    @Test
    void usernamesAreUniqueAmongLiveAccountsOnly() {
        UUID first = account("Alice");
        assertThrows(DataIntegrityViolationException.class, () -> account("ALICE"));
        db.sql("""
                update accounts set deleted_at = now(), password_hash = null, first_name = '', last_name = '',
                                    email = '', phone = '', address = '' where id = :id""")
                .param("id", first).update();
        UUID second = account("alice");
        assertTrue(!first.equals(second));
        assertEquals(2, db.sql("select count(*) from accounts where username_key = 'alice'")
                .query(Integer.class).single(), "the deleted account keeps its id");
    }

    @Test
    void constraintsRejectInconsistentRows() {
        assertThrows(DataIntegrityViolationException.class, () -> db.sql("""
                insert into accounts (username, username_key, account_type, password_hash)
                values ('bob', 'bob', 'Root', :h)""").param("h", HASH).update());
        assertThrows(DataIntegrityViolationException.class, () -> db.sql("""
                insert into accounts (username, username_key, account_type, password_hash)
                values ('Bob', 'Bob', 'User', :h)""").param("h", HASH).update());
        assertThrows(DataIntegrityViolationException.class, () -> db.sql("""
                insert into accounts (username, username_key, account_type, password_hash)
                values ('bob', 'bob', 'User', null)""").update(), "only deleted accounts have no hash");
        UUID id = account("carol");
        assertThrows(DataIntegrityViolationException.class, () -> db.sql("""
                insert into sessions (token_hash, account_id, client, created_at, last_seen_at, expires_at)
                values ('\\x00'::bytea, :id, 'web', now(), now(), now() + interval '1 hour')""")
                .param("id", id).update(), "token hashes are 32 bytes");
        assertThrows(DataIntegrityViolationException.class, () -> db.sql("""
                insert into sessions (token_hash, account_id, client, created_at, last_seen_at, expires_at)
                values (sha256('x'), :id, 'phone', now(), now(), now() + interval '1 hour')""")
                .param("id", id).update());
    }
}
