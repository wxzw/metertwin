package io.metertwin.core.api;

import io.metertwin.core.hsm.model.HsmConfig;
import io.metertwin.core.hsm.model.HsmSupplyKey;
import io.metertwin.core.hsm.service.VirtualHsmService;
import io.metertwin.core.hsm.service.VirtualHsmService.CreditResult;
import io.metertwin.core.hsm.service.VirtualHsmService.HsmException;
import io.metertwin.core.hsm.service.VirtualHsmService.KeyChangeResult;
import io.metertwin.core.hsm.service.VirtualHsmService.ManagementResult;
import io.metertwin.core.model.PrepayState;
import io.metertwin.core.service.MeterManager;
import io.metertwin.core.sim.MeterSimulationService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

import java.util.Map;

@Configuration
public class HsmApiRouter {

    public record CreditRequest(
            String drn,
            String meterAddr,
            String sgc,
            Integer ti,
            Integer krn,
            Integer kt,
            Integer subClass,
            Double amountUnits,
            Long overrideTid,
            Boolean syncApplyToVirtualMeter,
            String source
    ) {
    }

    public record ManagementRequest(
            String drn,
            String meterAddr,
            String sgc,
            Integer ti,
            Integer krn,
            Integer kt,
            String action,
            Double paramValue,
            Long overrideTid,
            Boolean syncApplyToVirtualMeter,
            String source
    ) {
    }

    public record KeyChangeRequest(
            String drn,
            String meterAddr,
            String oldSgc,
            Integer oldTi,
            Integer oldKrn,
            Integer oldKt,
            String newSgc,
            Integer newTi,
            Integer newKrn,
            Integer newKt,
            Boolean rolloverTid,
            Boolean syncApplyToVirtualMeter,
            String source
    ) {
    }

    public record DecodeRequest(String drn, String meterAddr, String token) {
    }

