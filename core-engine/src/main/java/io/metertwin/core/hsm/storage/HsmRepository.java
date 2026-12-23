package io.metertwin.core.hsm.storage;

import io.metertwin.core.hsm.model.HsmAuditEntry;
import io.metertwin.core.hsm.model.HsmConfig;
import io.metertwin.core.hsm.model.HsmSupplyKey;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

@Repository
@RequiredArgsConstructor
public class HsmRepository {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
            .withZone(ZoneId.systemDefault());

    private final JdbcClient jdbc;
    private final ReentrantLock sqliteWriteLock;

    public HsmConfig loadOrCreateConfig() {
        Optional<HsmConfig> opt = jdbc.sql("SELECT * FROM hsm_config WHERE id = 'default'")
                .query((rs, rowNum) -> HsmConfig.builder()
                        .id(rs.getString("id"))
                        .tcpEnabled(rs.getInt("tcp_enabled") != 0)
                        .tcpHost(rs.getString("tcp_host"))
                        .tcpPort(rs.getInt("tcp_port"))
                        .framingMode(rs.getString("framing_mode"))
                        .defaultIin(rs.getString("default_iin"))
                        .defaultBaseYear(rs.getInt("default_base_year"))
                        .ddtkHex(rs.getString("ddtk_hex"))
                        .faultMode(rs.getString("fault_mode"))
                        .updatedAt(rs.getLong("updated_at"))
                        .build())
                .optional();
        if (opt.isPresent()) {
            return opt.get();
        }
        HsmConfig def = HsmConfig.builder().build();
        saveConfig(def);
        return def;
    }

    public void saveConfig(HsmConfig cfg) {
        sqliteWriteLock.lock();
        try {
            long now = System.currentTimeMillis();
            cfg.setId("default");
            cfg.setUpdatedAt(now);
            jdbc.sql("""
                    INSERT INTO hsm_config (id, tcp_enabled, tcp_host, tcp_port, framing_mode, default_iin, default_base_year, ddtk_hex, fault_mode, updated_at)
                    VALUES (:id, :tcpEnabled, :tcpHost, :tcpPort, :framingMode, :defaultIin, :defaultBaseYear, :ddtkHex, :faultMode, :updatedAt)
                    ON CONFLICT(id) DO UPDATE SET
                        tcp_enabled = excluded.tcp_enabled,
                        tcp_host = excluded.tcp_host,
                        tcp_port = excluded.tcp_port,
                        framing_mode = excluded.framing_mode,
                        default_iin = excluded.default_iin,
                        default_base_year = excluded.default_base_year,
                        ddtk_hex = excluded.ddtk_hex,
                        fault_mode = excluded.fault_mode,
                        updated_at = excluded.updated_at
                    """)
                    .param("id", "default")
                    .param("tcpEnabled", cfg.isTcpEnabled() ? 1 : 0)
                    .param("tcpHost", cfg.getTcpHost())
                    .param("tcpPort", cfg.getTcpPort())
                    .param("framingMode", cfg.getFramingMode())
                    .param("defaultIin", cfg.getDefaultIin())
                    .param("defaultBaseYear", cfg.getDefaultBaseYear())
                    .param("ddtkHex", cfg.getDdtkHex())
                    .param("faultMode", cfg.getFaultMode())
                    .param("updatedAt", now)
                    .update();
        } finally {
            sqliteWriteLock.unlock();
        }
    }

    public List<HsmSupplyKey> findAllKeys() {
        return jdbc.sql("SELECT * FROM hsm_supply_keys ORDER BY sgc ASC, krn ASC")
                .query((rs, rowNum) -> HsmSupplyKey.builder()
                        .id(rs.getString("id"))
                        .sgc(rs.getString("sgc"))
                        .krn(rs.getInt("krn"))
                        .eaCode(rs.getInt("ea_code"))
                        .vendingKeyHex(rs.getString("vending_key_hex"))
                        .baseDateYear(rs.getInt("base_date_year"))
                        .status(rs.getString("status"))
                        .remark(rs.getString("remark"))
                        .updatedAt(rs.getLong("updated_at"))
                        .build())
                .list();
    }

    public Optional<HsmSupplyKey> findKey(String sgc, int krn) {
        return jdbc.sql("SELECT * FROM hsm_supply_keys WHERE sgc = :sgc AND krn = :krn")
                .param("sgc", sgc)
                .param("krn", krn)
                .query((rs, rowNum) -> HsmSupplyKey.builder()
                        .id(rs.getString("id"))
                        .sgc(rs.getString("sgc"))
                        .krn(rs.getInt("krn"))
                        .eaCode(rs.getInt("ea_code"))
                        .vendingKeyHex(rs.getString("vending_key_hex"))
                        .baseDateYear(rs.getInt("base_date_year"))
                        .status(rs.getString("status"))
                        .remark(rs.getString("remark"))
                        .updatedAt(rs.getLong("updated_at"))
                        .build())
                .optional();
    }

