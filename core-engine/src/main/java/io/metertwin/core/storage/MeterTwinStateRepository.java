package io.metertwin.core.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.metertwin.core.model.MeterPersona;
import io.metertwin.core.model.MeterSimState;
import io.metertwin.core.model.VirtualMeterRuntime;
import io.metertwin.core.model.WorkingCondition;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

@Slf4j
@Repository
public class MeterTwinStateRepository {

    public record MeterTwinStateRow(
            MeterSimState simState,
            long invocationCounter,
            boolean relayClosed,
            long timeOffsetSec
    ) {}

    private static final String UPSERT_SQL = """
            INSERT INTO meter_twin_states (
                meter_addr, persona, condition, base_energy_kwh,
                invocation_counter, relay_closed, time_offset_sec,
                state_ext_json, updated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(meter_addr) DO UPDATE SET
                persona = excluded.persona,
                condition = excluded.condition,
                base_energy_kwh = excluded.base_energy_kwh,
                invocation_counter = excluded.invocation_counter,
                relay_closed = excluded.relay_closed,
                time_offset_sec = excluded.time_offset_sec,
                state_ext_json = excluded.state_ext_json,
                updated_at = excluded.updated_at
            """;

    private final DataSource dataSource;
    private final ObjectMapper objectMapper;
    private final ReentrantLock sqliteWriteLock;
    private final long flushIntervalMs;

    private final ConcurrentHashMap<String, MeterTwinStateRow> dirtyRows = new ConcurrentHashMap<>();
    private ScheduledExecutorService flusher;

    @Autowired
    public MeterTwinStateRepository(
            DataSource dataSource,
            ObjectMapper objectMapper,
            ReentrantLock sqliteWriteLock,
            @Value("${metertwin.sim.flush-interval-ms:500}") long flushIntervalMs) {
        this.dataSource = dataSource;
        this.objectMapper = objectMapper;
        this.sqliteWriteLock = sqliteWriteLock;
        this.flushIntervalMs = Math.max(50L, flushIntervalMs);
    }

    @PostConstruct
    public void start() {
        flusher = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "metertwin-sim-flusher");
            t.setDaemon(true);
            return t;
        });
        flusher.scheduleAtFixedRate(this::flushQuietly, flushIntervalMs, flushIntervalMs, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    public void shutdown() {
        if (flusher != null) {
            flusher.shutdown();
            try {
                flusher.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        flushNow();
    }

    public Map<String, MeterTwinStateRow> loadAll() {
        Map<String, MeterTwinStateRow> result = new LinkedHashMap<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT meter_addr, persona, condition, base_energy_kwh,
                            invocation_counter, relay_closed, time_offset_sec, state_ext_json
                     FROM meter_twin_states
                     """);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String addr = rs.getString("meter_addr");
                String extJson = rs.getString("state_ext_json");
                MeterSimState state = objectMapper.readValue(extJson, MeterSimState.class);
                try {
                    state.setPersona(MeterPersona.valueOf(rs.getString("persona")));
                } catch (Exception ignored) {
                }
                try {
                    state.setCondition(WorkingCondition.valueOf(rs.getString("condition")));
                } catch (Exception ignored) {
                }
                result.put(addr, new MeterTwinStateRow(
                        state,
                        Math.max(1L, rs.getLong("invocation_counter")),
                        rs.getInt("relay_closed") != 0,
                        rs.getLong("time_offset_sec")
                ));
            }
        } catch (Exception e) {
            throw new IllegalStateException("Failed to load meter_twin_states from SQLite", e);
        }
        return result;
    }

    public Map<String, MeterSimState> loadSimStates() {
        Map<String, MeterSimState> map = new LinkedHashMap<>();
        loadAll().forEach((addr, row) -> map.put(addr, row.simState()));
        return map;
    }

    public void markDirty(String meterAddr, MeterSimState state, VirtualMeterRuntime runtime) {
        if (meterAddr == null || state == null) {
            return;
        }
        long ic = runtime != null ? Math.max(1L, runtime.getInvocationCounter()) : 1L;
        boolean relayClosed = runtime == null || runtime.isRelayClosed();
        long timeOffsetSec = runtime != null ? runtime.getTimeOffsetSeconds() : 0L;
        dirtyRows.put(meterAddr, new MeterTwinStateRow(state.copy(), ic, relayClosed, timeOffsetSec));
    }

    public void saveSimStates(Map<String, MeterSimState> states) {
        if (states == null || states.isEmpty()) {
            return;
        }
        states.forEach((addr, st) -> {
            if (addr != null && st != null) {
                MeterTwinStateRow prev = dirtyRows.get(addr);
                dirtyRows.put(addr, new MeterTwinStateRow(
                        st.copy(),
                        prev != null ? prev.invocationCounter() : 1L,
                        prev == null || prev.relayClosed(),
                        prev != null ? prev.timeOffsetSec() : 0L
                ));
            }
        });
    }

    public void flushNow() {
        if (dirtyRows.isEmpty()) {
            return;
        }
        Map<String, MeterTwinStateRow> batch = new LinkedHashMap<>();
        for (String key : dirtyRows.keySet()) {
            MeterTwinStateRow removed = dirtyRows.remove(key);
            if (removed != null) {
                batch.put(key, removed);
            }
        }
        if (batch.isEmpty()) {
            return;
        }
        sqliteWriteLock.lock();
        try (Connection conn = dataSource.getConnection()) {
            boolean prevAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            long now = System.currentTimeMillis();
            try (PreparedStatement ps = conn.prepareStatement(UPSERT_SQL)) {
                for (Map.Entry<String, MeterTwinStateRow> entry : batch.entrySet()) {
                    String addr = entry.getKey();
                    MeterTwinStateRow row = entry.getValue();
                    MeterSimState st = row.simState();
                    String persona = st.getPersona() != null ? st.getPersona().name() : MeterPersona.RESIDENTIAL.name();
                    String condition = st.getCondition() != null ? st.getCondition().name() : WorkingCondition.NORMAL.name();
                    String extJson = objectMapper.writeValueAsString(st);
                    ps.setString(1, addr);
                    ps.setString(2, persona);
                    ps.setString(3, condition);
                    ps.setDouble(4, st.getEnergyOffsetKwh());
                    ps.setLong(5, Math.max(1L, row.invocationCounter()));
                    ps.setInt(6, row.relayClosed() ? 1 : 0);
                    ps.setLong(7, row.timeOffsetSec());
                    ps.setString(8, extJson);
                    ps.setLong(9, now);
                    ps.addBatch();
                }
                ps.executeBatch();
                conn.commit();
            } catch (Exception e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(prevAutoCommit);
            }
        } catch (Exception e) {
            log.error("Failed to flush meter_twin_states batch ({} rows): {}", batch.size(), e.getMessage());
        } finally {
            sqliteWriteLock.unlock();
        }
    }

    private void flushQuietly() {
        try {
            flushNow();
        } catch (Exception e) {
            log.warn("Sim state flush error: {}", e.getMessage());
        }
    }
}
