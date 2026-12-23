package io.metertwin.core.service;

import io.metertwin.core.channel.InboundTcpServer;
import io.metertwin.core.channel.OutboundTcpClient;
import io.metertwin.core.config.PresetTemplateRegistry;
import io.metertwin.core.dialect.DialectType;
import io.metertwin.core.dialect.FramingType;
import io.metertwin.core.dialect.TransportDialect;
import io.metertwin.core.dialect.TransportDialectCodec;
import io.metertwin.core.model.AuthLevel;
import io.metertwin.core.model.ChannelConfig;
import io.metertwin.core.model.ChannelMode;
import io.metertwin.core.model.ChannelView;
import io.metertwin.core.model.ConnectionStatus;
import io.metertwin.core.model.InboundRoutingMode;
import io.metertwin.core.model.LoginMode;
import io.metertwin.core.model.MeterPersona;
import io.metertwin.core.model.MeterProfile;
import io.metertwin.core.model.MeterSimSnapshot;
import io.metertwin.core.model.MeterView;
import io.metertwin.core.model.VirtualMeterConfig;
import io.metertwin.core.model.VirtualMeterRuntime;
import io.metertwin.core.protocol.dlms.VirtualDlmsServer;
import io.metertwin.core.protocol.edmi.EdmiMiniESession;
import io.metertwin.core.sim.LoadTestService;
import io.metertwin.core.sim.MeterSimulationService;
import io.metertwin.core.sim.ProfileDataService;
import io.metertwin.core.spi.EventPushProvider;
import io.metertwin.core.spi.ProtocolFamily;
import io.metertwin.core.spi.ProtocolSession;
import io.metertwin.core.storage.ChannelRepository;
import io.metertwin.core.storage.MeterRepository;
import io.metertwin.core.storage.MeterTwinStateRepository;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
@RequiredArgsConstructor
public class MeterManager implements EventPushProvider {

    public static final String DEFAULT_LOCAL_CHANNEL_ID = "ch-local-listener";
    public static final String DEFAULT_OUTBOUND_CHANNEL_ID = "ch-demo-outbound";

    private final ChannelRepository channelRepository;
    private final MeterRepository meterRepository;
    private final MeterTwinStateRepository twinStateRepository;
    private final PresetTemplateRegistry templateRegistry;
    private final EventBroadcaster eventBroadcaster;
    private final MeterSimulationService simulationService;
    private final ProfileDataService profileDataService;
    private final LoadTestService loadTestService;

    private final Map<String, ChannelConfig> channels = new ConcurrentHashMap<>();
    private final Map<String, InboundTcpServer> inboundServers = new ConcurrentHashMap<>();
    private final Map<String, MeterInstance> meters = new ConcurrentHashMap<>();
    private volatile java.util.function.BiFunction<String, Integer, InboundTcpServer.MeterRouteTarget> auxiliaryRouteResolver;
    private volatile java.util.function.BiConsumer<String, Boolean> manualOnlineListener;

    public void setAuxiliaryRouteResolver(java.util.function.BiFunction<String, Integer, InboundTcpServer.MeterRouteTarget> resolver) {
        this.auxiliaryRouteResolver = resolver;
    }

    public void setManualOnlineListener(java.util.function.BiConsumer<String, Boolean> listener) {
        this.manualOnlineListener = listener;
    }

    private final EventLoopGroup bossGroup = new NioEventLoopGroup(1);
    private final EventLoopGroup workerGroup = new NioEventLoopGroup(4);
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(4);

    @PostConstruct
    public void init() {
        List<ChannelConfig> loadedChannels = channelRepository.findAll();
        if (loadedChannels.isEmpty()) {
            loadedChannels = seedDemoChannels();
        }
        for (ChannelConfig ch : loadedChannels) {
            channels.put(ch.getId(), ch);
        }

        Map<String, MeterTwinStateRepository.MeterTwinStateRow> persistedStates = twinStateRepository.loadAll();

        List<VirtualMeterConfig> loadedMeters = meterRepository.findAll();
        if (loadedMeters.isEmpty()) {
            loadedMeters = seedDemoMeters();
        }
        for (VirtualMeterConfig cfg : loadedMeters) {
            if (cfg.getProfile() == null) {
                cfg.setProfile(templateRegistry.getOrDefault(cfg.getTemplateId()));
            }
            MeterTwinStateRepository.MeterTwinStateRow row = persistedStates.get(cfg.getLogicalAddr());
            VirtualMeterRuntime runtime = VirtualMeterRuntime.builder()
                    .meterId(cfg.getId())
                    .logicalAddr(cfg.getLogicalAddr())
                    .invocationCounter(row != null ? row.invocationCounter() : 1L)
                    .relayClosed(row == null || row.relayClosed())
                    .controlState(row == null || row.relayClosed() ? 1 : 0)
                    .timeOffsetSeconds(row != null ? row.timeOffsetSec() : 0L)
                    .build();
            registerInstance(cfg, runtime);
        }

        simulationService.setAutoAlarmPushCallback((addr, logbookObis, eventCode, alarmDesc1, summary) -> {
            MeterProfile prof = findProfileByAddr(addr);
            if (prof == null) {
                return false;
            }
            VirtualMeterRuntime rt = findRuntimeByAddr(addr);
            long ic = rt != null ? rt.getInvocationCounter() : 1L;
            if (rt != null) {
                rt.setInvocationCounter(ic + 1L);
            }
            byte[] frame = io.metertwin.core.protocol.dlms.PushNotificationCodec.buildPushFrame(
                    addr, prof, "DATA_NOTIFICATION", logbookObis, eventCode, alarmDesc1, 0L, 0L,
                    new java.util.Date(io.metertwin.core.sim.VirtualClockService.currentNow().toEpochMilli()), ic);
            return sendPushFrameByAddr(addr, frame, "预付费自动告警上报 (" + summary + ", code=" + eventCode + ")");
        });

        scheduler.scheduleAtFixedRate(this::tickActivePrepayMeters, 2, 2, TimeUnit.SECONDS);

        scheduler.schedule(() -> {
            for (ChannelConfig ch : channels.values()) {
                if (ch.getMode() == ChannelMode.INBOUND_SERVER && ch.isAutoStart()) {
                    try {
                        startChannel(ch.getId());
                    } catch (Exception e) {
                        log.warn("Auto-start failed for channel {}: {}", ch.getId(), e.getMessage());
                    }
                }
            }
            for (MeterInstance inst : meters.values()) {
                if (inst.config.isAutoOnline()) {
                    try {
                        ChannelConfig ch = channels.get(inst.config.getChannelId());
                        if (ch != null && ch.getMode() == ChannelMode.OUTBOUND_CLIENT) {
                            online(inst.config.getId());
                        }
                    } catch (Exception e) {
                        log.warn("Auto-online failed for {}: {}", inst.config.getLogicalAddr(), e.getMessage());
                    }
                }
            }
        }, 800, TimeUnit.MILLISECONDS);
    }

