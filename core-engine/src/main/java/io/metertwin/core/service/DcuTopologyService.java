package io.metertwin.core.service;

import io.metertwin.core.channel.InboundTcpServer;
import io.metertwin.core.channel.OutboundTcpClient;
import io.metertwin.core.config.PresetTemplateRegistry;
import io.metertwin.core.model.ChannelConfig;
import io.metertwin.core.model.ChannelMode;
import io.metertwin.core.model.DcuConfig;
import io.metertwin.core.model.DcuView;
import io.metertwin.core.model.MeterPersona;
import io.metertwin.core.model.MeterProfile;
import io.metertwin.core.model.VirtualMeterConfig;
import io.metertwin.core.model.VirtualMeterRuntime;
import io.metertwin.core.protocol.dlms.DlmsGatewayRouter;
import io.metertwin.core.protocol.dlms.DlmsSapGatewayRouter;
import io.metertwin.core.protocol.dlms.VirtualDlmsServer;
import io.metertwin.core.sim.LoadTestService;
import io.metertwin.core.sim.MeterSimulationService;
import io.metertwin.core.sim.ProfileDataService;
import io.metertwin.core.spi.ProtocolSession;
import io.metertwin.core.storage.DcuRepository;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
@DependsOn("meterManager")
@RequiredArgsConstructor
public class DcuTopologyService {

    private final DcuRepository dcuRepository;
    private final MeterManager meterManager;
    private final PresetTemplateRegistry templateRegistry;
    private final MeterSimulationService simulationService;
    private final ProfileDataService profileDataService;
    private final EventBroadcaster eventBroadcaster;
    private final LoadTestService loadTestService;

    private final Map<String, DcuInstance> dcus = new ConcurrentHashMap<>();
    private volatile java.util.function.BiConsumer<String, Boolean> manualOnlineListener;

    public void setManualOnlineListener(java.util.function.BiConsumer<String, Boolean> listener) {
        this.manualOnlineListener = listener;
    }

    @PostConstruct
    public void init() {
        meterManager.setAuxiliaryRouteResolver(this::resolveInboundDcu);
        List<DcuConfig> loaded = dcuRepository.findAll();
        if (loaded.isEmpty()) {
            loaded = seedDemoDcus();
        }
        for (DcuConfig cfg : loaded) {
            if (cfg.getProfile() == null) {
                cfg.setProfile(templateRegistry.getOrDefault("STD_NONE"));
            }
            registerDcu(cfg, null);
        }
    }

    @PreDestroy
    public void shutdown() {
        for (DcuInstance inst : dcus.values()) {
            inst.client.disconnect(true);
        }
    }

    private List<DcuConfig> seedDemoDcus() {
        MeterProfile dcuProfile = templateRegistry.getOrDefault("STD_NONE");
        dcuProfile.setServerSap(10);

        MeterProfile c1Prof = templateRegistry.getOrDefault("STD_NONE");
        c1Prof.setServerSap(11);
        MeterProfile c2Prof = templateRegistry.getOrDefault("STD_LLS");
        c2Prof.setServerSap(12);

        DcuConfig demo = DcuConfig.builder()
                .id("dcu-demo-001")
                .logicalAddr("DCU-90001")
                .name("Demo PLC Concentrator #1")
                .channelId(MeterManager.DEFAULT_LOCAL_CHANNEL_ID)
                .gatewayMode("WRAPPER_E6_E7")
                .profile(dcuProfile)
                .children(new ArrayList<>(List.of(
                        DcuConfig.ChildNode.builder()
                                .meterAddr("200000001")
                                .routeKey("200000001")
                                .modelName("1P-PLC Rooftop PV")
                                .profile(c1Prof)
                                .build(),
                        DcuConfig.ChildNode.builder()
                                .meterAddr("200000002")
                                .routeKey("200000002")
                                .modelName("3P-PLC Commercial")
                                .profile(c2Prof)
                                .build()
                )))
                .build();
        dcuRepository.upsert(demo);
        simulationService.setPersona("200000001", MeterPersona.RESIDENTIAL_PV);
        simulationService.setPersona("200000002", MeterPersona.COMMERCIAL);
        return List.of(demo);
    }

