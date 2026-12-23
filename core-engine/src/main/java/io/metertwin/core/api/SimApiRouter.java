package io.metertwin.core.api;

import io.metertwin.core.model.CaptureObjectDef;
import io.metertwin.core.model.CustomObisOverride;
import io.metertwin.core.model.EventLogEntry;
import io.metertwin.core.model.EventPreset;
import io.metertwin.core.model.MeterPersona;
import io.metertwin.core.model.MeterProfile;
import io.metertwin.core.model.MeterSimSnapshot;
import io.metertwin.core.model.VirtualMeterRuntime;
import io.metertwin.core.model.WorkingCondition;
import io.metertwin.core.protocol.dlms.PushNotificationCodec;
import io.metertwin.core.service.CommandLedgerService;
import io.metertwin.core.service.EventBroadcaster;
import io.metertwin.core.service.MeterManager;
import io.metertwin.core.sim.MeterSimulationService;
import io.metertwin.core.sim.ProfileDataService;
import io.metertwin.core.sim.VirtualClockService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

@Configuration
public class SimApiRouter {

    public record PersonaPayload(MeterPersona persona) {}
    public record ConditionPayload(WorkingCondition condition) {}
    public record BaseEnergyPayload(double targetKwh, boolean lock) {}
    public record SimFlagsPayload(Boolean autoMockUnknown, Boolean stringAsVisible, Boolean requireTemplateConfig, String icFaultMode) {}
    public record EventTriggerPayload(EventPreset preset, Integer customCode, String customLogbook, String customName,
                                      boolean linkCondition, boolean pushNow, String pushFormat) {}
    public record GapPayload(boolean enabled, Integer startHour, Integer endHour) {}
    public record PeriodPayload(String obis, long periodSec) {}
    public record CapturePayload(String obis, List<CaptureObjectDef> objects) {}
    public record OtaConfigPayload(Boolean enabled, Integer blockSize, String missingBlocksCsv,
                                   Boolean simulateVerifyFail, Boolean simulateActivateFail) {}
    public record PrepayConfigPayload(Boolean prepayEnabled, Double balanceCurrency, Double tariffPerKwh,
                                      Double lowBalanceThreshold, Boolean autoDisconnectOnZero,
                                      Boolean limiterAutoTrip, Double limiterThresholdKw) {}
    public record StsProfilePayload(String stsVerifyMode, String drn, String sgc, Integer tariffIndex,
                                    Integer keyRevision, Integer keyType, Integer baseDateYear, Boolean tamperLatched) {}
    public record StsResetPayload(String mode) {}
    public record TokenPayload(String token, Double creditAmount) {}
    public record ClockConfigPayload(Double speedMultiplier, Boolean paused, Long offsetFromRealSec) {}
    public record ClockJumpPayload(String preset) {}

