package io.metertwin.core.service;

import io.metertwin.core.sim.VirtualClockService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Records incoming HES -> Meter downlink commands (SET / ACTION) with decoded parameters
 * and before/after state diffs for closed-loop AMI acceptance testing.
 */
@Service
public class CommandLedgerService {

    private static final int MAX_PER_METER = 150;
    private static final int MAX_GLOBAL = 400;
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    private static volatile CommandLedgerService INSTANCE;

    public record CommandRecord(
            long id,
            long timestampMs,
            String timeStr,
            String logicalAddr,
            String commandType,
            String obis,
            String attrOrMethod,
            String labelZh,
            String labelEn,
            String params,
            String status,
            String beforeState,
            String afterState
    ) {}

    private final AtomicLong seq = new AtomicLong(1);
    private final Deque<CommandRecord> globalLedger = new ConcurrentLinkedDeque<>();
    private final Map<String, Deque<CommandRecord>> perMeter = new ConcurrentHashMap<>();
    private final EventBroadcaster eventBroadcaster;

    @Autowired
    public CommandLedgerService(EventBroadcaster eventBroadcaster) {
        this.eventBroadcaster = eventBroadcaster;
        INSTANCE = this;
    }

    public static void recordStatic(
            String logicalAddr,
            String commandType,
            String obis,
            String attrOrMethod,
            String labelZh,
            String labelEn,
            String params,
            String status,
            String beforeState,
            String afterState) {
        CommandLedgerService svc = INSTANCE;
        if (svc != null) {
            svc.record(logicalAddr, commandType, obis, attrOrMethod, labelZh, labelEn, params, status, beforeState, afterState);
        }
    }

    public CommandRecord record(
            String logicalAddr,
            String commandType,
            String obis,
            String attrOrMethod,
            String labelZh,
            String labelEn,
            String params,
            String status,
            String beforeState,
            String afterState) {
        Instant now = VirtualClockService.currentNow();
        CommandRecord rec = new CommandRecord(
                seq.getAndIncrement(),
                now.toEpochMilli(),
                TIME_FMT.format(now),
                logicalAddr != null ? logicalAddr : "-",
                commandType,
                obis != null ? obis : "-",
                attrOrMethod != null ? attrOrMethod : "-",
                labelZh,
                labelEn,
                params != null ? params : "",
                status != null ? status : "SUCCESS",
                beforeState != null ? beforeState : "",
                afterState != null ? afterState : ""
        );
        globalLedger.addFirst(rec);
        while (globalLedger.size() > MAX_GLOBAL) {
            globalLedger.pollLast();
        }
        if (logicalAddr != null && !logicalAddr.isBlank()) {
            Deque<CommandRecord> q = perMeter.computeIfAbsent(logicalAddr, k -> new ConcurrentLinkedDeque<>());
            q.addFirst(rec);
            while (q.size() > MAX_PER_METER) {
                q.pollLast();
            }
        }
        if (eventBroadcaster != null) {
            eventBroadcaster.broadcastCommandLedger(rec);
        }
        return rec;
    }

    public List<CommandRecord> list(String logicalAddr, int limit) {
        int cap = Math.max(1, Math.min(limit, MAX_GLOBAL));
        Deque<CommandRecord> src = (logicalAddr != null && !logicalAddr.isBlank())
                ? perMeter.getOrDefault(logicalAddr, new ConcurrentLinkedDeque<>())
                : globalLedger;
        List<CommandRecord> out = new ArrayList<>();
        for (CommandRecord r : src) {
            out.add(r);
            if (out.size() >= cap) break;
        }
        return out;
    }

    public void clear(String logicalAddr) {
        if (logicalAddr == null || logicalAddr.isBlank()) {
            globalLedger.clear();
            perMeter.clear();
        } else {
            perMeter.remove(logicalAddr);
            globalLedger.removeIf(r -> logicalAddr.equals(r.logicalAddr()));
        }
    }
}