    @Bean
    public RouterFunction<ServerResponse> hsmEndpoints(
            VirtualHsmService hsm,
            MeterSimulationService sim,
            MeterManager mgr) {

        return RouterFunctions.route()
                .GET("/api/hsm/v1/status", r -> ServerResponse.ok().body(hsm.getStatusSnapshot()))
                .GET("/api/hsm/v1/config", r -> ServerResponse.ok().body(hsm.getConfig()))
                .POST("/api/hsm/v1/config", r -> ServerResponse.ok().body(hsm.updateConfig(r.body(HsmConfig.class))))
                .GET("/api/hsm/v1/keys", r -> ServerResponse.ok().body(hsm.listKeys()))
                .POST("/api/hsm/v1/keys", r -> ServerResponse.ok().body(hsm.upsertKey(r.body(HsmSupplyKey.class))))
                .POST("/api/hsm/v1/keys/random", r -> ServerResponse.ok().body(Map.of("vendingKeyHex", hsm.generateRandomDesKeyHex())))
                .DELETE("/api/hsm/v1/keys/{id}", r -> {
                    hsm.deleteKey(r.pathVariable("id"));
                    return ServerResponse.ok().body(Map.of("ok", true));
                })
                .GET("/api/hsm/v1/audit-logs", r -> {
                    String drn = r.param("drn").orElse(null);
                    int limit = r.param("limit").map(Integer::parseInt).orElse(100);
                    return ServerResponse.ok().body(hsm.listAudits(drn, limit));
                })
                .DELETE("/api/hsm/v1/audit-logs", r -> {
                    hsm.clearAudits();
                    return ServerResponse.ok().body(Map.of("ok", true));
                })
                .POST("/api/hsm/v1/tokens/credit", r -> {
                    CreditRequest req = r.body(CreditRequest.class);
                    String src = req.source() != null ? req.source() : "HTTP_API";
                    String remote = r.remoteAddress().map(Object::toString).orElse("http");
                    String targetDrn = (req.drn() != null && !req.drn().isBlank()) ? req.drn() : req.meterAddr();
                    CreditResult res = hsm.generateCredit(
                            src, remote, targetDrn,
                            req.sgc() != null ? req.sgc() : "999999",
                            req.ti() != null ? req.ti() : 1,
                            req.krn() != null ? req.krn() : 1,
                            req.kt() != null ? req.kt() : 2,
                            req.subClass() != null ? req.subClass() : 0,
                            req.amountUnits() != null ? req.amountUnits() : 50.0,
                            req.overrideTid(),
                            null);
                    String applyMsg = null;
                    if (Boolean.TRUE.equals(req.syncApplyToVirtualMeter())) {
                        String addr = (req.meterAddr() != null && !req.meterAddr().isBlank()) ? req.meterAddr() : targetDrn;
                        applyMsg = sim.applyStsToken(addr, res.token(), null, mgr.findRuntimeByAddr(addr));
                        mgr.broadcastMeterByAddr(addr);
                    }
                    return ServerResponse.ok().body(new CreditResult(
                            res.code(), res.drn(), res.token(), res.tokenFormatted(), res.tokenClass(),
                            res.subClass(), res.tid(), res.tidUtcTime(), res.encodedUnits(), applyMsg));
                })
                .POST("/api/hsm/v1/tokens/management", r -> {
                    ManagementRequest req = r.body(ManagementRequest.class);
                    String src = req.source() != null ? req.source() : "HTTP_API";
                    String remote = r.remoteAddress().map(Object::toString).orElse("http");
                    String targetDrn = (req.drn() != null && !req.drn().isBlank()) ? req.drn() : req.meterAddr();
                    ManagementResult res = hsm.generateManagement(
                            src, remote, targetDrn,
                            req.sgc() != null ? req.sgc() : "999999",
                            req.ti() != null ? req.ti() : 1,
                            req.krn() != null ? req.krn() : 1,
                            req.kt() != null ? req.kt() : 2,
                            req.action() != null ? req.action() : "CLEAR_CREDIT",
                            req.paramValue() != null ? req.paramValue() : 0.0,
                            req.overrideTid(),
                            null);
                    String applyMsg = null;
                    if (Boolean.TRUE.equals(req.syncApplyToVirtualMeter())) {
                        String addr = (req.meterAddr() != null && !req.meterAddr().isBlank()) ? req.meterAddr() : targetDrn;
                        applyMsg = sim.applyStsToken(addr, res.token(), null, mgr.findRuntimeByAddr(addr));
                        mgr.broadcastMeterByAddr(addr);
                    }
                    return ServerResponse.ok().body(new ManagementResult(
                            res.code(), res.drn(), res.action(), res.token(), res.tokenFormatted(),
                            res.tid(), res.tidUtcTime(), res.paramValue(), applyMsg));
                })
                .POST("/api/hsm/v1/tokens/key-change", r -> {
                    KeyChangeRequest req = r.body(KeyChangeRequest.class);
                    String src = req.source() != null ? req.source() : "HTTP_API";
                    String remote = r.remoteAddress().map(Object::toString).orElse("http");
                    String targetDrn = (req.drn() != null && !req.drn().isBlank()) ? req.drn() : req.meterAddr();
                    KeyChangeResult res = hsm.generateKeyChange(
                            src, remote, targetDrn,
                            req.oldSgc() != null ? req.oldSgc() : "999999",
                            req.oldTi() != null ? req.oldTi() : 1,
                            req.oldKrn() != null ? req.oldKrn() : 1,
                            req.oldKt() != null ? req.oldKt() : 2,
                            req.newSgc() != null ? req.newSgc() : "999999",
                            req.newTi() != null ? req.newTi() : 1,
                            req.newKrn() != null ? req.newKrn() : 2,
                            req.newKt() != null ? req.newKt() : 2,
                            req.rolloverTid() == null || req.rolloverTid(),
                            null);
                    String applyMsg = null;
                    if (Boolean.TRUE.equals(req.syncApplyToVirtualMeter())) {
                        String addr = (req.meterAddr() != null && !req.meterAddr().isBlank()) ? req.meterAddr() : targetDrn;
                        String m1 = sim.applyStsToken(addr, res.kct1(), null, mgr.findRuntimeByAddr(addr));
                        String m2 = sim.applyStsToken(addr, res.kct2(), null, mgr.findRuntimeByAddr(addr));
                        applyMsg = m1 + " | " + m2;
                        mgr.broadcastMeterByAddr(addr);
                    }
                    return ServerResponse.ok().body(new KeyChangeResult(
                            res.code(), res.drn(), res.kct1(), res.kct1Formatted(),
                            res.kct2(), res.kct2Formatted(), res.rolloverTid(), res.newDecoderKeyHex(), applyMsg));
                })
                .POST("/api/hsm/v1/tokens/decode", r -> {
                    DecodeRequest req = r.body(DecodeRequest.class);
                    String lookupAddr = (req.meterAddr() != null && !req.meterAddr().isBlank()) ? req.meterAddr() : req.drn();
                    PrepayState prepayOpt = (lookupAddr != null && mgr.findRuntimeByAddr(lookupAddr) != null)
                            ? sim.getPrepayState(lookupAddr)
                            : null;
                    String targetDrn = (req.drn() != null && !req.drn().isBlank()) ? req.drn() : lookupAddr;
                    return ServerResponse.ok().body(hsm.decodeAndDiagnose(targetDrn, req.token(), prepayOpt));
                })
                .onError(HsmException.class, (e, r) -> ServerResponse.badRequest()
                        .body(Map.of("ok", false, "code", ((HsmException) e).getCode(), "message", String.valueOf(e.getMessage()))))
                .onError(IllegalArgumentException.class, (e, r) -> ServerResponse.badRequest()
                        .body(Map.of("ok", false, "code", "01", "message", String.valueOf(e.getMessage()))))
                .build();
    }
}
