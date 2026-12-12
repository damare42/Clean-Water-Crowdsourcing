package server.persistence.jdbc;

import model.Account;
import model.AccountSummary;
import model.AccountType;
import model.Validation;
import model.persistence.DataAccessException;
import model.persistence.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import server.persistence.ServerAccountRepository;
import server.persistence.StoredAccount;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;

/**
 * Accounts in PostgreSQL ({@code accounts}). Usernames are looked up by their key
 * ({@link Validation#idKey}); deleted accounts are invisible to every method. Banning and
 * deleting an account delete its sessions in the same statement.
 */
public final class JdbcAccountRepository implements ServerAccountRepository {

    /** Serializes {@link #addFirstOfType}: a transaction-scoped advisory lock. */
    private static final long FIRST_OF_TYPE_LOCK = 0x4357_4341_444d_494eL;
    /** Serializes administrator actions ({@link #lockAdministration}). */
    private static final long ADMINISTRATION_LOCK = 0x4357_4341_4354_4e53L;

    private static final String COLUMNS =
            "id, username, account_type, first_name, last_name, email, phone, address, banned";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;

    public JdbcAccountRepository(JdbcClient jdbc, TransactionTemplate tx, Clock clock) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.tx = Objects.requireNonNull(tx, "tx");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public void add(Account account, String passwordHash) {
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(passwordHash, "passwordHash");
        try {
            jdbc.sql("""
                            insert into accounts (username, username_key, account_type, password_hash,
                                                  first_name, last_name, email, phone, address, created_at)
                            values (:username, :key, :type, :hash, :first, :last, :email, :phone, :address, :now)""")
                    .param("username", account.getId())
                    .param("key", account.getIdKey())
                    .param("type", account.getType().name())
                    .param("hash", passwordHash)
                    .param("first", nullToEmpty(account.getFname()))
                    .param("last", nullToEmpty(account.getLname()))
                    .param("email", nullToEmpty(account.getEmail()))
                    .param("phone", nullToEmpty(account.getPhone()))
                    .param("address", nullToEmpty(account.getAddress()))
                    .param("now", Timestamps.of(clock.instant()))
                    .update();
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new DuplicateKeyException("Account id already exists: " + account.getId());
        }
    }

    @Override
    public Optional<Account> findById(String id) {
        return findStored(id).map(StoredAccount::account);
    }

    @Override
    public boolean existsById(String id) {
        if (id == null) {
            return false;
        }
        return jdbc.sql("select exists (select 1 from accounts where username_key = :key and deleted_at is null)")
                .param("key", Validation.idKey(id))
                .query(Boolean.class).single();
    }

    @Override
    public Optional<String> findPasswordHash(String id) {
        if (id == null) {
            return Optional.empty();
        }
        return jdbc.sql("select password_hash from accounts where username_key = :key and deleted_at is null")
                .param("key", Validation.idKey(id))
                .query(String.class).optional();
    }

    @Override
    public boolean updateProfile(Account account) {
        return jdbc.sql("""
                        update accounts set first_name = :first, last_name = :last, email = :email,
                                            phone = :phone, address = :address
                        where username_key = :key and deleted_at is null""")
                .param("first", nullToEmpty(account.getFname()))
                .param("last", nullToEmpty(account.getLname()))
                .param("email", nullToEmpty(account.getEmail()))
                .param("phone", nullToEmpty(account.getPhone()))
                .param("address", nullToEmpty(account.getAddress()))
                .param("key", account.getIdKey())
                .update() == 1;
    }

    @Override
    public boolean updatePasswordHash(String id, String passwordHash) {
        Objects.requireNonNull(passwordHash, "passwordHash");
        if (id == null) {
            return false;
        }
        return jdbc.sql("update accounts set password_hash = :hash where username_key = :key and deleted_at is null")
                .param("hash", passwordHash)
                .param("key", Validation.idKey(id))
                .update() == 1;
    }

