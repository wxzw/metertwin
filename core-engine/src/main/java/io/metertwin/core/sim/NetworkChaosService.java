package io.metertwin.core.sim;

import io.metertwin.core.model.ConnectionStatus;
import io.metertwin.core.service.DcuTopologyService;
import io.metertwin.core.service.EventBroadcaster;
import io.metertwin.core.service.MeterManager;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * Field Network Chaos & Ground-Truth SLA Audit Service.
 * Simulates realistic weak-network conditions (Silent Blackhole / Abrupt RST / Graceful FIN,
 * flapping, cell-tower congestion waves, RTT jitter, packet loss) and targeted online-rate
 * calibration with token-bucket reconnect ramp-up, pin exemption, and per-device SLA CSV export.
 */
@Slf4j
@Service
@DependsOn({"meterManager", "dcuTopologyService"})
@RequiredArgsConstructor
public class NetworkChaosService {

    public enum ChaosMode {
        NATURAL,
        TARGET_SLA
    }

    public enum DisconnectMode {
        ABRUPT_RST,
        SILENT_BLACKHOLE,
        GRACEFUL_FIN,
        MIXED
    }

    public enum DeviceChaosPhase {
        ONLINE,
        CHAOS_OFFLINE,
        CHAOS_BLACKHOLE,
        FLAPPING,
        MANUAL_OFFLINE
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class NetworkChaosConfig {
        private boolean enabled;
        @Builder.Default
        private String preset = "IDEAL";
        @Builder.Default
        private ChaosMode mode = ChaosMode.NATURAL;
        @Builder.Default
        private DisconnectMode disconnectMode = DisconnectMode.ABRUPT_RST;
        @Builder.Default
        private double targetOnlineRatePct = 85.0;
        @Builder.Default
        private double churnRatePerMinPct = 10.0;
        @Builder.Default
        private int mtbfSec = 300;
        @Builder.Default
        private int mttrSec = 30;
        @Builder.Default
        private double flapProbabilityPct = 3.0;
        @Builder.Default
        private boolean waveEnabled = false;
        @Builder.Default
        private int waveIntervalSec = 90;
        @Builder.Default
        private int waveDropRatioPct = 35;
        @Builder.Default
        private int extraDelayMs = 0;
        @Builder.Default
        private double packetLossPct = 0.0;
        @Builder.Default
        private int reconnectRatePerSec = 15;
        @Builder.Default
        private boolean includeDirectMeters = true;
        @Builder.Default
        private boolean includeDcus = true;
        @Builder.Default
        private boolean includePlcChildren = true;

        public NetworkChaosConfig copy() {
            return NetworkChaosConfig.builder()
                    .enabled(enabled)
                    .preset(preset)
                    .mode(mode)
                    .disconnectMode(disconnectMode)
                    .targetOnlineRatePct(targetOnlineRatePct)
                    .churnRatePerMinPct(churnRatePerMinPct)
                    .mtbfSec(mtbfSec)
                    .mttrSec(mttrSec)
                    .flapProbabilityPct(flapProbabilityPct)
                    .waveEnabled(waveEnabled)
                    .waveIntervalSec(waveIntervalSec)
                    .waveDropRatioPct(waveDropRatioPct)
                    .extraDelayMs(extraDelayMs)
                    .packetLossPct(packetLossPct)
                    .reconnectRatePerSec(reconnectRatePerSec)
                    .includeDirectMeters(includeDirectMeters)
                    .includeDcus(includeDcus)
                    .includePlcChildren(includePlcChildren)
                    .build();
        }
    }

    public record CategoryStats(
            int total,
            int online,
            int chaosOffline,
            int blackhole,
            int manualOffline,
            double instantOnlineRatePct,
            double slaOnlineRatePct
    ) {}

    public record TrendPoint(
            long tsMs,
            String timeLabel,
            double overallRatePct,
            double directRatePct,
            double plcRatePct,
            double targetRatePct
    ) {}

    public record DeviceChaosView(
            String logicalAddr,
            String deviceType,
            String parentDcuAddr,
            String phase,
            boolean pinned,
            long recoverInSec,
            double observedSec,
            double onlineSec,
            double slaRatePct,
            int dropCount,
            int flapCount
    ) {}

    public record NetworkChaosSnapshot(
            NetworkChaosConfig config,
            long startedAtMs,
            long elapsedRealSec,
            double elapsedVirtualSec,
            long waveCount,
            CategoryStats overall,
            CategoryStats direct,
            CategoryStats dcu,
            CategoryStats plc,
            List<String> pinnedAddrs,
            List<TrendPoint> trend,
            Map<String, DeviceChaosView> activeDevices
    ) {}

    private static class DeviceLedger {
        final String logicalAddr;
        final String deviceType; // DIRECT_METER, DCU, PLC_CHILD
        String deviceId;
        String parentDcuId;
        String parentDcuAddr;
        DeviceChaosPhase phase = DeviceChaosPhase.ONLINE;
        DisconnectMode appliedDisconnectMode;
        long nextTransitionAtMs = 0L;
        int remainingFlaps = 0;
        double observedSec = 0.0;
        double onlineSec = 0.0;
        int dropCount = 0;
        int flapCount = 0;

