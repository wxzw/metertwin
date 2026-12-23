package io.metertwin.core.storage;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Component
public class PacketLogWriter {

    public record PacketLogRecord(
            Long id,
            long tsMs,
            String meterAddr,
            String direction,
            String level,
            String summary,
            String obisTags,
            String rawHex
    ) {}

    private static final Pattern OBIS_PATTERN = Pattern.compile("\\b\\d+\\.\\d+\\.\\d+\\.\\d+\\.\\d+\\.\\d+\\b");
    private static final String INSERT_SQL = """
            INSERT INTO packet_logs (ts_ms, meter_addr, direction, level, summary, obis_tags, raw_hex)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """;

    private final DataSource dataSource;
    private final ReentrantLock sqliteWriteLock;
    private final int maxRows;
    private final long flushIntervalMs;

    private final ConcurrentLinkedQueue<PacketLogRecord> queue = new ConcurrentLinkedQueue<>();
    private ScheduledExecutorService flusher;

    @Autowired
    public PacketLogWriter(
            DataSource dataSource,
            ReentrantLock sqliteWriteLock,
            @Value("${metertwin.logs.max-rows:100000}") int maxRows,
            @Value("${metertwin.logs.flush-interval-ms:250}") long flushIntervalMs) {
        this.dataSource = dataSource;
        this.sqliteWriteLock = sqliteWriteLock;
        this.maxRows = Math.max(10, maxRows);
        this.flushIntervalMs = Math.max(50L, flushIntervalMs);
    }

    @PostConstruct
    public void start() {
        flusher = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "metertwin-log-flusher");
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

    public void enqueue(long tsMs, String meterAddr, String direction, String level, String summary, String rawHex) {
        String safeSummary = summary != null ? summary : "";
        String obisTags = extractObisTags(safeSummary);
        queue.offer(new PacketLogRecord(null, tsMs, meterAddr, direction, level, safeSummary, obisTags, rawHex));
    }

    public static String extractObisTags(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        Matcher m = OBIS_PATTERN.matcher(text);
        Set<String> tags = new LinkedHashSet<>();
        while (m.find()) {
            tags.add(m.group());
        }
        return String.join(",", tags);
    }

    public void flushNow() {
        List<PacketLogRecord> batch = new ArrayList<>();
        PacketLogRecord item;
        while (batch.size() < 2000 && (item = queue.poll()) != null) {
            batch.add(item);
        }
        if (batch.isEmpty()) {
            return;
        }
        sqliteWriteLock.lock();
        try (Connection conn = dataSource.getConnection()) {
            boolean prevAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement(INSERT_SQL)) {
                    for (PacketLogRecord r : batch) {
                        ps.setLong(1, r.tsMs());
                        ps.setString(2, r.meterAddr());
                        ps.setString(3, r.direction());
                        ps.setString(4, r.level());
                        ps.setString(5, r.summary());
                        ps.setString(6, r.obisTags());
                        ps.setString(7, r.rawHex());
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                trimIfNeeded(conn);
                conn.commit();
            } catch (Exception e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(prevAutoCommit);
            }
        } catch (Exception e) {
            log.error("Failed to flush packet_logs batch ({} rows): {}", batch.size(), e.getMessage());
        } finally {
            sqliteWriteLock.unlock();
        }
    }

    private void trimIfNeeded(Connection conn) throws Exception {
        long total = 0;
        try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM packet_logs");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                total = rs.getLong(1);
            }
        }
        if (total <= maxRows) {
            return;
        }
        try (PreparedStatement del = conn.prepareStatement("""
                DELETE FROM packet_logs
                WHERE id <= (
                    SELECT id FROM packet_logs ORDER BY id DESC LIMIT 1 OFFSET ?
                )
                """)) {
            del.setInt(1, maxRows);
            del.executeUpdate();
        }
    }

    public List<PacketLogRecord> query(
            String meterAddr,
            String obisTag,
            String level,
            String direction,
            int limit,
            int offset) {
        StringBuilder sql = new StringBuilder("""
                SELECT id, ts_ms, meter_addr, direction, level, summary, obis_tags, raw_hex
                FROM packet_logs
                WHERE 1=1
                """);
        List<Object> params = new ArrayList<>();
        if (meterAddr != null && !meterAddr.isBlank()) {
            sql.append(" AND meter_addr = ?");
            params.add(meterAddr.trim());
        }
        if (obisTag != null && !obisTag.isBlank()) {
            sql.append(" AND (obis_tags LIKE ? OR summary LIKE ?)");
            String like = "%" + obisTag.trim() + "%";
            params.add(like);
            params.add(like);
        }
        if (level != null && !level.isBlank()) {
            sql.append(" AND level = ?");
            params.add(level.trim().toUpperCase());
        }
        if (direction != null && !direction.isBlank()) {
            sql.append(" AND direction = ?");
            params.add(direction.trim().toUpperCase());
        }
        sql.append(" ORDER BY ts_ms DESC, id DESC LIMIT ? OFFSET ?");
        int safeLimit = Math.max(1, Math.min(limit, 1000));
        int safeOffset = Math.max(0, offset);
        params.add(safeLimit);
        params.add(safeOffset);

        List<PacketLogRecord> results = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            for (int i = 0; i < params.size(); i++) {
                ps.setObject(i + 1, params.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    results.add(new PacketLogRecord(
                            rs.getLong("id"),
                            rs.getLong("ts_ms"),
                            rs.getString("meter_addr"),
                            rs.getString("direction"),
                            rs.getString("level"),
                            rs.getString("summary"),
                            rs.getString("obis_tags"),
                            rs.getString("raw_hex")
                    ));
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("Failed to query packet_logs from SQLite", e);
        }
        return results;
    }

    public void clearAll() {
        queue.clear();
        sqliteWriteLock.lock();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM packet_logs")) {
            ps.executeUpdate();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to clear packet_logs", e);
        } finally {
            sqliteWriteLock.unlock();
        }
    }

    public long count() {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM packet_logs");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getLong(1) : 0L;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to count packet_logs", e);
        }
    }

    private void flushQuietly() {
        try {
            flushNow();
        } catch (Exception e) {
            log.warn("Packet log flush error: {}", e.getMessage());
        }
    }
}
