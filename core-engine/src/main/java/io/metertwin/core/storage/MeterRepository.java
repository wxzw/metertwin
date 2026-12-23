package io.metertwin.core.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.metertwin.core.model.MeterProfile;
import io.metertwin.core.model.VirtualMeterConfig;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

@Repository
@RequiredArgsConstructor
public class MeterRepository {

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final ReentrantLock sqliteWriteLock;

    public List<VirtualMeterConfig> findAll() {
        return jdbc.sql("""
                SELECT id, logical_addr, name, channel_id, template_id, auto_online, profile_json
                FROM meters
                ORDER BY logical_addr COLLATE NOCASE ASC
                """)
                .query(this::mapRow)
                .list();
    }

    public Optional<VirtualMeterConfig> findById(String id) {
        return jdbc.sql("""
                SELECT id, logical_addr, name, channel_id, template_id, auto_online, profile_json
                FROM meters
                WHERE id = :id
                """)
                .param("id", id)
                .query(this::mapRow)
                .optional();
    }

    public Optional<VirtualMeterConfig> findByLogicalAddr(String logicalAddr) {
        return jdbc.sql("""
                SELECT id, logical_addr, name, channel_id, template_id, auto_online, profile_json
                FROM meters
                WHERE LOWER(logical_addr) = LOWER(:addr)
                """)
                .param("addr", logicalAddr)
                .query(this::mapRow)
                .optional();
    }

    public List<VirtualMeterConfig> findByChannelId(String channelId) {
        return jdbc.sql("""
                SELECT id, logical_addr, name, channel_id, template_id, auto_online, profile_json
                FROM meters
                WHERE channel_id = :channelId
                ORDER BY logical_addr COLLATE NOCASE ASC
                """)
                .param("channelId", channelId)
                .query(this::mapRow)
                .list();
    }

    public void upsert(VirtualMeterConfig cfg) {
        sqliteWriteLock.lock();
        try {
            String profileJson = writeProfile(cfg.getProfile());
            jdbc.sql("""
                    INSERT INTO meters (id, logical_addr, name, channel_id, template_id, auto_online, profile_json, created_at)
                    VALUES (:id, :addr, :name, :channelId, :templateId, :autoOnline, :profileJson, :createdAt)
                    ON CONFLICT(id) DO UPDATE SET
                        logical_addr = excluded.logical_addr,
                        name = excluded.name,
                        channel_id = excluded.channel_id,
                        template_id = excluded.template_id,
                        auto_online = excluded.auto_online,
                        profile_json = excluded.profile_json
                    """)
                    .param("id", cfg.getId())
                    .param("addr", cfg.getLogicalAddr())
                    .param("name", cfg.getName() != null ? cfg.getName() : "")
                    .param("channelId", cfg.getChannelId())
                    .param("templateId", cfg.getTemplateId())
                    .param("autoOnline", cfg.isAutoOnline() ? 1 : 0)
                    .param("profileJson", profileJson)
                    .param("createdAt", System.currentTimeMillis())
                    .update();
        } finally {
            sqliteWriteLock.unlock();
        }
    }

    public void deleteById(String id) {
        sqliteWriteLock.lock();
        try {
            jdbc.sql("DELETE FROM meters WHERE id = :id")
                    .param("id", id)
                    .update();
        } finally {
            sqliteWriteLock.unlock();
        }
    }

    public long count() {
        Long cnt = jdbc.sql("SELECT COUNT(*) FROM meters").query(Long.class).single();
        return cnt != null ? cnt : 0L;
    }

    private VirtualMeterConfig mapRow(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return VirtualMeterConfig.builder()
                .id(rs.getString("id"))
                .logicalAddr(rs.getString("logical_addr"))
                .name(rs.getString("name"))
                .channelId(rs.getString("channel_id"))
                .templateId(rs.getString("template_id"))
                .autoOnline(rs.getInt("auto_online") != 0)
                .profile(readProfile(rs.getString("profile_json")))
                .build();
    }

    private MeterProfile readProfile(String json) {
        try {
            return objectMapper.readValue(json, MeterProfile.class);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to deserialize MeterProfile JSON", e);
        }
    }

    private String writeProfile(MeterProfile profile) {
        try {
            return objectMapper.writeValueAsString(profile != null ? profile : new MeterProfile());
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize MeterProfile JSON", e);
        }
    }
}