    public List<DcuView> listDcus() {
        return dcus.values().stream()
                .map(i -> DcuView.from(i.config, i.runtime))
                .sorted(Comparator.comparing(v -> v.getConfig().getLogicalAddr(), String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    public Optional<DcuConfig> findByLogicalAddr(String logicalAddr) {
        if (logicalAddr == null) return Optional.empty();
        return dcus.values().stream()
                .map(DcuInstance::config)
                .filter(c -> c.getLogicalAddr().equalsIgnoreCase(logicalAddr.trim()))
                .findFirst();
    }

    public synchronized DcuView createDcu(CreateDcuRequest req) {
        if (req.getLogicalAddr() == null || req.getLogicalAddr().isBlank()) {
            throw new IllegalArgumentException("DCU logicalAddr is required");
        }
        String addr = req.getLogicalAddr().trim();
        ensureUniqueAddr(addr, null);
        String channelId = (req.getChannelId() == null || req.getChannelId().isBlank())
                ? MeterManager.DEFAULT_LOCAL_CHANNEL_ID
                : req.getChannelId();
        meterManager.requireChannel(channelId);

        MeterProfile profile = req.getProfile() != null
                ? req.getProfile().copy()
                : templateRegistry.getOrDefault(req.getTemplateId() != null ? req.getTemplateId() : "STD_NONE");
        if (profile.getServerSap() <= 1) {
            profile.setServerSap(10);
        }

        DcuConfig cfg = DcuConfig.builder()
                .id(req.getId() != null && !req.getId().isBlank() ? req.getId() : "dcu-" + UUID.randomUUID().toString().substring(0, 8))
                .logicalAddr(addr)
                .name(req.getName() != null && !req.getName().isBlank() ? req.getName().trim() : "DCU-" + addr)
                .channelId(channelId)
                .gatewayMode(normalizeGatewayMode(req.getGatewayMode()))
                .profile(profile)
                .children(req.getChildren() != null ? new ArrayList<>(req.getChildren()) : new ArrayList<>())
                .build();
        normalizeChildren(cfg);
        dcuRepository.upsert(cfg);
        DcuInstance inst = registerDcu(cfg, null);
        return DcuView.from(inst.config, inst.runtime);
    }

    public synchronized DcuView updateDcu(String dcuId, CreateDcuRequest req) {
        DcuInstance existing = requireDcu(dcuId);
        existing.client.disconnect(true);
        DcuConfig cfg = existing.config;
        if (req.getLogicalAddr() != null && !req.getLogicalAddr().isBlank()) {
            ensureUniqueAddr(req.getLogicalAddr().trim(), dcuId);
            cfg.setLogicalAddr(req.getLogicalAddr().trim());
        }
        if (req.getName() != null && !req.getName().isBlank()) {
            cfg.setName(req.getName().trim());
        }
        if (req.getChannelId() != null && !req.getChannelId().isBlank()) {
            meterManager.requireChannel(req.getChannelId());
            cfg.setChannelId(req.getChannelId());
        }
        if (req.getGatewayMode() != null && !req.getGatewayMode().isBlank()) {
            cfg.setGatewayMode(normalizeGatewayMode(req.getGatewayMode()));
        }
        if (req.getProfile() != null) {
            cfg.setProfile(req.getProfile().copy());
        } else if (req.getTemplateId() != null && !req.getTemplateId().isBlank()) {
            cfg.setProfile(templateRegistry.getOrDefault(req.getTemplateId()));
        }
        if (req.getChildren() != null) {
            cfg.setChildren(new ArrayList<>(req.getChildren()));
        }
        normalizeChildren(cfg);
        dcuRepository.upsert(cfg);
        DcuInstance rebuilt = registerDcu(cfg, existing.runtime);
        return DcuView.from(rebuilt.config, rebuilt.runtime);
    }

    public synchronized DcuView addChild(String dcuId, DcuConfig.ChildNode child) {
        DcuInstance existing = requireDcu(dcuId);
        if (child == null || child.getMeterAddr() == null || child.getMeterAddr().isBlank()) {
            throw new IllegalArgumentException("Child meterAddr is required");
        }
        existing.client.disconnect(true);
        String childAddr = child.getMeterAddr().trim();
        existing.config.getChildren().removeIf(c -> childAddr.equalsIgnoreCase(c.getMeterAddr()));
        existing.config.getChildren().add(DcuConfig.ChildNode.builder()
                .meterAddr(childAddr)
                .routeKey(child.getRouteKey() != null && !child.getRouteKey().isBlank() ? child.getRouteKey().trim() : childAddr)
                .modelName(child.getModelName() != null && !child.getModelName().isBlank() ? child.getModelName() : "PLC Sub-Meter")
                .profile(child.getProfile() != null ? child.getProfile().copy() : templateRegistry.getOrDefault("STD_NONE"))
                .build());
        dcuRepository.upsert(existing.config);
        DcuInstance rebuilt = registerDcu(existing.config, existing.runtime);
        return DcuView.from(rebuilt.config, rebuilt.runtime);
    }

    public synchronized DcuView ensureDcuAndAttachChild(String dcuLogicalAddr, String channelId, DcuConfig.ChildNode child) {
        DcuConfig target = findByLogicalAddr(dcuLogicalAddr).orElse(null);
        if (target == null) {
            CreateDcuRequest req = new CreateDcuRequest();
            req.setLogicalAddr(dcuLogicalAddr);
            req.setName("DCU " + dcuLogicalAddr);
            req.setChannelId(channelId);
            req.setGatewayMode("WRAPPER_E6_E7");
            req.setChildren(List.of(child));
            return createDcu(req);
        }
        return addChild(target.getId(), child);
    }

    public synchronized DcuView removeChild(String dcuId, String meterAddr) {
        DcuInstance existing = requireDcu(dcuId);
        existing.client.disconnect(true);
        boolean removed = existing.config.getChildren().removeIf(c -> c.getMeterAddr().equalsIgnoreCase(meterAddr));
        if (!removed) {
            throw new NoSuchElementException("Child meter not found under DCU: " + meterAddr);
        }
        dcuRepository.upsert(existing.config);
        DcuInstance rebuilt = registerDcu(existing.config, existing.runtime);
        return DcuView.from(rebuilt.config, rebuilt.runtime);
    }

    public synchronized DcuView setChildrenOnline(String dcuId, List<String> meterAddrs, boolean online) {
        DcuInstance existing = requireDcu(dcuId);
        boolean applyAll = meterAddrs == null || meterAddrs.isEmpty();
        int changed = 0;
        for (DcuConfig.ChildNode child : existing.config.getChildren()) {
            if (applyAll || meterAddrs.stream().anyMatch(a -> a != null && a.equalsIgnoreCase(child.getMeterAddr()))) {
                if (manualOnlineListener != null) {
                    manualOnlineListener.accept(child.getMeterAddr(), online);
                }
                if (child.isOnline() != online) {
                    child.setOnline(online);
                    changed++;
                }
            }
        }
        if (changed > 0) {
            dcuRepository.upsert(existing.config);
            eventBroadcaster.recordAndBroadcastLog(
                    existing.config.getId(), existing.config.getLogicalAddr(), "SYS", "INFO",
                    online ? "🟢" : "⚪",
                    String.format("DCU 从表载波状态变更: %d 台置为 %s", changed, online ? "在线" : "离线"),
                    null);
        }
        return DcuView.from(existing.config, existing.runtime);
    }

    public synchronized DcuView removeChildren(String dcuId, List<String> meterAddrs) {
        DcuInstance existing = requireDcu(dcuId);
        if (meterAddrs == null || meterAddrs.isEmpty()) {
            return DcuView.from(existing.config, existing.runtime);
        }
        boolean wasOnline = existing.runtime != null
                && existing.runtime.getStatus() == io.metertwin.core.model.ConnectionStatus.ONLINE;
        existing.client.disconnect(true);
        existing.config.getChildren().removeIf(c ->
                meterAddrs.stream().anyMatch(a -> a != null && a.equalsIgnoreCase(c.getMeterAddr())));
        dcuRepository.upsert(existing.config);
        DcuInstance rebuilt = registerDcu(existing.config, existing.runtime);
        if (wasOnline) {
            ChannelConfig ch = meterManager.requireChannel(rebuilt.config.getChannelId());
            if (ch.getMode() != ChannelMode.INBOUND_SERVER) {
                rebuilt.client.connect(ch);
            }
        }
        return DcuView.from(rebuilt.config, rebuilt.runtime);
    }

    public synchronized Map<String, Object> triggerFeederStorm(String dcuId, boolean powerDown, int ratioPercent, boolean pushNow) {
        DcuInstance inst = requireDcu(dcuId);
        List<DcuConfig.ChildNode> children = inst.config.getChildren();
        int total = children.size();
        int pct = Math.max(1, Math.min(100, ratioPercent <= 0 ? 100 : ratioPercent));
        int targetCount = total == 0 ? 0 : Math.max(1, (int) Math.round(total * (pct / 100.0)));
        io.metertwin.core.model.EventPreset preset = powerDown
                ? io.metertwin.core.model.EventPreset.POWER_DOWN
                : io.metertwin.core.model.EventPreset.POWER_UP;
        io.metertwin.core.model.WorkingCondition cond = powerDown
                ? io.metertwin.core.model.WorkingCondition.LOSS_VOLTAGE
                : io.metertwin.core.model.WorkingCondition.NORMAL;

        int affected = 0;
        int pushed = 0;
        boolean dcuOnline = inst.runtime != null && inst.runtime.getStatus() == io.metertwin.core.model.ConnectionStatus.ONLINE;
        for (int i = 0; i < targetCount; i++) {
            DcuConfig.ChildNode child = children.get(i);
            simulationService.setCondition(child.getMeterAddr(), cond, null);
            child.setOnline(!powerDown);
            if (manualOnlineListener != null) {
                manualOnlineListener.accept(child.getMeterAddr(), !powerDown);
            }
            boolean sent = false;
            if (pushNow && dcuOnline) {
                long ic = inst.runtime.getInvocationCounter();
                inst.runtime.setInvocationCounter(ic + 1L);
                byte[] frame = io.metertwin.core.protocol.dlms.PushNotificationCodec.buildPushFrame(
                        child.getMeterAddr(), child.getProfile(), "DATA_NOTIFICATION",
                        preset.getLogbookObis(), preset.getEventCode(),
                        preset.getAlarmDesc1(), preset.getAlarmDesc2(), 0L,
                        new java.util.Date(io.metertwin.core.sim.VirtualClockService.currentNow().toEpochMilli()), ic);
                if (frame != null && frame.length > 0) {
                    sent = inst.client.sendPushFrame(frame, (powerDown ? "Last Gasp 掉电告警 #" : "台区复电告警 #") + child.getMeterAddr());
                    if (sent) pushed++;
                }
            }
            simulationService.triggerPresetEvent(child.getMeterAddr(), null, preset, null, null, null, false, sent, "DATA_NOTIFICATION");
            affected++;
        }
        dcuRepository.upsert(inst.config);
        eventBroadcaster.recordAndBroadcastLog(
                inst.config.getId(), inst.config.getLogicalAddr(), "SYS", powerDown ? "WARN" : "SUCCESS",
                powerDown ? "⚡" : "🔋",
                String.format("%s: 影响 %d/%d 台从表，已推送告警 %d 条",
                        powerDown ? "台区停电风暴 (Last Gasp)" : "台区复电恢复 (Power Up)",
                        affected, total, pushed),
                null);
        return Map.of(
                "ok", true,
                "dcuAddr", inst.config.getLogicalAddr(),
                "powerDown", powerDown,
                "affectedCount", affected,
                "pushedCount", pushed,
                "eventCode", preset.getEventCode()
        );
    }

    public synchronized void deleteDcu(String dcuId) {
        DcuInstance inst = dcus.remove(dcuId);
        if (inst == null) {
            throw new NoSuchElementException("DCU not found: " + dcuId);
        }
        inst.client.disconnect(true);
        dcuRepository.deleteById(dcuId);
    }

    public synchronized void clearAllDcus() {
        for (String id : new ArrayList<>(dcus.keySet())) {
            deleteDcu(id);
        }
    }

    public DcuView online(String dcuId) {
        DcuInstance inst = requireDcu(dcuId);
        ChannelConfig ch = meterManager.requireChannel(inst.config.getChannelId());
        if (ch.getMode() == ChannelMode.INBOUND_SERVER) {
            meterManager.startChannel(ch.getId());
            return DcuView.from(inst.config, inst.runtime);
        }
        if (manualOnlineListener != null) {
            manualOnlineListener.accept(inst.config.getLogicalAddr(), true);
        }
        inst.client.connect(ch);
        return DcuView.from(inst.config, inst.runtime);
    }

    public DcuView offline(String dcuId) {
        DcuInstance inst = requireDcu(dcuId);
        if (manualOnlineListener != null) {
            manualOnlineListener.accept(inst.config.getLogicalAddr(), false);
        }
        inst.client.disconnect(true);
        return DcuView.from(inst.config, inst.runtime);
    }

    public void triggerHeartbeat(String dcuId) {
        requireDcu(dcuId).client.sendHeartbeatNow();
    }

    private InboundTcpServer.MeterRouteTarget resolveInboundDcu(String channelId, Integer serverSap) {
        List<DcuInstance> list = dcus.values().stream()
                .filter(d -> channelId.equals(d.config.getChannelId()))
                .toList();
        if (list.isEmpty()) {
            return null;
        }
        if (serverSap != null) {
            for (DcuInstance d : list) {
                if (d.config.getProfile() != null && d.config.getProfile().getServerSap() == serverSap) {
                    return new InboundTcpServer.MeterRouteTarget(d.config.getId(), d.config.getLogicalAddr(), d.runtime, d.router);
                }
                if ("WRAPPER_SAP".equalsIgnoreCase(d.config.getGatewayMode())) {
                    for (DcuConfig.ChildNode c : d.config.getChildren()) {
                        if (parseSapOrNeg(c.getRouteKey(), c.getProfile()) == serverSap) {
                            return new InboundTcpServer.MeterRouteTarget(d.config.getId(), d.config.getLogicalAddr(), d.runtime, d.router);
                        }
                    }
                }
            }
        }
        DcuInstance first = list.get(0);
        return new InboundTcpServer.MeterRouteTarget(first.config.getId(), first.config.getLogicalAddr(), first.runtime, first.router);
    }

    private DcuInstance registerDcu(DcuConfig cfg, VirtualMeterRuntime existingRt) {
        normalizeChildren(cfg);
        VirtualMeterRuntime rt = existingRt != null ? existingRt : VirtualMeterRuntime.builder()
                .meterId(cfg.getId())
                .logicalAddr(cfg.getLogicalAddr())
                .build();

        VirtualDlmsServer.Listener dcuListener = new VirtualDlmsServer.Listener() {
            @Override
            public void onLog(String direction, String level, String icon, String summary, String hex) {
                eventBroadcaster.recordAndBroadcastLog(cfg.getId(), cfg.getLogicalAddr(), direction, level, icon, "[DCU] " + summary, hex);
            }

            @Override
            public void onStateChanged() {
                simulationService.markRuntimeDirty(cfg.getLogicalAddr(), rt);
            }
        };

        VirtualDlmsServer localServer = new VirtualDlmsServer(
                cfg.getLogicalAddr(), cfg.getProfile(), rt, simulationService, profileDataService, dcuListener);
        localServer.setDcuWhiteList(cfg.getChildren().stream().map(DcuConfig.ChildNode::getMeterAddr).toList());

        Map<String, ProtocolSession> childByKey = new LinkedHashMap<>();
        Map<Integer, ProtocolSession> childBySap = new LinkedHashMap<>();
        int nextFallbackSap = 11;

        for (DcuConfig.ChildNode child : cfg.getChildren()) {
            VirtualMeterRuntime childRt = VirtualMeterRuntime.builder()
                    .meterId(cfg.getId() + ":" + child.getMeterAddr())
                    .logicalAddr(child.getMeterAddr())
                    .build();
            MeterProfile childProfile = child.getProfile() != null ? child.getProfile() : templateRegistry.getOrDefault("STD_NONE");
            VirtualDlmsServer childServer = new VirtualDlmsServer(
                    child.getMeterAddr(), childProfile, childRt, simulationService, profileDataService,
                    new VirtualDlmsServer.Listener() {
                        @Override
                        public void onLog(String dir, String lvl, String icon, String sum, String hex) {
                            eventBroadcaster.recordAndBroadcastLog(cfg.getId(), child.getMeterAddr(), dir, lvl, icon, "[Child] " + sum, hex);
                        }

                        @Override
                        public void onStateChanged() {
                            simulationService.markRuntimeDirty(child.getMeterAddr(), childRt);
                        }
                    });
            ProtocolSession gatedChild = new ProtocolSession() {
                @Override
                public io.metertwin.core.spi.ProtocolFamily protocol() {
                    return childServer.protocol();
                }

                @Override
                public void resetSession() {
                    childServer.resetSession();
                }

                @Override
                public byte[] processFrame(byte[] frame) {
                    io.metertwin.core.spi.FrameReply r = processFrameWithDelay(frame);
                    return r == null ? null : r.bytes();
                }

                @Override
                public io.metertwin.core.spi.FrameReply processFrameWithDelay(byte[] frame) {
                    if (!child.isOnline()) {
                        eventBroadcaster.recordAndBroadcastLog(cfg.getId(), child.getMeterAddr(), "SYS", "WARN", "📵",
                                "[Child] 从表处于载波离线状态，已丢弃透传请求（模拟抄读超时）", null);
                        return null;
                    }
                    return childServer.processFrameWithDelay(frame);
                }

                @Override
                public java.util.Optional<byte[]> buildEventPushFrame(io.metertwin.core.spi.EventPushPayload payload) {
                    return child.isOnline() ? childServer.buildEventPushFrame(payload) : java.util.Optional.empty();
                }
            };
            childByKey.put(child.getRouteKey(), gatedChild);
            childByKey.putIfAbsent(child.getMeterAddr(), gatedChild);
            int sap = parseSapOrNeg(child.getRouteKey(), childProfile);
            if (sap <= 0) sap = nextFallbackSap++;
            childBySap.put(sap, gatedChild);
        }

        ProtocolSession router;
        if ("WRAPPER_SAP".equalsIgnoreCase(cfg.getGatewayMode())) {
            int dcuSap = cfg.getProfile() != null ? cfg.getProfile().getServerSap() : 1;
            router = new DlmsSapGatewayRouter(dcuSap, localServer, childBySap, (key, msg) ->
                    eventBroadcaster.recordAndBroadcastLog(cfg.getId(), cfg.getLogicalAddr(), "SYS", "INFO", "🔀",
                            "DCU SAP 路由 [" + key + "] " + msg, null));
        } else {
            router = new DlmsGatewayRouter(localServer, childByKey, (childAddr, msg) ->
                    eventBroadcaster.recordAndBroadcastLog(cfg.getId(), cfg.getLogicalAddr(), "SYS", "INFO", "🔀",
                            "DCU 0xE6/0xE7 路由 [" + childAddr + "] " + msg, null));
        }

        VirtualMeterConfig outboundAdapter = VirtualMeterConfig.builder()
                .id(cfg.getId())
                .logicalAddr(cfg.getLogicalAddr())
                .name(cfg.getName())
                .channelId(cfg.getChannelId())
                .templateId("DCU")
                .profile(cfg.getProfile())
                .build();

        OutboundTcpClient client = new OutboundTcpClient(
                outboundAdapter, rt, router, meterManager.getWorkerGroup(), meterManager.getScheduler(),
                new OutboundTcpClient.SessionCallbacks() {
                    @Override
                    public void onLog(String dir, String lvl, String icon, String sum, String hex) {
                        eventBroadcaster.recordAndBroadcastLog(cfg.getId(), cfg.getLogicalAddr(), dir, lvl, icon, sum, hex);
                    }

                    @Override
                    public void onStateChanged() {
                        simulationService.markRuntimeDirty(cfg.getLogicalAddr(), rt);
                    }
                });
        client.setLoadTestService(loadTestService);

        DcuInstance inst = new DcuInstance(cfg, rt, router, client);
        dcus.put(cfg.getId(), inst);
        return inst;
    }

    private static int parseSapOrNeg(String routeKey, MeterProfile profile) {
        if (routeKey != null && routeKey.matches("\\d{1,5}")) {
            int val = Integer.parseInt(routeKey);
            if (val > 0 && val <= 65535) return val;
        }
        return profile != null && profile.getServerSap() > 0 ? profile.getServerSap() : -1;
    }

    private static String normalizeGatewayMode(String raw) {
        if (raw == null || raw.isBlank()) return "WRAPPER_E6_E7";
        return "WRAPPER_SAP".equalsIgnoreCase(raw.trim()) ? "WRAPPER_SAP" : "WRAPPER_E6_E7";
    }

    private void normalizeChildren(DcuConfig cfg) {
        if (cfg.getChildren() == null) {
            cfg.setChildren(new ArrayList<>());
            return;
        }
        for (DcuConfig.ChildNode child : cfg.getChildren()) {
            if (child.getRouteKey() == null || child.getRouteKey().isBlank()) {
                child.setRouteKey(child.getMeterAddr());
            }
            if (child.getProfile() == null) {
                child.setProfile(templateRegistry.getOrDefault("STD_NONE"));
            }
        }
    }

    private void ensureUniqueAddr(String addr, String excludeId) {
        for (DcuInstance inst : dcus.values()) {
            if (!inst.config.getId().equals(excludeId) && inst.config.getLogicalAddr().equalsIgnoreCase(addr)) {
                throw new IllegalArgumentException("DCU logicalAddr already exists: " + addr);
            }
        }
    }

    private DcuInstance requireDcu(String id) {
        DcuInstance inst = id == null ? null : dcus.get(id);
        if (inst == null) {
            throw new NoSuchElementException("DCU not found: " + id);
        }
        return inst;
    }

    // ─── Network Chaos Control Hooks ───────────────────────────────────────────

    public record ChaosDcuTarget(
            String dcuId,
            String logicalAddr,
            boolean outbound,
            io.metertwin.core.model.ConnectionStatus status,
            boolean blackhole,
            List<ChaosPlcChildTarget> children
    ) {}

    public record ChaosPlcChildTarget(String dcuId, String dcuAddr, String meterAddr, boolean online) {}

    public List<ChaosDcuTarget> listChaosTargets() {
        List<ChaosDcuTarget> list = new ArrayList<>();
        for (DcuInstance inst : dcus.values()) {
            ChannelConfig ch = null;
            try {
                ch = meterManager.requireChannel(inst.config.getChannelId());
            } catch (Exception ignored) {
            }
            boolean outbound = ch != null && ch.getMode() == ChannelMode.OUTBOUND_CLIENT;
            List<ChaosPlcChildTarget> childTargets = new ArrayList<>();
            if (inst.config.getChildren() != null) {
                for (DcuConfig.ChildNode c : inst.config.getChildren()) {
                    childTargets.add(new ChaosPlcChildTarget(
                            inst.config.getId(),
                            inst.config.getLogicalAddr(),
                            c.getMeterAddr(),
                            c.isOnline()
                    ));
                }
            }
            list.add(new ChaosDcuTarget(
                    inst.config.getId(),
                    inst.config.getLogicalAddr(),
                    outbound,
                    inst.runtime.getStatus(),
                    inst.client.isSilentBlackhole(),
                    childTargets
            ));
        }
        return list;
    }

    public boolean chaosDcuOnline(String dcuId) {
        DcuInstance inst = dcus.get(dcuId);
        if (inst == null) return false;
        ChannelConfig ch = meterManager.requireChannel(inst.config.getChannelId());
        if (ch.getMode() != ChannelMode.OUTBOUND_CLIENT) return false;
        inst.client.setSilentBlackhole(false);
        if (inst.runtime.getStatus() == io.metertwin.core.model.ConnectionStatus.OFFLINE) {
            inst.client.connect(ch);
        }
        return true;
    }

    public boolean chaosDcuDisconnect(String dcuId, boolean abrupt) {
        DcuInstance inst = dcus.get(dcuId);
        if (inst == null) return false;
        if (abrupt) {
            inst.client.disconnectAbrupt();
        } else {
            inst.client.disconnectByChaos();
        }
        return true;
    }

    public boolean chaosDcuSetBlackhole(String dcuId, boolean enabled) {
        DcuInstance inst = dcus.get(dcuId);
        if (inst == null) return false;
        inst.client.setSilentBlackhole(enabled);
        return true;
    }

    public boolean chaosSetPlcChildOnline(String dcuId, String meterAddr, boolean online) {
        DcuInstance inst = dcus.get(dcuId);
        if (inst == null || inst.config.getChildren() == null) return false;
        for (DcuConfig.ChildNode c : inst.config.getChildren()) {
            if (c.getMeterAddr().equalsIgnoreCase(meterAddr)) {
                if (c.isOnline() != online) {
                    c.setOnline(online);
                    return true;
                }
                return false;
            }
        }
        return false;
    }

    public void chaosSetAllImpairment(int delayMs, double lossProb, boolean suppressAutoReconnect) {
        for (DcuInstance inst : dcus.values()) {
            inst.client.setChaosImpairment(delayMs, lossProb, suppressAutoReconnect);
        }
    }

    private record DcuInstance(
            DcuConfig config,
            VirtualMeterRuntime runtime,
            ProtocolSession router,
            OutboundTcpClient client
    ) {}

    @Data
    public static class FeederStormRequest {
        private boolean powerDown = true;
        private int ratioPercent = 100;
        private boolean pushNow = true;
    }

    @Data
    public static class ChildStatusRequest {
        private List<String> meterAddrs;
        private boolean online;
    }

    @Data
    public static class ChildBatchRemoveRequest {
        private List<String> meterAddrs;
    }

    @Data
    public static class CreateDcuRequest {
        private String id;
        private String logicalAddr;
        private String name;
        private String channelId;
        private String templateId;
        private String gatewayMode;
        private MeterProfile profile;
        private List<DcuConfig.ChildNode> children;
    }
}