    private void tickActivePrepayMeters() {
        for (MeterInstance inst : meters.values()) {
            try {
                if (simulationService.tickPrepayAndLimiter(inst.config.getLogicalAddr(), inst.runtime)) {
                    eventBroadcaster.broadcastStateUpdate(viewOf(inst.config, inst.runtime));
                }
            } catch (Exception e) {
                log.debug("Prepay background tick error for {}: {}", inst.config.getLogicalAddr(), e.getMessage());
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        for (InboundTcpServer server : inboundServers.values()) {
            try {
                server.stop();
            } catch (Exception ignored) {
            }
        }
        inboundServers.clear();
        for (MeterInstance inst : meters.values()) {
            inst.client.disconnect(true);
            simulationService.markRuntimeDirty(inst.config.getLogicalAddr(), inst.runtime);
        }
        twinStateRepository.flushNow();
        scheduler.shutdownNow();
        workerGroup.shutdownGracefully(0, 2, TimeUnit.SECONDS);
        bossGroup.shutdownGracefully(0, 2, TimeUnit.SECONDS);
    }

    // ─── Channels ──────────────────────────────────────────────────────────────

    public List<ChannelView> listChannels() {
        List<ChannelView> views = new ArrayList<>();
        for (ChannelConfig cfg : channels.values()) {
            views.add(channelViewOf(cfg));
        }
        views.sort(Comparator.comparing(v -> v.getConfig().getName(), String.CASE_INSENSITIVE_ORDER));
        return views;
    }

    public ChannelConfig requireChannel(String id) {
        ChannelConfig cfg = id == null ? null : channels.get(id);
        if (cfg == null) {
            throw new NoSuchElementException("Channel not found: " + id);
        }
        return cfg;
    }

    public synchronized ChannelView saveChannel(ChannelConfig cfg) {
        if (cfg.getId() == null || cfg.getId().isBlank()) {
            cfg.setId("ch-" + UUID.randomUUID().toString().substring(0, 8));
        }
        if (cfg.getMode() == null) {
            cfg.setMode(ChannelMode.INBOUND_SERVER);
        }
        if (cfg.getProtocolFamily() == null) {
            cfg.setProtocolFamily(ProtocolFamily.DLMS_COSEM);
        }
        if (cfg.getInboundRouting() == null) {
            cfg.setInboundRouting(InboundRoutingMode.BY_SERVER_SAP_OR_DEFAULT);
        }
        if (cfg.getDialect() == null) {
            cfg.setDialect(new TransportDialect());
        }
        validateChannel(cfg);

        InboundTcpServer existingServer = inboundServers.remove(cfg.getId());
        boolean wasListening = existingServer != null && existingServer.isListening();
        if (existingServer != null) {
            existingServer.stop();
        }

        channels.put(cfg.getId(), cfg.copy());
        channelRepository.upsert(cfg);

        if (wasListening && cfg.getMode() == ChannelMode.INBOUND_SERVER) {
            startChannel(cfg.getId());
        }
        ChannelView view = channelViewOf(cfg);
        eventBroadcaster.broadcastChannelUpdate(view);
        return view;
    }

    public synchronized void deleteChannel(String id) {
        if (channels.size() <= 1) {
            throw new IllegalStateException("At least one channel configuration must remain");
        }
        requireChannel(id);
        if (meters.values().stream().anyMatch(m -> id.equals(m.config.getChannelId()))) {
            throw new IllegalStateException("Channel is still referenced by virtual meters");
        }
        InboundTcpServer server = inboundServers.remove(id);
        if (server != null) {
            server.stop();
        }
        channels.remove(id);
        channelRepository.deleteById(id);
    }

    public synchronized ChannelView startChannel(String id) {
        ChannelConfig cfg = requireChannel(id);
        if (cfg.getMode() != ChannelMode.INBOUND_SERVER) {
            throw new IllegalStateException("Only INBOUND_SERVER channels can start a TCP listener");
        }
        InboundTcpServer server = inboundServers.computeIfAbsent(id, k -> createInboundServer(cfg));
        server.start();
        eventBroadcaster.recordAndBroadcastLog(null, null, "SYS", "SUCCESS", "🟢",
                "TCP listener started on " + cfg.getHost() + ":" + server.getBoundPort() + " (" + cfg.getName() + ")", null);
        ChannelView view = channelViewOf(cfg);
        eventBroadcaster.broadcastChannelUpdate(view);
        return view;
    }

    public synchronized ChannelView stopChannel(String id) {
        ChannelConfig cfg = requireChannel(id);
        InboundTcpServer server = inboundServers.remove(id);
        if (server != null) {
            server.stop();
            eventBroadcaster.recordAndBroadcastLog(null, null, "SYS", "INFO", "⏹️",
                    "TCP listener stopped (" + cfg.getName() + ")", null);
        }
        ChannelView view = channelViewOf(cfg);
        eventBroadcaster.broadcastChannelUpdate(view);
        return view;
    }

    private InboundTcpServer createInboundServer(ChannelConfig cfg) {
        return new InboundTcpServer(
                cfg,
                bossGroup,
                workerGroup,
                scheduler,
                serverSap -> resolveInboundRoute(cfg.getId(), serverSap),
                new InboundTcpServer.ListenerCallbacks() {
                    @Override
                    public void onLog(String meterId, String logicalAddr, String direction, String level, String icon, String summary, String hex) {
                        eventBroadcaster.recordAndBroadcastLog(meterId, logicalAddr, direction, level, icon, summary, hex);
                    }

                    @Override
                    public void onStateChanged(String meterId) {
                        MeterInstance inst = meterId != null ? meters.get(meterId) : null;
                        if (inst != null) {
                            simulationService.markRuntimeDirty(inst.config.getLogicalAddr(), inst.runtime);
                            eventBroadcaster.broadcastStateUpdate(viewOf(inst.config, inst.runtime));
                        }
                    }
                },
                loadTestService
        );
    }

    public InboundTcpServer.MeterRouteTarget resolveInboundRoute(String channelId, Integer serverSap) {
        ChannelConfig ch = channels.get(channelId);
        if (ch == null) {
            return null;
        }
        List<MeterInstance> candidates = meters.values().stream()
                .filter(m -> channelId.equals(m.config.getChannelId()))
                .sorted(Comparator.comparing(m -> m.config.getLogicalAddr(), String.CASE_INSENSITIVE_ORDER))
                .toList();
        if (candidates.isEmpty()) {
            return auxiliaryRouteResolver != null ? auxiliaryRouteResolver.apply(channelId, serverSap) : null;
        }

        MeterInstance chosen = null;
        if (ch.getInboundRouting() != InboundRoutingMode.DEFAULT_ONLY && serverSap != null) {
            for (MeterInstance m : candidates) {
                MeterProfile p = m.config.getProfile();
                if (p != null && p.getServerSap() == serverSap) {
                    chosen = m;
                    break;
                }
            }
            if (chosen == null && auxiliaryRouteResolver != null) {
                InboundTcpServer.MeterRouteTarget aux = auxiliaryRouteResolver.apply(channelId, serverSap);
                if (aux != null) {
                    return aux;
                }
            }
        }
        if (chosen == null && ch.getDefaultMeterId() != null && !ch.getDefaultMeterId().isBlank()) {
            MeterInstance def = meters.get(ch.getDefaultMeterId());
            if (def != null && channelId.equals(def.config.getChannelId())) {
                chosen = def;
            }
        }
        if (chosen == null) {
            chosen = candidates.get(0);
        }
        return new InboundTcpServer.MeterRouteTarget(
                chosen.config.getId(), chosen.config.getLogicalAddr(), chosen.runtime, chosen.session);
    }

    private ChannelView channelViewOf(ChannelConfig cfg) {
        InboundTcpServer srv = inboundServers.get(cfg.getId());
        int total = 0;
        int online = 0;
        for (MeterInstance m : meters.values()) {
            if (cfg.getId().equals(m.config.getChannelId())) {
                total++;
                if (m.runtime.getStatus() == ConnectionStatus.ONLINE) {
                    online++;
                }
            }
        }
        return ChannelView.builder()
                .config(cfg.copy())
                .listening(srv != null && srv.isListening())
                .boundPort(srv != null ? srv.getBoundPort() : 0)
                .activeConnections(srv != null ? srv.getActiveConnections() : 0)
                .meterCount(total)
                .onlineMeterCount(online)
                .lastError(srv != null ? srv.getLastError() : null)
                .build();
    }

    // ─── Templates & Meters ────────────────────────────────────────────────────

    public Collection<MeterProfile> listTemplates() {
        return templateRegistry.listAll();
    }

    public List<MeterView> listMeters() {
        List<MeterView> views = new ArrayList<>();
        for (MeterInstance inst : meters.values()) {
            views.add(viewOf(inst.config, inst.runtime));
        }
        views.sort(Comparator.comparing(v -> v.getConfig().getLogicalAddr(), String.CASE_INSENSITIVE_ORDER));
        return views;
    }

    public VirtualMeterRuntime findRuntimeByAddr(String logicalAddr) {
        if (logicalAddr == null) {
            return null;
        }
        for (MeterInstance inst : meters.values()) {
            if (logicalAddr.equalsIgnoreCase(inst.config.getLogicalAddr())) {
                return inst.runtime;
            }
        }
        return null;
    }

    public record PagedMetersResponse(
            int total,
            int onlineTotal,
            int offlineTotal,
            int filteredTotal,
            int page,
            int size,
            List<MeterView> items
    ) {}

    public PagedMetersResponse listMetersPaged(
            int page, int size, String status, String q,
            String channelId, String persona, String condition, String sort) {
        int safeSize = Math.max(1, Math.min(size, 500));
        List<MeterView> all = new ArrayList<>(meters.size());
        int onlineCount = 0;
        for (MeterInstance inst : meters.values()) {
            boolean isOn = inst.runtime.getStatus() == ConnectionStatus.ONLINE;
            if (isOn) onlineCount++;
            all.add(summaryViewOf(inst.config, inst.runtime));
        }
        String query = q != null ? q.trim().toLowerCase() : "";
        List<MeterView> filtered = all.stream().filter(m -> {
            boolean isOn = m.getRuntime().getStatus() == ConnectionStatus.ONLINE;
            if ("ONLINE".equalsIgnoreCase(status) && !isOn) return false;
            if ("OFFLINE".equalsIgnoreCase(status) && isOn) return false;
            if (channelId != null && !channelId.isBlank() && !"ALL".equalsIgnoreCase(channelId)
                    && !channelId.equals(m.getConfig().getChannelId())) return false;
            if (persona != null && !persona.isBlank() && !"ALL".equalsIgnoreCase(persona)
                    && (m.getSim() == null || m.getSim().getPersona() == null || !persona.equalsIgnoreCase(m.getSim().getPersona().name()))) return false;
            if (condition != null && !condition.isBlank() && !"ALL".equalsIgnoreCase(condition)
                    && (m.getSim() == null || m.getSim().getCondition() == null || !condition.equalsIgnoreCase(m.getSim().getCondition().name()))) return false;
            if (!query.isEmpty()) {
                String hay = (m.getConfig().getLogicalAddr() + " " + m.getConfig().getName() + " " + m.getConfig().getTemplateId()).toLowerCase();
                if (!hay.contains(query)) return false;
            }
            return true;
        }).sorted((a, b) -> {
            if ("energy".equalsIgnoreCase(sort)) {
                return Double.compare(b.getSim() != null ? b.getSim().getImpActiveTotal() : 0, a.getSim() != null ? a.getSim().getImpActiveTotal() : 0);
            }
            if ("power".equalsIgnoreCase(sort)) {
                return Double.compare(b.getSim() != null ? b.getSim().getActivePowerTotal() : 0, a.getSim() != null ? a.getSim().getActivePowerTotal() : 0);
            }
            if ("addr".equalsIgnoreCase(sort)) {
                return a.getConfig().getLogicalAddr().compareToIgnoreCase(b.getConfig().getLogicalAddr());
            }
            int ao = a.getRuntime().getStatus() == ConnectionStatus.ONLINE ? 1 : 0;
            int bo = b.getRuntime().getStatus() == ConnectionStatus.ONLINE ? 1 : 0;
            if (ao != bo) return Integer.compare(bo, ao);
            return a.getConfig().getLogicalAddr().compareToIgnoreCase(b.getConfig().getLogicalAddr());
        }).toList();

        int totalPages = Math.max(1, (int) Math.ceil((double) filtered.size() / safeSize));
        int safePage = Math.max(1, Math.min(page, totalPages));
        int from = (safePage - 1) * safeSize;
        int to = Math.min(filtered.size(), from + safeSize);
        List<MeterView> slice = from < filtered.size() ? filtered.subList(from, to) : List.of();
        return new PagedMetersResponse(all.size(), onlineCount, all.size() - onlineCount, filtered.size(), safePage, safeSize, slice);
    }

    private MeterView summaryViewOf(VirtualMeterConfig cfg, VirtualMeterRuntime rt) {
        MeterSimSnapshot full = simulationService.getSnapshot(cfg.getLogicalAddr(), rt);
        MeterSimSnapshot lean = MeterSimSnapshot.builder()
                .logicalAddr(full.getLogicalAddr())
                .persona(full.getPersona())
                .personaLabel(full.getPersonaLabel())
                .phases(full.getPhases())
                .condition(full.getCondition())
                .conditionLabel(full.getConditionLabel())
                .impActiveTotal(full.getImpActiveTotal())
                .activePowerTotal(full.getActivePowerTotal())
                .activeItemFaultCount(full.getActiveItemFaultCount())
                .eventCount(full.getEventCount())
                .build();
        return MeterView.from(cfg, rt, lean);
    }

    public void broadcastMeterByAddr(String logicalAddr) {
        if (logicalAddr == null) {
            return;
        }
        for (MeterInstance inst : meters.values()) {
            if (logicalAddr.equalsIgnoreCase(inst.config.getLogicalAddr())) {
                simulationService.markRuntimeDirty(inst.config.getLogicalAddr(), inst.runtime);
                eventBroadcaster.broadcastStateUpdate(viewOf(inst.config, inst.runtime));
                return;
            }
        }
    }

    public MeterProfile findProfileByAddr(String logicalAddr) {
        if (logicalAddr == null) {
            return null;
        }
        for (MeterInstance inst : meters.values()) {
            if (logicalAddr.equalsIgnoreCase(inst.config.getLogicalAddr())) {
                return inst.config.getProfile();
            }
        }
        return null;
    }

    @Override
    public boolean sendPushFrameByAddr(String logicalAddr, byte[] frame, String summary) {
        if (logicalAddr == null || frame == null || frame.length == 0) {
            return false;
        }
        for (MeterInstance inst : meters.values()) {
            if (logicalAddr.equalsIgnoreCase(inst.config.getLogicalAddr())) {
                return inst.client.sendPushFrame(frame, summary);
            }
        }
        return false;
    }

    public synchronized MeterView createMeter(CreateMeterRequest req) {
        String addr = req.getLogicalAddr().trim();
        boolean duplicate = meters.values().stream()
                .anyMatch(m -> m.config.getLogicalAddr().equalsIgnoreCase(addr));
        if (duplicate) {
            throw new IllegalArgumentException("Meter address already exists: " + addr);
        }
        String templateId = (req.getTemplateId() != null && !req.getTemplateId().isBlank())
                ? req.getTemplateId() : "STD_LLS";
        MeterProfile template = requireTemplate(templateId);
        MeterProfile profile = req.getProfile() != null ? req.getProfile().copy() : template;
        profile.setTemplateId(templateId);
        if (profile.getProtocolFamily() == null) {
            profile.setProtocolFamily(template.getProtocolFamily());
        }

        String channelId = (req.getChannelId() != null && !req.getChannelId().isBlank())
                ? req.getChannelId()
                : channels.keySet().stream().findFirst().orElseThrow(() -> new IllegalStateException("No channels available"));
        ChannelConfig ch = requireChannel(channelId);
        validateProfile(addr, profile, ch);

        VirtualMeterConfig cfg = VirtualMeterConfig.builder()
                .id("meter-" + UUID.randomUUID().toString().substring(0, 8))
                .logicalAddr(addr)
                .name(req.getName() != null ? req.getName().trim() : "")
                .channelId(channelId)
                .templateId(templateId)
                .autoOnline(req.isAutoOnline())
                .profile(profile)
                .build();

        MeterInstance inst = registerInstance(cfg, null);
        meterRepository.upsert(cfg);
        MeterView view = viewOf(inst.config, inst.runtime);
        eventBroadcaster.broadcastStateUpdate(view);
        if (cfg.isAutoOnline() && ch.getMode() == ChannelMode.OUTBOUND_CLIENT) {
            online(cfg.getId());
        }
        return view;
    }

    public synchronized List<MeterView> batchCreateMeters(BatchCreateRequest req) {
        int count = req.getCount();
        if (req.getStartNum() > Long.MAX_VALUE - count + 1) {
            throw new IllegalArgumentException("Batch start number is too large");
        }
        int padWidth = Math.max(req.getPadWidth(), 0);
        String prefix = req.getPrefix() != null ? req.getPrefix() : "";
        List<MeterView> created = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            long num = req.getStartNum() + i;
            String numStr = padWidth > 0 ? String.format(Locale.ROOT, "%0" + padWidth + "d", num) : String.valueOf(num);
            String addr = prefix + numStr;
            boolean exists = meters.values().stream()
                    .anyMatch(m -> m.config.getLogicalAddr().equalsIgnoreCase(addr));
            if (exists) {
                continue;
            }
            CreateMeterRequest single = new CreateMeterRequest();
            single.setLogicalAddr(addr);
            single.setName(req.getNamePrefix() != null ? req.getNamePrefix() + numStr : "");
            single.setChannelId(req.getChannelId());
            single.setTemplateId(req.getTemplateId());
            single.setAutoOnline(req.isAutoOnline());
            created.add(createMeter(single));
        }
        return created;
    }

    public synchronized MeterView updateMeter(String id, UpdateMeterRequest req) {
        MeterInstance existing = requireMeter(id);
        VirtualMeterConfig old = existing.config;
        String channelId = req.getChannelId() == null ? old.getChannelId() : req.getChannelId();
        ChannelConfig ch = requireChannel(channelId);
        String templateId = req.getTemplateId() == null ? old.getTemplateId() : req.getTemplateId();
        MeterProfile template = requireTemplate(templateId);
        MeterProfile profile = req.getProfile() != null
                ? req.getProfile().copy()
                : (templateId.equals(old.getTemplateId()) ? old.getProfile().copy() : template);
        profile.setTemplateId(templateId);
        if (profile.getProtocolFamily() == null) {
            profile.setProtocolFamily(template.getProtocolFamily());
        }
        validateProfile(old.getLogicalAddr(), profile, ch);

        VirtualMeterConfig cfg = VirtualMeterConfig.builder()
                .id(id)
                .logicalAddr(old.getLogicalAddr())
                .channelId(channelId)
                .name(req.getName() == null ? old.getName() : req.getName().trim())
                .templateId(templateId)
                .profile(profile)
                .autoOnline(req.getAutoOnline() == null ? old.isAutoOnline() : req.getAutoOnline())
                .build();

        boolean wasOnline = existing.client.isConnectionRequested();
        existing.client.disconnect(true);

        MeterInstance rebuilt = buildInstance(cfg, existing.runtime);
        meters.put(id, rebuilt);
        meterRepository.upsert(cfg);

        MeterView view = viewOf(rebuilt.config, rebuilt.runtime);
        eventBroadcaster.broadcastStateUpdate(view);
        if (wasOnline && ch.getMode() == ChannelMode.OUTBOUND_CLIENT) {
            online(id);
        }
        return view;
    }

    public synchronized void deleteMeter(String id) {
        MeterInstance removed = requireMeter(id);
        meters.remove(id);
        removed.client.disconnect(true);
        meterRepository.deleteById(id);
        eventBroadcaster.broadcastMeterRemoved(id);
    }

    public synchronized MeterView online(String id) {
        MeterInstance inst = requireMeter(id);
        ChannelConfig ch = requireChannel(inst.config.getChannelId());
        if (ch.getMode() == ChannelMode.INBOUND_SERVER) {
            startChannel(ch.getId());
            return viewOf(inst.config, inst.runtime);
        }
        validateProfile(inst.config.getLogicalAddr(), inst.config.getProfile(), ch);
        if (manualOnlineListener != null) {
            manualOnlineListener.accept(inst.config.getLogicalAddr(), true);
        }
        inst.client.connect(ch);
        return viewOf(inst.config, inst.runtime);
    }

    public synchronized MeterView offline(String id) {
        MeterInstance inst = requireMeter(id);
        if (manualOnlineListener != null) {
            manualOnlineListener.accept(inst.config.getLogicalAddr(), false);
        }
        inst.client.disconnect(true);
        return viewOf(inst.config, inst.runtime);
    }

    public synchronized void onlineAll(String channelId) {
        for (MeterInstance inst : meters.values()) {
            if (channelId != null && !channelId.isBlank() && !channelId.equals(inst.config.getChannelId())) {
                continue;
            }
            ChannelConfig ch = channels.get(inst.config.getChannelId());
            if (ch != null && ch.getMode() == ChannelMode.OUTBOUND_CLIENT
                    && inst.runtime.getStatus() == ConnectionStatus.OFFLINE) {
                online(inst.config.getId());
            }
        }
    }

    public synchronized void offlineAll(String channelId) {
        for (MeterInstance inst : meters.values()) {
            if (channelId == null || channelId.isBlank() || channelId.equals(inst.config.getChannelId())) {
                if (manualOnlineListener != null) {
                    manualOnlineListener.accept(inst.config.getLogicalAddr(), false);
                }
                inst.client.disconnect(true);
            }
        }
    }

    public boolean triggerHeartbeat(String id) {
        MeterInstance inst = requireMeter(id);
        return inst.client.sendHeartbeatNow();
    }

    public MeterView updateState(String id, StateUpdateRequest req) {
        MeterInstance inst = requireMeter(id);
        return applyState(inst.config, inst.runtime, req);
    }

    public MeterView applyState(VirtualMeterConfig cfg, VirtualMeterRuntime rt, StateUpdateRequest req) {
        String id = cfg.getId();
        if (req.getTimeOffsetSeconds() != null) {
            rt.setTimeOffsetSeconds(req.getTimeOffsetSeconds());
            eventBroadcaster.recordAndBroadcastLog(id, cfg.getLogicalAddr(), "SYS", "INFO", "🕒",
                    "Clock offset set to " + req.getTimeOffsetSeconds() + "s", null);
        }
        if (req.getRelayClosed() != null) {
            simulationService.syncRelayTransition(cfg.getLogicalAddr(), rt, req.getRelayClosed());
            eventBroadcaster.recordAndBroadcastLog(id, cfg.getLogicalAddr(), "SYS", "INFO",
                    req.getRelayClosed() ? "⚡" : "🔌",
                    "Relay set to: " + (req.getRelayClosed() ? "CONNECTED" : "DISCONNECTED"), null);
        }
        if (req.getSimulateTimeout() != null) {
            rt.setSimulateTimeout(req.getSimulateTimeout());
            eventBroadcaster.recordAndBroadcastLog(id, cfg.getLogicalAddr(), "SYS", "WARN", "⏱️",
                    "Timeout simulation " + (req.getSimulateTimeout() ? "enabled" : "disabled"), null);
        }
        if (req.getSimulateRelayFail() != null) {
            rt.setSimulateRelayFail(req.getSimulateRelayFail());
            eventBroadcaster.recordAndBroadcastLog(id, cfg.getLogicalAddr(), "SYS", "WARN", "⚠️",
                    "Relay failure simulation " + (req.getSimulateRelayFail() ? "enabled" : "disabled"), null);
        }
        if (req.getInvocationCounter() != null) {
            rt.setInvocationCounter(Math.max(1L, req.getInvocationCounter()));
        }
        simulationService.markRuntimeDirty(cfg.getLogicalAddr(), rt);
        MeterView view = viewOf(cfg, rt);
        if (meters.containsKey(id)) {
            eventBroadcaster.broadcastStateUpdate(view);
        }
        return view;
    }

    public int countOnlineMeters() {
        int count = 0;
        for (MeterInstance inst : meters.values()) {
            if (inst.runtime.getStatus() == ConnectionStatus.ONLINE) {
                count++;
            }
        }
        return count;
    }

    public int countListeningChannels() {
        int count = 0;
        for (InboundTcpServer s : inboundServers.values()) {
            if (s.isListening()) {
                count++;
            }
        }
        return count;
    }

    public EventLoopGroup getWorkerGroup() {
        return workerGroup;
    }

    public ScheduledExecutorService getScheduler() {
        return scheduler;
    }

    // ─── Internal Helpers & Seeds ──────────────────────────────────────────────

    private List<ChannelConfig> seedDemoChannels() {
        ChannelConfig localListener = ChannelConfig.builder()
                .id(DEFAULT_LOCAL_CHANNEL_ID)
                .name("Local TCP Server (4059 · Direct Client Polling)")
                .mode(ChannelMode.INBOUND_SERVER)
                .host("0.0.0.0")
                .port(4059)
                .protocolFamily(ProtocolFamily.DLMS_COSEM)
                .inboundRouting(InboundRoutingMode.BY_SERVER_SAP_OR_DEFAULT)
                .defaultMeterId("meter-demo-001")
                .autoStart(false)
                .dialect(TransportDialect.builder()
                        .framing(FramingType.DLMS_WRAPPER)
                        .loginType(DialectType.NONE)
                        .heartbeatType(DialectType.NONE)
                        .build())
                .description("Local IEC 62056-47 Wrapper TCP listener for GXDLMSDirector or custom clients")
                .build();

        ChannelConfig demoOutbound = ChannelConfig.builder()
                .id(DEFAULT_OUTBOUND_CHANNEL_ID)
                .name("Demo Outbound HES (127.0.0.1:4060)")
                .mode(ChannelMode.OUTBOUND_CLIENT)
                .host("127.0.0.1")
                .port(4060)
                .protocolFamily(ProtocolFamily.DLMS_COSEM)
                .inboundRouting(InboundRoutingMode.DEFAULT_ONLY)
                .autoStart(false)
                .dialect(TransportDialect.builder()
                        .framing(FramingType.DLMS_WRAPPER)
                        .loginType(DialectType.DLMS_DATA_NOTIFICATION)
                        .heartbeatType(DialectType.DLMS_DATA_NOTIFICATION)
                        .build())
                .description("Sample outbound client channel pushing standard Wrapper DataNotification frames")
                .build();

        channelRepository.upsert(localListener);
        channelRepository.upsert(demoOutbound);
        return List.of(localListener, demoOutbound);
    }

    private List<VirtualMeterConfig> seedDemoMeters() {
        MeterProfile noneProfile = templateRegistry.getOrDefault("STD_NONE");
        noneProfile.setServerSap(1);

        MeterProfile llsProfile = templateRegistry.getOrDefault("STD_LLS");
        llsProfile.setServerSap(2);

        MeterProfile hlsProfile = templateRegistry.getOrDefault("STD_HLS");
        hlsProfile.setServerSap(3);

        VirtualMeterConfig m1 = VirtualMeterConfig.builder()
                .id("meter-demo-001")
                .logicalAddr("100000001")
                .name("Demo Single-Phase (NONE)")
                .channelId(DEFAULT_LOCAL_CHANNEL_ID)
                .templateId("STD_NONE")
                .autoOnline(false)
                .profile(noneProfile)
                .build();

        VirtualMeterConfig m2 = VirtualMeterConfig.builder()
                .id("meter-demo-002")
                .logicalAddr("100000002")
                .name("Demo LLS Meter")
                .channelId(DEFAULT_LOCAL_CHANNEL_ID)
                .templateId("STD_LLS")
                .autoOnline(false)
                .profile(llsProfile)
                .build();

        VirtualMeterConfig m3 = VirtualMeterConfig.builder()
                .id("meter-demo-003")
                .logicalAddr("100000003")
                .name("Demo HLS-GMAC Three-Phase")
                .channelId(DEFAULT_LOCAL_CHANNEL_ID)
                .templateId("STD_HLS")
                .autoOnline(false)
                .profile(hlsProfile)
                .build();

        meterRepository.upsert(m1);
        meterRepository.upsert(m2);
        meterRepository.upsert(m3);

        simulationService.setPersona(m1.getLogicalAddr(), MeterPersona.RESIDENTIAL);
        simulationService.setPersona(m2.getLogicalAddr(), MeterPersona.COMMERCIAL);
        simulationService.setPersona(m3.getLogicalAddr(), MeterPersona.INDUSTRIAL);

        return List.of(m1, m2, m3);
    }

    private MeterView viewOf(VirtualMeterConfig cfg, VirtualMeterRuntime rt) {
        return MeterView.from(cfg, rt, simulationService.getSnapshot(cfg.getLogicalAddr(), rt));
    }

    private MeterInstance registerInstance(VirtualMeterConfig cfg, VirtualMeterRuntime existingRuntime) {
        MeterInstance inst = buildInstance(cfg, existingRuntime);
        meters.put(cfg.getId(), inst);
        return inst;
    }

    private MeterInstance buildInstance(VirtualMeterConfig cfg, VirtualMeterRuntime existingRuntime) {
        VirtualMeterRuntime runtime = existingRuntime != null
                ? existingRuntime
                : VirtualMeterRuntime.builder()
                        .meterId(cfg.getId())
                        .logicalAddr(cfg.getLogicalAddr())
                        .build();

        ProtocolSession session;
        if (cfg.getProfile() != null && cfg.getProfile().getProtocolFamily() == ProtocolFamily.EDMI_CMD) {
            session = new EdmiMiniESession(runtime);
        } else {
            session = new VirtualDlmsServer(
                    cfg.getLogicalAddr(),
                    cfg.getProfile(),
                    runtime,
                    simulationService,
                    profileDataService,
                    new VirtualDlmsServer.Listener() {
                        @Override
                        public void onLog(String direction, String level, String icon, String summary, String hex) {
                            eventBroadcaster.recordAndBroadcastLog(
                                    cfg.getId(), cfg.getLogicalAddr(), direction, level, icon, summary, hex);
                        }

                        @Override
                        public void onStateChanged() {
                            simulationService.markRuntimeDirty(cfg.getLogicalAddr(), runtime);
                            eventBroadcaster.broadcastStateUpdate(viewOf(cfg, runtime));
                        }
                    });
        }

        OutboundTcpClient client = new OutboundTcpClient(
                cfg,
                runtime,
                session,
                workerGroup,
                scheduler,
                new OutboundTcpClient.SessionCallbacks() {
                    @Override
                    public void onLog(String direction, String level, String icon, String summary, String hex) {
                        eventBroadcaster.recordAndBroadcastLog(
                                cfg.getId(), cfg.getLogicalAddr(), direction, level, icon, summary, hex);
                    }

                    @Override
                    public void onStateChanged() {
                        simulationService.markRuntimeDirty(cfg.getLogicalAddr(), runtime);
                        eventBroadcaster.broadcastStateUpdate(viewOf(cfg, runtime));
                    }
                });
        client.setLoadTestService(loadTestService);
        return new MeterInstance(cfg, runtime, session, client);
    }

    private MeterProfile requireTemplate(String id) {
        return templateRegistry.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Unknown template: " + id));
    }

    private MeterInstance requireMeter(String id) {
        MeterInstance inst = meters.get(id);
        if (inst == null) {
            throw new NoSuchElementException("Meter not found: " + id);
        }
        return inst;
    }

    private void validateChannel(ChannelConfig ch) {
        if (ch.getPort() < 0 || ch.getPort() > 65535) {
            throw new IllegalArgumentException("Channel port must be between 0 and 65535");
        }
        if (ch.getMode() == ChannelMode.OUTBOUND_CLIENT && ch.getPort() == 0) {
            throw new IllegalArgumentException("Outbound client channel port must be between 1 and 65535");
        }
    }

    private void validateProfile(String addr, MeterProfile profile, ChannelConfig ch) {
        if (profile.getLoginMode() == null || profile.getAuthLevel() == null
                || profile.getClientSap() < 1 || profile.getClientSap() > 65535
                || profile.getServerSap() < 1 || profile.getServerSap() > 65535
                || profile.getPublicClientSap() < 1 || profile.getPublicClientSap() > 65535
                || profile.getHeartbeatIntervalSec() < 5 || profile.getHeartbeatIntervalSec() > 86400
                || profile.getMaxPduSize() < 64 || profile.getMaxPduSize() > 65535) {
            throw new IllegalArgumentException("Profile parameter out of range (SAP, heartbeat, or PDU size)");
        }
        if (profile.getAuthLevel() == AuthLevel.HLS_GMAC) {
            if (profile.getPublicClientSap() == profile.getClientSap()) {
                throw new IllegalArgumentException("HLS public client SAP and management client SAP must differ");
            }
            checkHex(profile.getServerSystemTitle(), 8, "Server System Title");
            checkHex(profile.getBlockCipherKey(), 16, "Block Cipher Key");
            checkHex(profile.getAuthenticationKey(), 16, "Authentication Key");
        }
        if (profile.getLoginMode() == LoginMode.EDMI_MINI_E
                && (profile.getLlsPassword() == null || !profile.getLlsPassword().matches("[!-~]{1,128}"))) {
            throw new IllegalArgumentException("EDMI Mini-E password must be 1–128 printable ASCII chars");
        }
        TransportDialectCodec.buildLoginFrame(addr, profile, ch != null ? ch.getDialect() : null);
        TransportDialectCodec.buildHeartbeatFrame(addr, profile, ch != null ? ch.getDialect() : null);
    }

    private void checkHex(String value, int bytes, String label) {
        if (value == null || !value.replaceAll("\\s", "").matches("[0-9a-fA-F]{" + (bytes * 2) + "}")) {
            throw new IllegalArgumentException(label + " must be " + bytes + " bytes hex");
        }
    }

    // ─── Network Chaos Control Hooks ───────────────────────────────────────────

    public record ChaosMeterTarget(String id, String logicalAddr, boolean outbound, ConnectionStatus status, boolean blackhole) {}

    public List<ChaosMeterTarget> listChaosTargets() {
        List<ChaosMeterTarget> list = new ArrayList<>();
        for (MeterInstance inst : meters.values()) {
            ChannelConfig ch = channels.get(inst.config.getChannelId());
            boolean outbound = ch != null && ch.getMode() == ChannelMode.OUTBOUND_CLIENT;
            list.add(new ChaosMeterTarget(
                    inst.config.getId(),
                    inst.config.getLogicalAddr(),
                    outbound,
                    inst.runtime.getStatus(),
                    inst.client.isSilentBlackhole()
            ));
        }
        return list;
    }

    public boolean chaosOnline(String id) {
        MeterInstance inst = meters.get(id);
        if (inst == null) return false;
        ChannelConfig ch = channels.get(inst.config.getChannelId());
        if (ch == null || ch.getMode() != ChannelMode.OUTBOUND_CLIENT) return false;
        inst.client.setSilentBlackhole(false);
        if (inst.runtime.getStatus() == ConnectionStatus.OFFLINE) {
            inst.client.connect(ch);
        }
        return true;
    }

    public boolean chaosDisconnect(String id, boolean abrupt) {
        MeterInstance inst = meters.get(id);
        if (inst == null) return false;
        if (abrupt) {
            inst.client.disconnectAbrupt();
        } else {
            inst.client.disconnectByChaos();
        }
        return true;
    }

    public boolean chaosSetBlackhole(String id, boolean enabled) {
        MeterInstance inst = meters.get(id);
        if (inst == null) return false;
        inst.client.setSilentBlackhole(enabled);
        return true;
    }

    public void chaosSetAllImpairment(int delayMs, double lossProb, boolean suppressAutoReconnect) {
        for (MeterInstance inst : meters.values()) {
            inst.client.setChaosImpairment(delayMs, lossProb, suppressAutoReconnect);
        }
    }

    private record MeterInstance(
            VirtualMeterConfig config,
            VirtualMeterRuntime runtime,
            ProtocolSession session,
            OutboundTcpClient client
    ) {}

    @Data
    public static class CreateMeterRequest {
        @NotBlank
        @Size(max = 128)
        @Pattern(regexp = "[!-~]+")
        private String logicalAddr;
        private String name;
        private String channelId;
        private String templateId;
        private boolean autoOnline;
        private MeterProfile profile;
    }

    @Data
    public static class UpdateMeterRequest {
        private String name;
        private String channelId;
        private String templateId;
        private Boolean autoOnline;
        private MeterProfile profile;
    }

    @Data
    public static class BatchCreateRequest {
        @Size(max = 100)
        @Pattern(regexp = "[!-~]*")
        private String prefix;
        @Min(0)
        private long startNum = 1;
        @Min(1)
        @Max(100)
        private int count = 5;
        @Min(0)
        @Max(20)
        private int padWidth = 6;
        private String namePrefix;
        private String channelId;
        private String templateId = "STD_LLS";
        private boolean autoOnline = false;
    }

    @Data
    public static class StateUpdateRequest {
        @Min(-3155760000L)
        @Max(3155760000L)
        private Long timeOffsetSeconds;
        private Boolean relayClosed;
        private Boolean simulateTimeout;
        private Boolean simulateRelayFail;
        @Min(1)
        @Max(4294967295L)
        private Long invocationCounter;
    }
}