    public HsmSupplyKey upsertKey(HsmSupplyKey key) {
        sqliteWriteLock.lock();
        try {
            long now = System.currentTimeMillis();
            if (key.getId() == null || key.getId().isBlank()) {
                key.setId(UUID.randomUUID().toString());
            }
            key.setUpdatedAt(now);
            jdbc.sql("""
                    INSERT INTO hsm_supply_keys (id, sgc, krn, ea_code, vending_key_hex, base_date_year, status, remark, updated_at)
                    VALUES (:id, :sgc, :krn, :eaCode, :vk, :baseYear, :status, :remark, :updatedAt)
                    ON CONFLICT(sgc, krn) DO UPDATE SET
                        ea_code = excluded.ea_code,
                        vending_key_hex = excluded.vending_key_hex,
                        base_date_year = excluded.base_date_year,
                        status = excluded.status,
                        remark = excluded.remark,
                        updated_at = excluded.updated_at
                    """)
                    .param("id", key.getId())
                    .param("sgc", key.getSgc())
                    .param("krn", key.getKrn())
                    .param("eaCode", key.getEaCode())
                    .param("vk", key.getVendingKeyHex())
                    .param("baseYear", key.getBaseDateYear())
                    .param("status", key.getStatus() == null ? "ACTIVE" : key.getStatus())
                    .param("remark", key.getRemark())
                    .param("updatedAt", now)
                    .update();
            return findKey(key.getSgc(), key.getKrn()).orElse(key);
        } finally {
            sqliteWriteLock.unlock();
        }
    }

    public void deleteKey(String id) {
        sqliteWriteLock.lock();
        try {
            jdbc.sql("DELETE FROM hsm_supply_keys WHERE id = :id").param("id", id).update();
        } finally {
            sqliteWriteLock.unlock();
        }
    }

    public HsmAuditEntry insertAudit(HsmAuditEntry entry) {
        sqliteWriteLock.lock();
        try {
            long ts = entry.getTsMs() > 0 ? entry.getTsMs() : System.currentTimeMillis();
            entry.setTsMs(ts);
            entry.setTimeStr(TIME_FMT.format(Instant.ofEpochMilli(ts)));
            jdbc.sql("""
                    INSERT INTO hsm_audit_logs (ts_ms, source, remote_addr, cmd_type, drn, req_summary, raw_request, result_code, tokens_out, latency_ms)
                    VALUES (:ts, :source, :remote, :cmd, :drn, :summary, :raw, :code, :tokens, :lat)
                    """)
                    .param("ts", ts)
                    .param("source", entry.getSource())
                    .param("remote", entry.getRemoteAddr())
                    .param("cmd", entry.getCmdType())
                    .param("drn", entry.getDrn())
                    .param("summary", entry.getReqSummary())
                    .param("raw", entry.getRawRequest())
                    .param("code", entry.getResultCode())
                    .param("tokens", entry.getTokensOut())
                    .param("lat", entry.getLatencyMs())
                    .update();
            Long lastId = jdbc.sql("SELECT last_insert_rowid()").query(Long.class).single();
            if (lastId != null) {
                entry.setId(lastId);
            }
            // Keep audit table bounded to latest 1000 rows
            if (lastId != null && lastId % 100 == 0) {
                jdbc.sql("DELETE FROM hsm_audit_logs WHERE id NOT IN (SELECT id FROM hsm_audit_logs ORDER BY ts_ms DESC LIMIT 1000)").update();
            }
            return entry;
        } finally {
            sqliteWriteLock.unlock();
        }
    }

    public List<HsmAuditEntry> listAudits(String drn, int limit) {
        int cap = Math.max(1, Math.min(500, limit));
        if (drn != null && !drn.isBlank()) {
            return jdbc.sql("SELECT * FROM hsm_audit_logs WHERE drn = :drn ORDER BY ts_ms DESC, id DESC LIMIT :lim")
                    .param("drn", drn.trim())
                    .param("lim", cap)
                    .query((rs, rowNum) -> mapAudit(rs))
                    .list();
        }
        return jdbc.sql("SELECT * FROM hsm_audit_logs ORDER BY ts_ms DESC, id DESC LIMIT :lim")
                .param("lim", cap)
                .query((rs, rowNum) -> mapAudit(rs))
                .list();
    }

    public void clearAudits() {
        sqliteWriteLock.lock();
        try {
            jdbc.sql("DELETE FROM hsm_audit_logs").update();
        } finally {
            sqliteWriteLock.unlock();
        }
    }

    private static HsmAuditEntry mapAudit(java.sql.ResultSet rs) throws java.sql.SQLException {
        long ts = rs.getLong("ts_ms");
        return HsmAuditEntry.builder()
                .id(rs.getLong("id"))
                .tsMs(ts)
                .timeStr(TIME_FMT.format(Instant.ofEpochMilli(ts)))
                .source(rs.getString("source"))
                .remoteAddr(rs.getString("remote_addr"))
                .cmdType(rs.getString("cmd_type"))
                .drn(rs.getString("drn"))
                .reqSummary(rs.getString("req_summary"))
                .rawRequest(rs.getString("raw_request"))
                .resultCode(rs.getString("result_code"))
                .tokensOut(rs.getString("tokens_out"))
                .latencyMs(rs.getLong("latency_ms"))
                .build();
    }
}