    @Bean
    public RouterFunction<ServerResponse> simulationEndpoints(
            MeterManager mgr,
            MeterSimulationService sim,
            ProfileDataService profiles,
            VirtualClockService virtualClock,
            CommandLedgerService commandLedger,
            EventBroadcaster broadcaster) {

        return RouterFunctions.route()
                .GET("/api/sim/presets", r -> ServerResponse.ok().body(Map.of(
                        "personas", Arrays.stream(MeterPersona.values()).map(p -> Map.of(
                                "id", p.name(), "label", p.getLabel(), "phases", p.getPhases(), "summary", p.getSummary())).toList(),
                        "conditions", Arrays.stream(WorkingCondition.values()).map(c -> Map.of(
                                "id", c.name(), "label", c.getLabel())).toList(),
                        "events", Arrays.stream(EventPreset.values()).map(e -> Map.of(
                                "id", e.name(), "code", e.getEventCode(), "label", e.getLabel(),
                                "logbookObis", e.getLogbookObis(), "category", e.getCategory())).toList()
                )))
                .GET("/api/sim/{addr}", r -> {
                    String addr = r.pathVariable("addr");
                    return ServerResponse.ok().body(snapAndBroadcast(mgr, sim, addr, false));
                })
                .POST("/api/sim/{addr}/persona", r -> {
                    String addr = r.pathVariable("addr");
                    sim.setPersona(addr, r.body(PersonaPayload.class).persona());
                    return ServerResponse.ok().body(snapAndBroadcast(mgr, sim, addr, true));
                })
                .POST("/api/sim/{addr}/condition", r -> {
                    String addr = r.pathVariable("addr");
                    sim.setCondition(addr, r.body(ConditionPayload.class).condition(), mgr.findRuntimeByAddr(addr));
                    return ServerResponse.ok().body(snapAndBroadcast(mgr, sim, addr, true));
                })
                .POST("/api/sim/{addr}/base-energy", r -> {
                    String addr = r.pathVariable("addr");
                    BaseEnergyPayload p = r.body(BaseEnergyPayload.class);
                    sim.setBaseEnergy(addr, p.targetKwh(), p.lock(), mgr.findRuntimeByAddr(addr));
                    return ServerResponse.ok().body(snapAndBroadcast(mgr, sim, addr, true));
                })
                .POST("/api/sim/{addr}/flags", r -> {
                    String addr = r.pathVariable("addr");
                    SimFlagsPayload f = r.body(SimFlagsPayload.class);
                    if (f.autoMockUnknown() != null) sim.setAutoMockUnknown(addr, f.autoMockUnknown());
                    if (f.stringAsVisible() != null) sim.setStringAsVisible(addr, f.stringAsVisible());
                    if (f.requireTemplateConfig() != null) sim.setRequireTemplateConfig(addr, f.requireTemplateConfig());
                    if (f.icFaultMode() != null) sim.setIcFaultMode(addr, f.icFaultMode());
                    return ServerResponse.ok().body(snapAndBroadcast(mgr, sim, addr, true));
                })
                .POST("/api/sim/{addr}/overrides", r -> {
                    String addr = r.pathVariable("addr");
                    sim.upsertOverride(addr, r.body(CustomObisOverride.class));
                    return ServerResponse.ok().body(snapAndBroadcast(mgr, sim, addr, true));
                })
                .DELETE("/api/sim/{addr}/overrides", r -> {
                    String addr = r.pathVariable("addr");
                    sim.removeOverride(addr, r.param("obis").orElse(""));
                    return ServerResponse.ok().body(snapAndBroadcast(mgr, sim, addr, true));
                })
                .GET("/api/sim/{addr}/events", r -> ServerResponse.ok().body(
                        sim.listEvents(r.pathVariable("addr"), r.param("logbook").orElse(null))))
                .DELETE("/api/sim/{addr}/events", r -> {
                    String addr = r.pathVariable("addr");
                    sim.clearEvents(addr);
                    mgr.broadcastMeterByAddr(addr);
                    return ServerResponse.ok().body(Map.of("ok", true));
                })
                .POST("/api/sim/{addr}/events/trigger", r -> {
                    String addr = r.pathVariable("addr");
                    EventTriggerPayload p = r.body(EventTriggerPayload.class);
                    VirtualMeterRuntime rt = mgr.findRuntimeByAddr(addr);
                    String fmt = p.pushFormat() != null ? p.pushFormat() : "DATA_NOTIFICATION";
                    boolean sent = false;
                    if (p.pushNow()) {
                        MeterProfile prof = mgr.findProfileByAddr(addr);
                        EventPreset preset = p.preset();
                        int code = p.customCode() != null ? p.customCode() : (preset != null ? preset.getEventCode() : 1);
                        String lb = p.customLogbook() != null && !p.customLogbook().isBlank()
                                ? p.customLogbook() : (preset != null ? preset.getLogbookObis() : "0.0.99.98.0.255");
                        long d1 = preset != null ? preset.getAlarmDesc1() : 1L;
                        long d2 = preset != null ? preset.getAlarmDesc2() : 0L;
                        long ic = rt != null ? rt.getInvocationCounter() : 1L;
                        if (rt != null) {
                            rt.setInvocationCounter(ic + 1L);
                        }
                        byte[] frame = PushNotificationCodec.buildPushFrame(addr, prof, fmt, lb, code, d1, d2, 0L, new Date(), ic);
                        sent = mgr.sendPushFrameByAddr(addr, frame, "告警上报 (" + fmt + ", code=" + code + ")");
                    }
                    EventLogEntry entry = sim.triggerPresetEvent(
                            addr, rt, p.preset(), p.customCode(), p.customLogbook(), p.customName(), p.linkCondition(), sent, fmt);
                    mgr.broadcastMeterByAddr(addr);
                    return ServerResponse.ok().body(Map.of("event", entry, "pushed", sent));
                })
                .GET("/api/sim/{addr}/profile/preview", r -> {
                    String addr = r.pathVariable("addr");
                    String obis = r.param("obis").orElse("1.0.99.1.0.255");
                    int rows = r.param("rows").map(Integer::parseInt).orElse(24);
                    return ServerResponse.ok().body(profiles.buildPreview(addr, mgr.findRuntimeByAddr(addr), obis, rows));
                })
                .POST("/api/sim/{addr}/profile/gap", r -> {
                    String addr = r.pathVariable("addr");
                    GapPayload g = r.body(GapPayload.class);
                    sim.setLpGap(addr, g.enabled(), g.startHour(), g.endHour());
                    return ServerResponse.ok().body(snapAndBroadcast(mgr, sim, addr, true));
                })
                .POST("/api/sim/{addr}/profile/period", r -> {
                    String addr = r.pathVariable("addr");
                    PeriodPayload p = r.body(PeriodPayload.class);
                    sim.setProfileCapturePeriod(addr, p.obis(), p.periodSec());
                    return ServerResponse.ok().body(snapAndBroadcast(mgr, sim, addr, true));
                })
                .POST("/api/sim/{addr}/profile/capture", r -> {
                    String addr = r.pathVariable("addr");
                    CapturePayload p = r.body(CapturePayload.class);
                    sim.setProfileCaptureObjects(addr, p.obis(), p.objects());
                    return ServerResponse.ok().body(snapAndBroadcast(mgr, sim, addr, true));
                })
                .POST("/api/sim/{addr}/templates/ready", r -> {
                    String addr = r.pathVariable("addr");
                    sim.markAllTemplatesReady(addr);
                    return ServerResponse.ok().body(snapAndBroadcast(mgr, sim, addr, true));
                })
                .POST("/api/sim/{addr}/templates/reset", r -> {
                    String addr = r.pathVariable("addr");
                    sim.resetTemplateConfigs(addr);
                    return ServerResponse.ok().body(snapAndBroadcast(mgr, sim, addr, true));
                })
                .POST("/api/sim/{addr}/ota/config", r -> {
                    String addr = r.pathVariable("addr");
                    OtaConfigPayload o = r.body(OtaConfigPayload.class);
                    sim.configureImageTransfer(addr, o.enabled(), o.blockSize(), o.missingBlocksCsv(),
                            o.simulateVerifyFail(), o.simulateActivateFail());
                    return ServerResponse.ok().body(snapAndBroadcast(mgr, sim, addr, true));
                })
                .POST("/api/sim/{addr}/ota/reset", r -> {
                    String addr = r.pathVariable("addr");
                    sim.resetImageTransfer(addr);
                    return ServerResponse.ok().body(snapAndBroadcast(mgr, sim, addr, true));
                })
                .POST("/api/sim/{addr}/prepay/config", r -> {
                    String addr = r.pathVariable("addr");
                    PrepayConfigPayload p = r.body(PrepayConfigPayload.class);
                    sim.configurePrepayAndLimiter(addr, p.prepayEnabled(), p.balanceCurrency(), p.tariffPerKwh(),
                            p.lowBalanceThreshold(), p.autoDisconnectOnZero(), p.limiterAutoTrip(), p.limiterThresholdKw());
                    return ServerResponse.ok().body(snapAndBroadcast(mgr, sim, addr, true));
                })
                .POST("/api/sim/{addr}/prepay/token", r -> {
                    String addr = r.pathVariable("addr");
                    TokenPayload t = r.body(TokenPayload.class);
                    String msg = sim.applyStsToken(addr, t.token(), t.creditAmount(), mgr.findRuntimeByAddr(addr));
                    return ServerResponse.ok().body(Map.of("message", msg, "snapshot", snapAndBroadcast(mgr, sim, addr, true)));
                })
                .POST("/api/sim/{addr}/prepay/sts-profile", r -> {
                    String addr = r.pathVariable("addr");
                    StsProfilePayload p = r.body(StsProfilePayload.class);
                    sim.configureStsCryptoProfile(addr, p.stsVerifyMode(), p.drn(), p.sgc(),
                            p.tariffIndex(), p.keyRevision(), p.keyType(), p.baseDateYear(), p.tamperLatched());
                    return ServerResponse.ok().body(snapAndBroadcast(mgr, sim, addr, true));
                })
                .POST("/api/sim/{addr}/prepay/sts-reset", r -> {
                    String addr = r.pathVariable("addr");
                    StsResetPayload p = r.body(StsResetPayload.class);
                    sim.resetStsCryptoProfile(addr, p.mode());
                    return ServerResponse.ok().body(snapAndBroadcast(mgr, sim, addr, true));
                })
                .GET("/api/clock", r -> ServerResponse.ok().body(virtualClock.snapshot()))
                .POST("/api/clock/config", r -> {
                    ClockConfigPayload p = r.body(ClockConfigPayload.class);
                    VirtualClockService.ClockState state = virtualClock.configure(p.speedMultiplier(), p.paused(), p.offsetFromRealSec());
                    broadcaster.broadcastClockUpdate(state);
                    return ServerResponse.ok().body(state);
                })
                .POST("/api/clock/jump", r -> {
                    ClockJumpPayload p = r.body(ClockJumpPayload.class);
                    VirtualClockService.ClockState state = virtualClock.jump(p.preset());
                    broadcaster.broadcastClockUpdate(state);
                    return ServerResponse.ok().body(state);
                })
                .GET("/api/commands", r -> {
                    String addr = r.param("addr").orElse(null);
                    int limit = r.param("limit").map(Integer::parseInt).orElse(100);
                    return ServerResponse.ok().body(commandLedger.list(addr, limit));
                })
                .DELETE("/api/commands", r -> {
                    commandLedger.clear(r.param("addr").orElse(null));
                    return ServerResponse.ok().body(Map.of("ok", true));
                })
                .GET("/api/sim/{addr}/commands", r -> {
                    int limit = r.param("limit").map(Integer::parseInt).orElse(100);
                    return ServerResponse.ok().body(commandLedger.list(r.pathVariable("addr"), limit));
                })
                .DELETE("/api/sim/{addr}/commands", r -> {
                    commandLedger.clear(r.pathVariable("addr"));
                    return ServerResponse.ok().body(Map.of("ok", true));
                })
                .onError(NoSuchElementException.class, (e, r) -> ServerResponse.status(404).body(Map.of("ok", false, "message", String.valueOf(e.getMessage()))))
                .onError(IllegalArgumentException.class, (e, r) -> ServerResponse.badRequest().body(Map.of("ok", false, "message", String.valueOf(e.getMessage()))))
                .build();
    }

    private static MeterSimSnapshot snapAndBroadcast(MeterManager mgr, MeterSimulationService sim, String addr, boolean notifyWs) {
        MeterSimSnapshot snap = sim.getSnapshot(addr, mgr.findRuntimeByAddr(addr));
        if (notifyWs) {
            mgr.broadcastMeterByAddr(addr);
        }
        return snap;
    }
}
