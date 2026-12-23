package io.metertwin.core.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.metertwin.core.model.DcuConfig;
import io.metertwin.core.model.MeterProfile;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

@Repository
@RequiredArgsConstructor
public class DcuRepository {

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final ReentrantLock sqliteWriteLock;

    public List<DcuConfig> findAll() {
        Map<String, DcuConfig> map = new LinkedHashMap<>();
        jdbc.sql("SELECT id, logical_addr, name, channel_id, gateway_mode, profile_json FROM dcus ORDER BY logical_addr ASC")
                .query((rs, rowNum) -> {
                    DcuConfig dcu = DcuConfig.builder()
                            .id(rs.getString("id"))
                            .logicalAddr(rs.getString("logical_addr"))
                            .name(rs.getString("name"))
                            .channelId(rs.getString("channel_id"))
                            .gatewayMode(rs.getString("gateway_mode"))
                            .profile(readProfile(rs.getString("profile_json")))
                            .children(new ArrayList<>())
                            .build();
                    map.put(dcu.getId(), dcu);
                    return dcu;
                })
                .list();

        if (!map.isEmpty()) {
            jdbc.sql("SELECT dcu_id, meter_addr, route_key, model_name, profile_json FROM dcu_children ORDER BY meter_addr ASC")
                    .query((rs, rowNum) -> {
                        DcuConfig parent = map.get(rs.getString("dcu_id"));
                        if (parent != null) {
                            parent.getChildren().add(DcuConfig.ChildNode.builder()
                                    .meterAddr(rs.getString("meter_addr"))
                                    .routeKey(rs.getString("route_key"))
                                    .modelName(rs.getString("model_name"))
                                    .profile(readProfile(rs.getString("profile_json")))
                                    .build());
                        }
                        return null;
                    })
                    .list();
        }
        return new ArrayList<>(map.values());
    }

    public void upsert(DcuConfig dcu) {
        sqliteWriteLock.lock();
        try {
            jdbc.sql("""
                    INSERT INTO dcus (id, logical_addr, name, channel_id, gateway_mode, profile_json)
                    VALUES (:id, :addr, :name, :channelId, :mode, :profileJson)
                    ON CONFLICT(id) DO UPDATE SET
                        logical_addr = excluded.logical_addr,
                        name = excluded.name,
                        channel_id = excluded.channel_id,
                        gateway_mode = excluded.gateway_mode,
                        profile_json = excluded.profile_json
                    """)
                    .param("id", dcu.getId())
                    .param("addr", dcu.getLogicalAddr())
                    .param("name", dcu.getName())
                    .param("channelId", dcu.getChannelId())
                    .param("mode", dcu.getGatewayMode() != null ? dcu.getGatewayMode() : "DLMS_E6_WRAPPER")
                    .param("profileJson", writeProfile(dcu.getProfile()))
                    .update();

            jdbc.sql("DELETE FROM dcu_children WHERE dcu_id = :dcuId")
                    .param("dcuId", dcu.getId())
                    .update();

            if (dcu.getChildren() != null) {
                for (DcuConfig.ChildNode child : dcu.getChildren()) {
                    jdbc.sql("""
                            INSERT INTO dcu_children (dcu_id, meter_addr, route_key, model_name, profile_json)
                            VALUES (:dcuId, :meterAddr, :routeKey, :modelName, :profileJson)
                            """)
                            .param("dcuId", dcu.getId())
                            .param("meterAddr", child.getMeterAddr())
                            .param("routeKey", child.getRouteKey() != null && !child.getRouteKey().isBlank()
                                    ? child.getRouteKey() : child.getMeterAddr())
                            .param("modelName", child.getModelName())
                            .param("profileJson", writeProfile(child.getProfile()))
                            .update();
                }
            }
        } finally {
            sqliteWriteLock.unlock();
        }
    }

    public void deleteById(String id) {
        sqliteWriteLock.lock();
        try {
            jdbc.sql("DELETE FROM dcu_children WHERE dcu_id = :id").param("id", id).update();
            jdbc.sql("DELETE FROM dcus WHERE id = :id").param("id", id).update();
        } finally {
            sqliteWriteLock.unlock();
        }
    }

    private MeterProfile readProfile(String json) {
        try {
            return objectMapper.readValue(json, MeterProfile.class);
        } catch (Exception e) {
            throw new IllegalStateException("Unable to read DCU MeterProfile JSON", e);
        }
    }

    private String writeProfile(MeterProfile profile) {
        try {
            return objectMapper.writeValueAsString(profile != null ? profile : new MeterProfile());
        } catch (Exception e) {
            throw new IllegalStateException("Unable to write DCU MeterProfile JSON", e);
        }
    }
}
