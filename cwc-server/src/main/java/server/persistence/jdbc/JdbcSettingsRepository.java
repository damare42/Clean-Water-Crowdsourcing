package server.persistence.jdbc;

import model.persistence.SettingsRepository;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.Objects;
import java.util.Optional;

/**
 * Server settings in PostgreSQL ({@code app_settings}).
 */
public final class JdbcSettingsRepository implements SettingsRepository {

    private final JdbcClient jdbc;

    public JdbcSettingsRepository(JdbcClient jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    @Override
    public Optional<String> get(String key) {
        return jdbc.sql("select value from app_settings where key = :key")
                .param("key", SettingsRepository.checkKey(key))
                .query(String.class).optional();
    }

    @Override
    public void put(String key, String value) {
        Objects.requireNonNull(value, "value");
        jdbc.sql("""
                        insert into app_settings (key, value) values (:key, :value)
                        on conflict (key) do update set value = excluded.value""")
                .param("key", SettingsRepository.checkKey(key))
                .param("value", value)
                .update();
    }

    @Override
    public void remove(String key) {
        jdbc.sql("delete from app_settings where key = :key")
                .param("key", SettingsRepository.checkKey(key))
                .update();
    }
}