        DeviceLedger(String logicalAddr, String deviceType, String deviceId, String parentDcuId, String parentDcuAddr) {
            this.logicalAddr = logicalAddr;
            this.deviceType = deviceType;
            this.deviceId = deviceId;
            this.parentDcuId = parentDcuId;
            this.parentDcuAddr = parentDcuAddr;
        }
    }

    private static final DateTimeFormatter LABEL_FMT =
            DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());
    private static final int MAX_TREND_POINTS = 60;

    private final MeterManager meterManager;
    private final DcuTopologyService dcuTopologyService;
    private final EventBroadcaster eventBroadcaster;

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "metertwin-network-chaos");
        t.setDaemon(true);
        return t;
    });

    private final Map<String, DeviceLedger> ledgers = new ConcurrentHashMap<>();
    private final Set<String> pinnedAddrs = ConcurrentHashMap.newKeySet();
    private final Set<String> manualOfflineAddrs = ConcurrentHashMap.newKeySet();
    private final Deque<TrendPoint> trendHistory = new ArrayDeque<>();

    private volatile NetworkChaosConfig config = NetworkChaosConfig.builder().enabled(false).preset("IDEAL").build();
    private volatile long startedAtMs = System.currentTimeMillis();
    private volatile long lastTickRealMs = System.currentTimeMillis();
    private volatile long lastTickVirtualMs = VirtualClockService.currentNow().toEpochMilli();
    private volatile double elapsedVirtualSec = 0.0;
    private volatile long lastWaveAtMs = 0L;
    private volatile long waveCount = 0L;
    private volatile long tickCounter = 0L;

    @PostConstruct
    public void init() {
        meterManager.setManualOnlineListener(this::onManualOnlineChange);
        dcuTopologyService.setManualOnlineListener(this::onManualOnlineChange);
        scheduler.scheduleAtFixedRate(this::safeTick, 1, 1, TimeUnit.SECONDS);
    }

    @PreDestroy
    public void shutdown() {
        scheduler.shutdownNow();
    }

    private void onManualOnlineChange(String logicalAddr, boolean manualOnline) {
        if (logicalAddr == null || logicalAddr.isBlank()) return;
        if (manualOnline) {
            manualOfflineAddrs.remove(logicalAddr);
            DeviceLedger ledger = ledgers.get(logicalAddr);
            if (ledger != null) {
                ledger.phase = DeviceChaosPhase.ONLINE;
                ledger.nextTransitionAtMs = 0L;
                ledger.remainingFlaps = 0;
            }
        } else {
            manualOfflineAddrs.add(logicalAddr);
            DeviceLedger ledger = ledgers.get(logicalAddr);
            if (ledger != null) {
                ledger.phase = DeviceChaosPhase.MANUAL_OFFLINE;
                ledger.nextTransitionAtMs = 0L;
                ledger.remainingFlaps = 0;
            }
        }
    }

    public synchronized NetworkChaosSnapshot applyPreset(String presetId) {
        String key = presetId == null ? "IDEAL" : presetId.trim().toUpperCase(Locale.ROOT);
        NetworkChaosConfig next = config.copy();
        next.setPreset(key);
        switch (key) {
            case "IDEAL" -> {
                next.setEnabled(false);
                next.setMode(ChaosMode.NATURAL);
                next.setDisconnectMode(DisconnectMode.GRACEFUL_FIN);
                next.setTargetOnlineRatePct(100.0);
                next.setMtbfSec(600);
                next.setMttrSec(15);
                next.setFlapProbabilityPct(0.0);
                next.setWaveEnabled(false);
                next.setExtraDelayMs(0);
                next.setPacketLossPct(0.0);
            }
            case "URBAN_4G" -> {
                next.setEnabled(true);
                next.setMode(ChaosMode.NATURAL);
                next.setDisconnectMode(DisconnectMode.ABRUPT_RST);
                next.setTargetOnlineRatePct(95.0);
                next.setMtbfSec(420);
                next.setMttrSec(25);
                next.setFlapProbabilityPct(2.0);
                next.setWaveEnabled(false);
                next.setExtraDelayMs(80);
                next.setPacketLossPct(0.5);
            }
            case "RURAL_WEAK" -> {
                next.setEnabled(true);
                next.setMode(ChaosMode.NATURAL);
                next.setDisconnectMode(DisconnectMode.SILENT_BLACKHOLE);
                next.setTargetOnlineRatePct(80.0);
                next.setMtbfSec(160);
                next.setMttrSec(45);
                next.setFlapProbabilityPct(8.0);
                next.setWaveEnabled(false);
                next.setExtraDelayMs(350);
                next.setPacketLossPct(3.0);
            }
            case "CELL_STORM" -> {
                next.setEnabled(true);
                next.setMode(ChaosMode.NATURAL);
                next.setDisconnectMode(DisconnectMode.MIXED);
                next.setTargetOnlineRatePct(75.0);
                next.setMtbfSec(240);
                next.setMttrSec(35);
                next.setFlapProbabilityPct(6.0);
                next.setWaveEnabled(true);
                next.setWaveIntervalSec(60);
                next.setWaveDropRatioPct(35);
                next.setExtraDelayMs(500);
                next.setPacketLossPct(5.0);
            }
            case "TARGET_SLA" -> {
                next.setEnabled(true);
                next.setMode(ChaosMode.TARGET_SLA);
                next.setDisconnectMode(DisconnectMode.ABRUPT_RST);
                if (next.getTargetOnlineRatePct() <= 0 || next.getTargetOnlineRatePct() >= 100) {
                    next.setTargetOnlineRatePct(85.0);
                }
                next.setChurnRatePerMinPct(10.0);
                next.setWaveEnabled(false);
                next.setExtraDelayMs(60);
                next.setPacketLossPct(0.0);
            }
            default -> throw new IllegalArgumentException("Unknown network chaos preset: " + presetId);
        }
        return updateConfig(next);
    }

    public synchronized NetworkChaosSnapshot updateConfig(NetworkChaosConfig incoming) {
        if (incoming == null) {
            return snapshot();
        }
        boolean wasEnabled = this.config.isEnabled();
        NetworkChaosConfig sanitized = incoming.copy();
        sanitized.setTargetOnlineRatePct(clamp(sanitized.getTargetOnlineRatePct(), 0.0, 100.0));
        sanitized.setChurnRatePerMinPct(clamp(sanitized.getChurnRatePerMinPct(), 0.0, 80.0));
        sanitized.setMtbfSec(Math.max(10, Math.min(86400, sanitized.getMtbfSec())));
        sanitized.setMttrSec(Math.max(5, Math.min(3600, sanitized.getMttrSec())));
        sanitized.setFlapProbabilityPct(clamp(sanitized.getFlapProbabilityPct(), 0.0, 50.0));
        sanitized.setWaveIntervalSec(Math.max(15, Math.min(3600, sanitized.getWaveIntervalSec())));
        sanitized.setWaveDropRatioPct(Math.max(5, Math.min(90, sanitized.getWaveDropRatioPct())));
        sanitized.setExtraDelayMs(Math.max(0, Math.min(10000, sanitized.getExtraDelayMs())));
        sanitized.setPacketLossPct(clamp(sanitized.getPacketLossPct(), 0.0, 50.0));
        sanitized.setReconnectRatePerSec(Math.max(1, Math.min(200, sanitized.getReconnectRatePerSec())));
        if (sanitized.getMode() == null) sanitized.setMode(ChaosMode.NATURAL);
        if (sanitized.getDisconnectMode() == null) sanitized.setDisconnectMode(DisconnectMode.ABRUPT_RST);
        if (sanitized.getPreset() == null || sanitized.getPreset().isBlank()) sanitized.setPreset("CUSTOM");

        this.config = sanitized;

        if (sanitized.isEnabled()) {
            applyImpairments(sanitized.getExtraDelayMs(), sanitized.getPacketLossPct() / 100.0, true);
            if (!wasEnabled) {
                startedAtMs = System.currentTimeMillis();
                lastWaveAtMs = startedAtMs;
                lastTickRealMs = startedAtMs;
                lastTickVirtualMs = VirtualClockService.currentNow().toEpochMilli();
                elapsedVirtualSec = 0.0;
                waveCount = 0L;
                trendHistory.clear();
                for (DeviceLedger l : ledgers.values()) {
                    l.observedSec = 0.0;
                    l.onlineSec = 0.0;
                    l.dropCount = 0;
                    l.flapCount = 0;
                }
                eventBroadcaster.recordAndBroadcastLog(null, null, "SYS", "WARN", "🌩️",
                        String.format("Network Chaos enabled [%s / %s / %s]",
                                sanitized.getPreset(), sanitized.getMode(), sanitized.getDisconnectMode()), null);
            }
        } else {
            applyImpairments(0, 0.0, false);
            recoverAllChaosDevices();
            if (wasEnabled) {
                eventBroadcaster.recordAndBroadcastLog(null, null, "SYS", "SUCCESS", "☀️",
                        "Network Chaos disabled — recovering all chaos-dropped devices", null);
            }
        }

        NetworkChaosSnapshot snap = snapshot();
        eventBroadcaster.broadcastNetworkSimUpdate(snap);
        return snap;
    }

    public synchronized NetworkChaosSnapshot resetStats() {
        startedAtMs = System.currentTimeMillis();
        elapsedVirtualSec = 0.0;
        waveCount = 0L;
        trendHistory.clear();
        for (DeviceLedger ledger : ledgers.values()) {
            ledger.observedSec = 0.0;
            ledger.onlineSec = 0.0;
            ledger.dropCount = 0;
            ledger.flapCount = 0;
        }
        NetworkChaosSnapshot snap = snapshot();
        eventBroadcaster.broadcastNetworkSimUpdate(snap);
        return snap;
    }

    public synchronized NetworkChaosSnapshot togglePin(String logicalAddr) {
        if (logicalAddr == null || logicalAddr.isBlank()) {
            return snapshot();
        }
        String addr = logicalAddr.trim();
        if (pinnedAddrs.contains(addr)) {
            pinnedAddrs.remove(addr);
        } else {
            pinnedAddrs.add(addr);
            DeviceLedger ledger = ledgers.get(addr);
            if (ledger != null && (ledger.phase == DeviceChaosPhase.CHAOS_OFFLINE
                    || ledger.phase == DeviceChaosPhase.CHAOS_BLACKHOLE
                    || ledger.phase == DeviceChaosPhase.FLAPPING)) {
                recoverDevice(ledger);
            }
        }
        NetworkChaosSnapshot snap = snapshot();
        eventBroadcaster.broadcastNetworkSimUpdate(snap);
        return snap;
    }

    public synchronized NetworkChaosSnapshot triggerManualWave() {
        long nowMs = System.currentTimeMillis();
        executeCongestionWave(nowMs, Math.max(15, config.getWaveDropRatioPct()));
        NetworkChaosSnapshot snap = snapshot();
        eventBroadcaster.broadcastNetworkSimUpdate(snap);
        return snap;
    }

    public synchronized String exportSlaReportCsv() {
        TopologySnapshot topo = captureTopology();
        syncLedgersFromTopology(topo);
        StringBuilder sb = new StringBuilder();
        sb.append('\uFEFF'); // UTF-8 BOM for Excel
        sb.append("LDN,DeviceType,ParentDCU,CurrentPhase,Pinned,ObservedSec,OnlineSec,DropCount,FlapCount,GroundTruthOnlineRatePct\n");
        List<DeviceLedger> sorted = new ArrayList<>(ledgers.values());
        sorted.sort(Comparator.comparing((DeviceLedger l) -> l.deviceType).thenComparing(l -> l.logicalAddr));
        for (DeviceLedger l : sorted) {
            double rate = l.observedSec > 0.0 ? (l.onlineSec / l.observedSec) * 100.0 : 100.0;
            sb.append(csvEscape(l.logicalAddr)).append(',')
                    .append(l.deviceType).append(',')
                    .append(csvEscape(l.parentDcuAddr != null ? l.parentDcuAddr : "")).append(',')
                    .append(l.phase.name()).append(',')
                    .append(pinnedAddrs.contains(l.logicalAddr)).append(',')
                    .append(String.format(Locale.ROOT, "%.1f", l.observedSec)).append(',')
                    .append(String.format(Locale.ROOT, "%.1f", l.onlineSec)).append(',')
                    .append(l.dropCount).append(',')
                    .append(l.flapCount).append(',')
                    .append(String.format(Locale.ROOT, "%.2f", rate))
                    .append('\n');
        }
        return sb.toString();
    }

    public synchronized NetworkChaosSnapshot snapshot() {
        TopologySnapshot topo = captureTopology();
        syncLedgersFromTopology(topo);
        return buildSnapshot(topo);
    }

    private NetworkChaosSnapshot buildSnapshot(TopologySnapshot topo) {
        long nowMs = System.currentTimeMillis();
        CategoryStats directStats = buildCategoryStats("DIRECT_METER", topo);
        CategoryStats dcuStats = buildCategoryStats("DCU", topo);
        CategoryStats plcStats = buildCategoryStats("PLC_CHILD", topo);

        int allTotal = directStats.total() + dcuStats.total() + plcStats.total();
        int allOnline = directStats.online() + dcuStats.online() + plcStats.online();
        int allChaosOff = directStats.chaosOffline() + dcuStats.chaosOffline() + plcStats.chaosOffline();
        int allBlackhole = directStats.blackhole() + dcuStats.blackhole() + plcStats.blackhole();
        int allManualOff = directStats.manualOffline() + dcuStats.manualOffline() + plcStats.manualOffline();
        double totalObs = 0.0;
        double totalOn = 0.0;
        Map<String, DeviceChaosView> activeDevices = new LinkedHashMap<>();
        for (DeviceLedger l : ledgers.values()) {
            totalObs += l.observedSec;
            totalOn += l.onlineSec;
            boolean pinned = pinnedAddrs.contains(l.logicalAddr);
            if (pinned || l.phase != DeviceChaosPhase.ONLINE) {
                long recoverInSec = l.nextTransitionAtMs > nowMs
                        ? Math.max(1L, (l.nextTransitionAtMs - nowMs + 999L) / 1000L)
                        : 0L;
                double sla = l.observedSec > 0.0 ? round2((l.onlineSec / l.observedSec) * 100.0) : 100.0;
                activeDevices.put(l.logicalAddr, new DeviceChaosView(
                        l.logicalAddr, l.deviceType, l.parentDcuAddr, l.phase.name(),
                        pinned, recoverInSec, round1(l.observedSec), round1(l.onlineSec),
                        sla, l.dropCount, l.flapCount
                ));
            }
        }
        double overallInstant = allTotal > 0 ? round2((allOnline * 100.0) / allTotal) : 100.0;
        double overallSla = totalObs > 0.0 ? round2((totalOn / totalObs) * 100.0) : overallInstant;
        CategoryStats overall = new CategoryStats(
                allTotal, allOnline, allChaosOff, allBlackhole, allManualOff, overallInstant, overallSla
        );

        long elapsedRealSec = Math.max(0L, (nowMs - startedAtMs) / 1000L);
        return new NetworkChaosSnapshot(
                config.copy(),
                startedAtMs,
                elapsedRealSec,
                round1(elapsedVirtualSec),
                waveCount,
                overall,
                directStats,
                dcuStats,
                plcStats,
                pinnedAddrs.stream().sorted().toList(),
                new ArrayList<>(trendHistory),
                activeDevices
        );
    }

    // ─── Periodic Scheduler Loop (1s) ──────────────────────────────────────────

    private void safeTick() {
        try {
            tick();
        } catch (Exception e) {
            log.warn("NetworkChaosService tick error: {}", e.getMessage());
        }
    }

    synchronized void tick() {
        long nowRealMs = System.currentTimeMillis();
        long nowVirtualMs = VirtualClockService.currentNow().toEpochMilli();
        double deltaRealSec = Math.max(0.1, (nowRealMs - lastTickRealMs) / 1000.0);
        double deltaVirtualSec = (nowVirtualMs - lastTickVirtualMs) / 1000.0;
        if (deltaVirtualSec < 0.0 || deltaVirtualSec > 86400.0) {
            deltaVirtualSec = deltaRealSec;
        }
        lastTickRealMs = nowRealMs;
        lastTickVirtualMs = nowVirtualMs;
        elapsedVirtualSec += deltaVirtualSec;
        tickCounter++;

        TopologySnapshot topo = captureTopology();
        syncLedgersFromTopology(topo);

        // 1. Always accrue Ground Truth SLA accounting
        accrueSlaLedger(deltaVirtualSec, topo);

        // 2. Execute chaos scheduling if enabled
        if (config.isEnabled()) {
            int reconnectBudget = config.getReconnectRatePerSec();
            if (config.getMode() == ChaosMode.TARGET_SLA) {
                runTargetSlaTick(nowRealMs, reconnectBudget, topo);
            } else {
                runNaturalWeakNetworkTick(nowRealMs, reconnectBudget, topo);
            }
        }

        // 3. Record trend sample and broadcast every 2 seconds
        if (tickCounter % 2 == 0) {
            TopologySnapshot afterTopo = captureTopology();
            NetworkChaosSnapshot snap = buildSnapshot(afterTopo);
            TrendPoint pt = new TrendPoint(
                    nowRealMs,
                    LABEL_FMT.format(Instant.ofEpochMilli(nowRealMs)),
                    snap.overall().instantOnlineRatePct(),
                    snap.direct().instantOnlineRatePct(),
                    snap.plc().instantOnlineRatePct(),
                    config.isEnabled() ? config.getTargetOnlineRatePct() : 100.0
            );
            trendHistory.addLast(pt);
            while (trendHistory.size() > MAX_TREND_POINTS) {
                trendHistory.pollFirst();
            }
            if (config.isEnabled() || tickCounter % 6 == 0) {
                eventBroadcaster.broadcastNetworkSimUpdate(snap);
            }
        }
    }

    private void runNaturalWeakNetworkTick(long nowMs, int reconnectBudget, TopologySnapshot topo) {
        int remainingReconnects = reconnectBudget;
        ThreadLocalRandom rng = ThreadLocalRandom.current();

        // Periodic cell-tower congestion wave
        if (config.isWaveEnabled() && (nowMs - lastWaveAtMs) >= config.getWaveIntervalSec() * 1000L) {
            executeCongestionWave(nowMs, config.getWaveDropRatioPct(), topo);
        }

        double dropProbPerSec = 1.0 / Math.max(10.0, config.getMtbfSec());
        double flapShare = config.getFlapProbabilityPct() / 100.0;

        for (DeviceLedger l : ledgers.values()) {
            if (!isEligibleForChaos(l, topo)) {
                continue;
            }
            switch (l.phase) {
                case CHAOS_OFFLINE, CHAOS_BLACKHOLE -> {
                    if (l.nextTransitionAtMs > 0 && nowMs >= l.nextTransitionAtMs && remainingReconnects > 0) {
                        recoverDevice(l);
                        remainingReconnects--;
                    }
                }
                case FLAPPING -> {
                    if (l.nextTransitionAtMs > 0 && nowMs >= l.nextTransitionAtMs) {
                        if (l.remainingFlaps > 0) {
                            // Alternate quick drop / recover every 3..6s
                            boolean currentlyUp = isEffectivelyOnline(l, topo);
                            if (currentlyUp) {
                                dropDevice(l, DisconnectMode.ABRUPT_RST, false);
                            } else if (remainingReconnects > 0) {
                                recoverDeviceRaw(l);
                                remainingReconnects--;
                            }
                            l.remainingFlaps--;
                            l.nextTransitionAtMs = nowMs + rng.nextLong(3000L, 6500L);
                        } else if (remainingReconnects > 0) {
                            recoverDevice(l);
                            remainingReconnects--;
                        }
                    }
                }
                case ONLINE -> {
                    if (isEffectivelyOnline(l, topo) && rng.nextDouble() < dropProbPerSec) {
                        if (rng.nextDouble() < flapShare) {
                            l.phase = DeviceChaosPhase.FLAPPING;
                            l.flapCount++;
                            l.dropCount++;
                            l.remainingFlaps = rng.nextInt(3, 7);
                            dropDevice(l, DisconnectMode.ABRUPT_RST, false);
                            l.nextTransitionAtMs = nowMs + rng.nextLong(3000L, 6000L);
                        } else {
                            DisconnectMode dm = pickDisconnectMode(l.deviceType);
                            dropDevice(l, dm, true);
                            long durationMs = sampleDurationMs(config.getMttrSec());
                            l.nextTransitionAtMs = nowMs + durationMs;
                        }
                    }
                }
                case MANUAL_OFFLINE -> {
                    // Respect user manual offline
                }
            }
        }
    }

    private void runTargetSlaTick(long nowMs, int reconnectBudget, TopologySnapshot topo) {
        List<DeviceLedger> eligible = new ArrayList<>();
        List<DeviceLedger> currentlyOnline = new ArrayList<>();
        List<DeviceLedger> chaosDropped = new ArrayList<>();

        for (DeviceLedger l : ledgers.values()) {
            if (!isEligibleForChaos(l, topo)) {
                continue;
            }
            eligible.add(l);
            if (l.phase == DeviceChaosPhase.CHAOS_OFFLINE || l.phase == DeviceChaosPhase.CHAOS_BLACKHOLE) {
                chaosDropped.add(l);
            } else if (isEffectivelyOnline(l, topo)) {
                currentlyOnline.add(l);
            }
        }
        if (eligible.isEmpty()) {
            return;
        }

        int desiredOnline = (int) Math.round(eligible.size() * (config.getTargetOnlineRatePct() / 100.0));
        int currentOnlineCount = currentlyOnline.size();
        int remainingReconnects = reconnectBudget;

        if (currentOnlineCount > desiredOnline) {
            int needDrop = currentOnlineCount - desiredOnline;
            Collections.shuffle(currentlyOnline);
            int dropped = 0;
            for (DeviceLedger l : currentlyOnline) {
                if (dropped >= needDrop) break;
                DisconnectMode dm = pickDisconnectMode(l.deviceType);
                dropDevice(l, dm, true);
                l.nextTransitionAtMs = nowMs + sampleDurationMs(Math.max(20, config.getMttrSec()));
                dropped++;
            }
        } else if (currentOnlineCount < desiredOnline && !chaosDropped.isEmpty()) {
            int needRecover = Math.min(desiredOnline - currentOnlineCount, remainingReconnects);
            chaosDropped.sort(Comparator.comparingLong(a -> a.nextTransitionAtMs));
            for (int i = 0; i < Math.min(needRecover, chaosDropped.size()); i++) {
                recoverDevice(chaosDropped.get(i));
                remainingReconnects--;
            }
        } else if (config.getChurnRatePerMinPct() > 0 && !currentlyOnline.isEmpty() && !chaosDropped.isEmpty() && remainingReconnects > 0) {
            // Steady-state churn: rotate devices so online rate stays constant while individual meters cycle
            double churnProb = (eligible.size() * (config.getChurnRatePerMinPct() / 100.0)) / 60.0;
            if (ThreadLocalRandom.current().nextDouble() < churnProb) {
                chaosDropped.sort(Comparator.comparingLong(a -> a.nextTransitionAtMs));
                DeviceLedger toRecover = chaosDropped.get(0);
                DeviceLedger toDrop = currentlyOnline.get(ThreadLocalRandom.current().nextInt(currentlyOnline.size()));
                recoverDevice(toRecover);
                DisconnectMode dm = pickDisconnectMode(toDrop.deviceType);
                dropDevice(toDrop, dm, true);
                toDrop.nextTransitionAtMs = nowMs + sampleDurationMs(Math.max(20, config.getMttrSec()));
            }
        }
    }

    private void executeCongestionWave(long nowMs, int ratioPct) {
        executeCongestionWave(nowMs, ratioPct, captureTopology());
    }

    private void executeCongestionWave(long nowMs, int ratioPct, TopologySnapshot topo) {
        lastWaveAtMs = nowMs;
        List<DeviceLedger> candidates = new ArrayList<>();
        for (DeviceLedger l : ledgers.values()) {
            if (isEligibleForChaos(l, topo) && l.phase == DeviceChaosPhase.ONLINE && isEffectivelyOnline(l, topo)) {
                candidates.add(l);
            }
        }
        if (candidates.isEmpty()) {
            return;
        }
        Collections.shuffle(candidates);
        int dropCount = Math.max(1, (int) Math.round(candidates.size() * (ratioPct / 100.0)));
        int actualDropped = 0;
        for (int i = 0; i < Math.min(dropCount, candidates.size()); i++) {
            DeviceLedger l = candidates.get(i);
            DisconnectMode dm = pickDisconnectMode(l.deviceType);
            dropDevice(l, dm, true);
            l.nextTransitionAtMs = nowMs + sampleDurationMs(Math.max(15, config.getMttrSec()));
            actualDropped++;
        }
        waveCount++;
        eventBroadcaster.recordAndBroadcastLog(null, null, "SYS", "WARN", "📡",
                String.format("Cell-tower congestion wave #%d: dropped %d/%d eligible devices (%d%%)",
                        waveCount, actualDropped, candidates.size(), ratioPct), null);
    }

    private void dropDevice(DeviceLedger l, DisconnectMode dm, boolean countAsDrop) {
        l.appliedDisconnectMode = dm;
        if (countAsDrop) {
            l.dropCount++;
        }
        if ("PLC_CHILD".equals(l.deviceType)) {
            l.phase = DeviceChaosPhase.CHAOS_OFFLINE;
            dcuTopologyService.chaosSetPlcChildOnline(l.parentDcuId, l.logicalAddr, false);
            return;
        }
        if (dm == DisconnectMode.SILENT_BLACKHOLE) {
            l.phase = DeviceChaosPhase.CHAOS_BLACKHOLE;
            if ("DIRECT_METER".equals(l.deviceType)) {
                meterManager.chaosSetBlackhole(l.deviceId, true);
            } else if ("DCU".equals(l.deviceType)) {
                dcuTopologyService.chaosDcuSetBlackhole(l.deviceId, true);
            }
        } else {
            l.phase = DeviceChaosPhase.CHAOS_OFFLINE;
            boolean abrupt = (dm == DisconnectMode.ABRUPT_RST);
            if ("DIRECT_METER".equals(l.deviceType)) {
                meterManager.chaosDisconnect(l.deviceId, abrupt);
            } else if ("DCU".equals(l.deviceType)) {
                dcuTopologyService.chaosDcuDisconnect(l.deviceId, abrupt);
            }
        }
    }

    private void recoverDevice(DeviceLedger l) {
        l.phase = DeviceChaosPhase.ONLINE;
        l.nextTransitionAtMs = 0L;
        l.remainingFlaps = 0;
        recoverDeviceRaw(l);
    }

    private void recoverDeviceRaw(DeviceLedger l) {
        if ("PLC_CHILD".equals(l.deviceType)) {
            dcuTopologyService.chaosSetPlcChildOnline(l.parentDcuId, l.logicalAddr, true);
        } else if ("DIRECT_METER".equals(l.deviceType)) {
            meterManager.chaosOnline(l.deviceId);
        } else if ("DCU".equals(l.deviceType)) {
            dcuTopologyService.chaosDcuOnline(l.deviceId);
        }
    }

    private void recoverAllChaosDevices() {
        for (DeviceLedger l : ledgers.values()) {
            if (l.phase == DeviceChaosPhase.CHAOS_OFFLINE
                    || l.phase == DeviceChaosPhase.CHAOS_BLACKHOLE
                    || l.phase == DeviceChaosPhase.FLAPPING) {
                recoverDevice(l);
            }
        }
    }

    private void applyImpairments(int delayMs, double lossProb, boolean suppressAutoReconnect) {
        meterManager.chaosSetAllImpairment(delayMs, lossProb, suppressAutoReconnect);
        dcuTopologyService.chaosSetAllImpairment(delayMs, lossProb, suppressAutoReconnect);
    }

    private record TopologySnapshot(
            Map<String, MeterManager.ChaosMeterTarget> directMap,
            Map<String, DcuTopologyService.ChaosDcuTarget> dcuMap,
            Map<String, DcuTopologyService.ChaosPlcChildTarget> plcMap
    ) {}

    private TopologySnapshot captureTopology() {
        Map<String, MeterManager.ChaosMeterTarget> directMap = new HashMap<>();
        for (var m : meterManager.listChaosTargets()) {
            directMap.put(m.logicalAddr(), m);
        }
        Map<String, DcuTopologyService.ChaosDcuTarget> dcuMap = new HashMap<>();
        Map<String, DcuTopologyService.ChaosPlcChildTarget> plcMap = new HashMap<>();
        for (var d : dcuTopologyService.listChaosTargets()) {
            dcuMap.put(d.logicalAddr(), d);
            for (var c : d.children()) {
                plcMap.put(c.meterAddr(), c);
            }
        }
        return new TopologySnapshot(directMap, dcuMap, plcMap);
    }

    private boolean isEligibleForChaos(DeviceLedger l, TopologySnapshot topo) {
        if (pinnedAddrs.contains(l.logicalAddr)
                || manualOfflineAddrs.contains(l.logicalAddr)
                || l.phase == DeviceChaosPhase.MANUAL_OFFLINE) {
            return false;
        }
        return switch (l.deviceType) {
            case "DIRECT_METER" -> {
                var t = topo.directMap().get(l.logicalAddr);
                yield config.isIncludeDirectMeters() && t != null && t.outbound();
            }
            case "DCU" -> {
                var d = topo.dcuMap().get(l.logicalAddr);
                yield config.isIncludeDcus() && d != null && d.outbound();
            }
            case "PLC_CHILD" -> config.isIncludePlcChildren();
            default -> false;
        };
    }

    private boolean isEffectivelyOnline(DeviceLedger l, TopologySnapshot topo) {
        return switch (l.deviceType) {
            case "DIRECT_METER" -> {
                var t = topo.directMap().get(l.logicalAddr);
                yield t != null && t.status() == ConnectionStatus.ONLINE && !t.blackhole();
            }
            case "DCU" -> {
                var d = topo.dcuMap().get(l.logicalAddr);
                yield d != null && d.status() == ConnectionStatus.ONLINE && !d.blackhole();
            }
            case "PLC_CHILD" -> {
                var c = topo.plcMap().get(l.logicalAddr);
                var d = l.parentDcuAddr != null ? topo.dcuMap().get(l.parentDcuAddr) : null;
                boolean dcuPathUp = d == null || !d.outbound() || (d.status() == ConnectionStatus.ONLINE && !d.blackhole());
                yield c != null && c.online() && dcuPathUp;
            }
            default -> false;
        };
    }

    private void syncLedgersFromTopology(TopologySnapshot topo) {
        Set<String> seen = new HashSet<>();
        for (var m : topo.directMap().values()) {
            seen.add(m.logicalAddr());
            DeviceLedger l = ledgers.computeIfAbsent(m.logicalAddr(),
                    k -> new DeviceLedger(m.logicalAddr(), "DIRECT_METER", m.id(), null, null));
            l.deviceId = m.id();
            boolean activeConn = m.status() == ConnectionStatus.ONLINE || m.status() == ConnectionStatus.CONNECTING;
            if (activeConn && l.phase == DeviceChaosPhase.MANUAL_OFFLINE) {
                manualOfflineAddrs.remove(m.logicalAddr());
                l.phase = DeviceChaosPhase.ONLINE;
            } else if (!activeConn && m.outbound() && l.phase == DeviceChaosPhase.ONLINE) {
                // Initially unconnected (autoOnline=false) or manually offline meters must not skew TARGET_SLA denominator
                manualOfflineAddrs.add(m.logicalAddr());
                l.phase = DeviceChaosPhase.MANUAL_OFFLINE;
            } else if (manualOfflineAddrs.contains(m.logicalAddr())) {
                l.phase = DeviceChaosPhase.MANUAL_OFFLINE;
            }
        }
        for (var d : topo.dcuMap().values()) {
            seen.add(d.logicalAddr());
            DeviceLedger dl = ledgers.computeIfAbsent(d.logicalAddr(),
                    k -> new DeviceLedger(d.logicalAddr(), "DCU", d.dcuId(), null, null));
            dl.deviceId = d.dcuId();
            boolean activeConn = d.status() == ConnectionStatus.ONLINE || d.status() == ConnectionStatus.CONNECTING;
            if (activeConn && dl.phase == DeviceChaosPhase.MANUAL_OFFLINE) {
                manualOfflineAddrs.remove(d.logicalAddr());
                dl.phase = DeviceChaosPhase.ONLINE;
            } else if (!activeConn && d.outbound() && dl.phase == DeviceChaosPhase.ONLINE) {
                manualOfflineAddrs.add(d.logicalAddr());
                dl.phase = DeviceChaosPhase.MANUAL_OFFLINE;
            } else if (manualOfflineAddrs.contains(d.logicalAddr())) {
                dl.phase = DeviceChaosPhase.MANUAL_OFFLINE;
            }
            for (var c : d.children()) {
                seen.add(c.meterAddr());
                DeviceLedger cl = ledgers.computeIfAbsent(c.meterAddr(),
                        k -> new DeviceLedger(c.meterAddr(), "PLC_CHILD", c.meterAddr(), d.dcuId(), d.logicalAddr()));
                cl.parentDcuId = d.dcuId();
                cl.parentDcuAddr = d.logicalAddr();
                if (c.online() && cl.phase == DeviceChaosPhase.MANUAL_OFFLINE) {
                    manualOfflineAddrs.remove(c.meterAddr());
                    cl.phase = DeviceChaosPhase.ONLINE;
                } else if (!c.online() && cl.phase == DeviceChaosPhase.ONLINE) {
                    manualOfflineAddrs.add(c.meterAddr());
                    cl.phase = DeviceChaosPhase.MANUAL_OFFLINE;
                } else if (manualOfflineAddrs.contains(c.meterAddr())) {
                    cl.phase = DeviceChaosPhase.MANUAL_OFFLINE;
                }
            }
        }
        ledgers.keySet().removeIf(k -> !seen.contains(k));
    }

    private void accrueSlaLedger(double deltaVirtualSec, TopologySnapshot topo) {
        if (deltaVirtualSec <= 0.0) return;
        for (DeviceLedger l : ledgers.values()) {
            l.observedSec += deltaVirtualSec;
            if (isEffectivelyOnline(l, topo)) {
                l.onlineSec += deltaVirtualSec;
            }
        }
    }

    private CategoryStats buildCategoryStats(String type, TopologySnapshot topo) {
        int total = 0;
        int online = 0;
        int chaosOff = 0;
        int blackhole = 0;
        int manualOff = 0;
        double obsSec = 0.0;
        double onSec = 0.0;

        for (DeviceLedger l : ledgers.values()) {
            if (!type.equals(l.deviceType)) continue;
            total++;
            obsSec += l.observedSec;
            onSec += l.onlineSec;
            boolean up = isEffectivelyOnline(l, topo);
            if (up) {
                online++;
            } else if (l.phase == DeviceChaosPhase.CHAOS_BLACKHOLE) {
                blackhole++;
            } else if (l.phase == DeviceChaosPhase.CHAOS_OFFLINE || l.phase == DeviceChaosPhase.FLAPPING) {
                chaosOff++;
            } else {
                manualOff++;
            }
        }
        double instant = total > 0 ? round2((online * 100.0) / total) : 100.0;
        double sla = obsSec > 0.0 ? round2((onSec / obsSec) * 100.0) : instant;
        return new CategoryStats(total, online, chaosOff, blackhole, manualOff, instant, sla);
    }

    private DisconnectMode pickDisconnectMode(String deviceType) {
        if ("PLC_CHILD".equals(deviceType)) {
            return DisconnectMode.ABRUPT_RST;
        }
        DisconnectMode configured = config.getDisconnectMode();
        if (configured != DisconnectMode.MIXED) {
            return configured;
        }
        double r = ThreadLocalRandom.current().nextDouble();
        if (r < 0.50) return DisconnectMode.ABRUPT_RST;
        if (r < 0.85) return DisconnectMode.SILENT_BLACKHOLE;
        return DisconnectMode.GRACEFUL_FIN;
    }

    private static long sampleDurationMs(int meanSec) {
        double factor = 0.6 + ThreadLocalRandom.current().nextDouble() * 0.8; // 0.6x .. 1.4x
        return Math.max(5000L, Math.round(meanSec * 1000.0 * factor));
    }

    private static double clamp(double val, double min, double max) {
        return Math.max(min, Math.min(max, val));
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static String csvEscape(String s) {
        if (s == null) return "";
        if (s.contains(",") || s.contains("\"") || s.contains("\n")) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }
}
