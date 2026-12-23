package io.metertwin.core.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.metertwin.core.model.ChannelConfig;
import io.metertwin.core.spi.ProtocolFamily;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

@Repository
@RequiredArgsConstructor
public class ChannelRepository {

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final ReentrantLock sqliteWriteLock;

    public List<ChannelConfig> findAll() {
        return jdbc.sql("SELECT config_json FROM channels ORDER BY name COLLATE NOCASE ASC")
                .query((rs, rowNum) -> readJson(rs.getString("config_json")))
                .list();
    }

    public Optional<ChannelConfig> findById(String id) {
        return jdbc.sql("SELECT config_json FROM channels WHERE id = :id")
                .param("id", id)
                .query((rs, rowNum) -> readJson(rs.getString("config_json")))
                .optional();
    }

    public void upsert(ChannelConfig config) {
        sqliteWriteLock.lock();
        try {
            String json = writeJson(config);
            String protocol = config.getProtocolFamily() != null
                    ? config.getProtocolFamily().name()
                    : ProtocolFamily.DLMS_COSEM.name();
            jdbc.sql("""
                    INSERT INTO channels (id, name, mode, host, port, protocol_family, config_json, updated_at)
                    VALUES (:id, :name, :mode, :host, :port, :protocol, :json, :updatedAt)
                    ON CONFLICT(id) DO UPDATE SET
                        name = excluded.name,
                        mode = excluded.mode,
                        host = excluded.host,
                        port = excluded.port,
                        protocol_family = excluded.protocol_family,
                        config_json = excluded.config_json,
                        updated_at = excluded.updated_at
                    """)
                    .param("id", config.getId())
                    .param("name", config.getName())
                    .param("mode", config.getMode().name())
                    .param("host", config.getHost())
                    .param("port", config.getPort())
                    .param("protocol", protocol)
                    .param("json", json)
                    .param("updatedAt", System.currentTimeMillis())
                    .update();
        } finally {
            sqliteWriteLock.unlock();
        }
    }

    public void deleteById(String id) {
        sqliteWriteLock.lock();
        try {
            jdbc.sql("DELETE FROM channels WHERE id = :id")
                    .param("id", id)
                    .update();
        } finally {
            sqliteWriteLock.unlock();
        }
    }

    public long count() {
        Long cnt = jdbc.sql("SELECT COUNT(*) FROM channels").query(Long.class).single();
        return cnt != null ? cnt : 0L;
    }

    private ChannelConfig readJson(String json) {
        try {
            return objectMapper.readValue(json, ChannelConfig.class);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to deserialize ChannelConfig JSON", e);
        }
    }

    private String writeJson(ChannelConfig config) {
        try {
            return objectMapper.writeValueAsString(config);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize ChannelConfig JSON", e);
        }
    }
}