    @Override
    public boolean addFirstOfType(Account account, String passwordHash) {
        Objects.requireNonNull(account, "account");
        Boolean stored = tx.execute(status -> {
            jdbc.sql("select pg_advisory_xact_lock(:lock)").param("lock", FIRST_OF_TYPE_LOCK)
                    .query((rs, n) -> 1).list();
            if (existsByType(account.getType())) {
                return false;
            }
            add(account, passwordHash);
            return true;
        });
        return Boolean.TRUE.equals(stored);
    }

    @Override
    public boolean existsByType(AccountType type) {
        return jdbc.sql("select exists (select 1 from accounts where account_type = :type and deleted_at is null)")
                .param("type", type.name())
                .query(Boolean.class).single();
    }

    @Override
    public boolean isBanned(String id) {
        return findStored(id).map(StoredAccount::banned).orElse(false);
    }

    @Override
    public boolean setBanned(String id, boolean banned) {
        if (id == null) {
            return false;
        }
        return ban("username_key = :key", "key", Validation.idKey(id), banned).isPresent();
    }

    @Override
    public OptionalInt setBanned(UUID id, boolean banned) {
        if (id == null) {
            return OptionalInt.empty();
        }
        return ban("id = :id", "id", id, banned);
    }

    /**
     * One statement: the ban and the revocation of the account's sessions are atomic. The
     * revoked tokens' hashes are kept with the reason (so their next request is told why);
     * lifting the ban forgets those reasons.
     *
     * @return how many sessions were ended, or empty if no account matched
     */
    private OptionalInt ban(String where, String name, Object value, boolean banned) {
        return counts(jdbc.sql("""
                        with changed as (
                            update accounts set banned = :banned
                            where %s and deleted_at is null
                            returning id),
                        revoked as (
                            delete from sessions where :banned and account_id in (select id from changed)
                            returning token_hash, account_id),
                        noted as (
                            insert into revoked_sessions (token_hash, account_id, reason, revoked_at)
                            select token_hash, account_id, 'banned', :now from revoked
                            on conflict (token_hash) do update set reason = excluded.reason,
                                                                   revoked_at = excluded.revoked_at),
                        cleared as (
                            delete from revoked_sessions
                            where not :banned and reason = 'banned' and account_id in (select id from changed))
                        select (select count(*) from changed) as changed,
                               (select count(*) from revoked) as revoked""".formatted(where))
                .param("banned", banned)
                .param(name, value)
                .param("now", Timestamps.of(clock.instant())));
    }

    @Override
    public boolean delete(String id) {
        if (id == null) {
            return false;
        }
        return softDelete("username_key = :key", "key", Validation.idKey(id)).isPresent();
    }

    @Override
    public OptionalInt delete(UUID id) {
        if (id == null) {
            return OptionalInt.empty();
        }
        return softDelete("id = :id", "id", id);
    }

    /**
     * Soft delete and revocation of the account's sessions in one statement.
     *
     * @return how many sessions were ended, or empty if no account matched
     */
    private OptionalInt softDelete(String where, String name, Object value) {
        return counts(jdbc.sql("""
                        with deleted as (
                            update accounts set deleted_at = :now, password_hash = null, first_name = '',
                                                last_name = '', email = '', phone = '', address = '',
                                                banned = false
                            where %s and deleted_at is null
                            returning id),
                        revoked as (
                            delete from sessions where account_id in (select id from deleted)
                            returning token_hash, account_id),
                        noted as (
                            insert into revoked_sessions (token_hash, account_id, reason, revoked_at)
                            select token_hash, account_id, 'deleted', :now from revoked
                            on conflict (token_hash) do update set reason = excluded.reason,
                                                                   revoked_at = excluded.revoked_at)
                        select (select count(*) from deleted) as changed,
                               (select count(*) from revoked) as revoked""".formatted(where))
                .param("now", Timestamps.of(clock.instant()))
                .param(name, value));
    }

    private static OptionalInt counts(JdbcClient.StatementSpec statement) {
        return statement.query((rs, n) -> rs.getLong("changed") == 1
                        ? OptionalInt.of(rs.getInt("revoked")) : OptionalInt.empty())
                .single();
    }

