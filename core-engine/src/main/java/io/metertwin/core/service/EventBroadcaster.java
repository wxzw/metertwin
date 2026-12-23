package io.metertwin.core.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.metertwin.core.model.ChannelView;
import io.metertwin.core.model.MeterLogEvent;
import io.metertwin.core.model.MeterView;
import io.metertwin.core.sim.LoadTestService;
import io.metertwin.core.storage.PacketLogWriter;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
public class EventBroadcaster extends TextWebSocketHandler {

    private static final int MAX_MEMORY_LOG_HISTORY = 300;
    private static final long COALESCE_FLUSH_MS = 150L;
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    private final CopyOnWriteArraySet<WebSocketSession> sessions = new CopyOnWriteArraySet<>();
    private final Deque<MeterLogEvent> logHistory = new ConcurrentLinkedDeque<>();
    private final Map<String, MeterView> pendingStateUpdates = new ConcurrentHashMap<>();
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ScheduledExecutorService flushScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "mt-ws-coalescer");
        t.setDaemon(true);
        return t;
    });

    public EventBroadcaster() {
        flushScheduler.scheduleAtFixedRate(this::flushPendingStates, COALESCE_FLUSH_MS, COALESCE_FLUSH_MS, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    public void shutdown() {
        flushScheduler.shutdownNow();
    }

    @Autowired(required = false)
    private LoadTestService loadTestService;

    @Autowired(required = false)
    private PacketLogWriter packetLogWriter;

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        sessions.add(session);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sessions.remove(session);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        sessions.remove(session);
    }

    public MeterLogEvent recordAndBroadcastLog(
            String meterId,
            String logicalAddr,
            String direction,
            String level,
            String icon,
            String summary,
            String hex) {
        if (loadTestService != null && loadTestService.isEnabled() && !"ERROR".equals(level) && !"WARN".equals(level)) {
            return null;
        }
        long now = System.currentTimeMillis();
        MeterLogEvent event = MeterLogEvent.builder()
                .id(UUID.randomUUID().toString())
                .timestamp(now)
                .timeStr(TIME_FMT.format(Instant.ofEpochMilli(now)))
                .meterId(meterId)
                .logicalAddr(logicalAddr)
                .direction(direction)
                .level(level)
                .icon(icon)
                .summary(summary)
                .hex(hex)
                .build();
        logHistory.addLast(event);
        while (logHistory.size() > MAX_MEMORY_LOG_HISTORY) {
            logHistory.pollFirst();
        }
        if (packetLogWriter != null) {
            packetLogWriter.enqueue(now, logicalAddr, direction, level, summary, hex);
        }
        broadcastEnvelope(Map.of("type", "LOG", "data", event));
        return event;
    }

    public void broadcastStateUpdate(MeterView view) {
        if (view == null || view.getConfig() == null || view.getConfig().getId() == null) {
            return;
        }
        // Coalesce rapid updates per meter ID so high-TPS stress bursts never saturate WebSocket clients
        pendingStateUpdates.put(view.getConfig().getId(), view);
    }

    private void flushPendingStates() {
        if (pendingStateUpdates.isEmpty() || sessions.isEmpty()) {
            pendingStateUpdates.clear();
            return;
        }
        List<MeterView> batch = new ArrayList<>();
        for (String key : new ArrayList<>(pendingStateUpdates.keySet())) {
            MeterView mv = pendingStateUpdates.remove(key);
            if (mv != null) {
                batch.add(mv);
            }
        }
        if (batch.size() == 1) {
            broadcastEnvelope(Map.of("type", "STATE_UPDATE", "data", batch.get(0)));
        } else if (batch.size() > 1) {
            broadcastEnvelope(Map.of("type", "STATE_BATCH", "data", batch));
        }
    }

    public void broadcastCommandLedger(Object record) {
        broadcastEnvelope(Map.of("type", "COMMAND_LEDGER", "data", record));
    }

    public void broadcastClockUpdate(Object clockState) {
        broadcastEnvelope(Map.of("type", "CLOCK_UPDATE", "data", clockState));
    }

    public void broadcastNetworkSimUpdate(Object chaosSnapshot) {
        broadcastEnvelope(Map.of("type", "NETWORK_SIM_UPDATE", "data", chaosSnapshot));
    }

    public void broadcastHsmAudit(Object auditEntry) {
        broadcastEnvelope(Map.of("type", "HSM_AUDIT", "data", auditEntry));
    }

    public void broadcastHsmStatus(Object hsmStatus) {
        broadcastEnvelope(Map.of("type", "HSM_STATUS", "data", hsmStatus));
    }

    public void broadcastChannelUpdate(ChannelView view) {
        broadcastEnvelope(Map.of("type", "CHANNEL_UPDATE", "data", view));
    }

    public void broadcastMeterRemoved(String meterId) {
        broadcastEnvelope(Map.of("type", "METER_REMOVED", "data", meterId));
    }

    public List<MeterLogEvent> getLogHistory(String logicalAddr) {
        List<MeterLogEvent> result = new ArrayList<>();
        for (MeterLogEvent ev : logHistory) {
            if (logicalAddr == null || logicalAddr.isBlank() || logicalAddr.equals(ev.getLogicalAddr())) {
                result.add(ev);
            }
        }
        return result;
    }

    public void clearLogs() {
        logHistory.clear();
        if (packetLogWriter != null) {
            packetLogWriter.clearAll();
        }
        broadcastEnvelope(Map.of("type", "LOG_CLEARED"));
    }

    private void broadcastEnvelope(Object payload) {
        if (sessions.isEmpty()) {
            return;
        }
        String json;
        try {
            json = objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            log.warn("Failed to serialize WS payload: {}", e.getMessage());
            return;
        }
        TextMessage msg = new TextMessage(json);
        for (WebSocketSession session : sessions) {
            if (!session.isOpen()) {
                sessions.remove(session);
                continue;
            }
            synchronized (session) {
                try {
                    session.sendMessage(msg);
                } catch (IOException e) {
                    sessions.remove(session);
                }
            }
        }
    }
}