    @Override
    public List<StoredAccount> pageByUsername(String afterKey, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("Limit must be positive: " + limit);
        }
        // Byte-wise order (collate "C"), like findAllSummaries; a keyset on the unique key.
        return List.copyOf(jdbc.sql("select " + COLUMNS + " from accounts where deleted_at is null"
                        + " and (cast(:after as text) is null or username_key collate \"C\" > :after collate \"C\")"
                        + " order by username_key collate \"C\" limit :limit")
                .param("after", afterKey)
                .param("limit", limit)
                .query((rs, n) -> map(rs))
                .list());
    }

    @Override
    public void lockAdministration() {
        jdbc.sql("select pg_advisory_xact_lock(:lock)").param("lock", ADMINISTRATION_LOCK)
                .query((rs, n) -> 1).list();
    }

    @Override
    public List<AccountSummary> findAllSummaries() {
        // Byte-wise order, like the in-memory and SQLite repositories (not the database locale's).
        return List.copyOf(jdbc.sql("select " + COLUMNS + " from accounts where deleted_at is null"
                        + " order by username_key collate \"C\"")
                .query((rs, n) -> {
                    StoredAccount a = map(rs);
                    return new AccountSummary(a.account().getId(), a.account().getType(),
                            a.account().getFname(), a.account().getLname(), a.account().getEmail(),
                            a.banned());
                })
                .list());
    }

    @Override
    public Optional<UUID> findUuid(String id) {
        if (id == null) {
            return Optional.empty();
        }
        return jdbc.sql("select id from accounts where username_key = :key and deleted_at is null")
                .param("key", Validation.idKey(id))
                .query(UUID.class).optional();
    }

    @Override
    public Optional<StoredAccount> findActive(UUID id) {
        if (id == null) {
            return Optional.empty();
        }
        return jdbc.sql("select " + COLUMNS + " from accounts where id = :id and deleted_at is null")
                .param("id", id)
                .query((rs, n) -> map(rs))
                .optional();
    }

    @Override
    public Optional<String> findPasswordHash(UUID id) {
        return jdbc.sql("select password_hash from accounts where id = :id and deleted_at is null")
                .param("id", id)
                .query(String.class).optional();
    }

    @Override
    public boolean updatePasswordHash(UUID id, String passwordHash) {
        Objects.requireNonNull(passwordHash, "passwordHash");
        return jdbc.sql("update accounts set password_hash = :hash where id = :id and deleted_at is null")
                .param("hash", passwordHash)
                .param("id", id)
                .update() == 1;
    }

    @Override
    public boolean updateProfile(UUID id, Account profile) {
        return jdbc.sql("""
                        update accounts set first_name = :first, last_name = :last, email = :email,
                                            phone = :phone, address = :address
                        where id = :id and deleted_at is null""")
                .param("first", nullToEmpty(profile.getFname()))
                .param("last", nullToEmpty(profile.getLname()))
                .param("email", nullToEmpty(profile.getEmail()))
                .param("phone", nullToEmpty(profile.getPhone()))
                .param("address", nullToEmpty(profile.getAddress()))
                .param("id", id)
                .update() == 1;
    }

    private Optional<StoredAccount> findStored(String id) {
        if (id == null) {
            return Optional.empty();
        }
        return jdbc.sql("select " + COLUMNS + " from accounts where username_key = :key and deleted_at is null")
                .param("key", Validation.idKey(id))
                .query((rs, n) -> map(rs))
                .optional();
    }

    private static StoredAccount map(ResultSet rs) throws SQLException {
        AccountType type;
        try {
            type = AccountType.valueOf(rs.getString("account_type"));
        } catch (IllegalArgumentException e) {
            throw new DataAccessException("Unknown account type in the database", e);
        }
        Account account = Account.create(type, rs.getString("username"), rs.getString("first_name"),
                rs.getString("last_name"), rs.getString("email"), rs.getString("phone"),
                rs.getString("address"));
        return new StoredAccount(rs.getObject("id", UUID.class), account, rs.getBoolean("banned"));
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
