package io.metertwin.core.api;

import io.metertwin.core.catalog.CosemMetadataService;
import io.metertwin.core.catalog.ProtocolCatalogService;
import io.metertwin.core.model.MeterProfile;
import io.metertwin.core.service.DcuTopologyService;
import io.metertwin.core.service.EventBroadcaster;
import io.metertwin.core.service.MeterManager;
import io.metertwin.core.sim.DlmsFrameDecoderService;
import io.metertwin.core.sim.LoadTestService;
import io.metertwin.core.sim.MeterSimulationService;
import io.metertwin.core.spi.CatalogItem;
import io.metertwin.core.spi.ProtocolFamily;
import io.metertwin.core.storage.PacketLogWriter;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

@Configuration
public class WorkbenchApiRouter {

    public record DecodePayload(String hex, String meterAddr, MeterProfile profile,
                                String blockCipherKey, String authenticationKey, String systemTitle) {}
    public record TogglePayload(boolean enabled) {}
    public record BuildReqPayload(String protocol, String code, Integer classId, Integer attrIndex, String meterAddr) {}

    @Bean
    public RouterFunction<ServerResponse> workbenchEndpoints(
            ConfigurableApplicationContext ctx,
            MeterManager mgr,
            DcuTopologyService dcus,
            MeterSimulationService sim,
            ProtocolCatalogService catalog,
            CosemMetadataService cosemMeta,
            DlmsFrameDecoderService decoder,
            EventBroadcaster broadcaster,
            PacketLogWriter logWriter,
            LoadTestService loadTest) {

        return RouterFunctions.route()
                .GET("/api/health", r -> healthResponse(mgr, dcus, loadTest))
                .GET("/api/system/health", r -> healthResponse(mgr, dcus, loadTest))
                .POST("/api/system/shutdown", r -> {
                    Thread t = new Thread(() -> {
                        try {
                            Thread.sleep(250);
                        } catch (InterruptedException ignored) {
                        }
                        ctx.close();
                    }, "metertwin-shutdown");
                    t.setDaemon(true);
                    t.start();
                    return ServerResponse.ok().body(Map.of("ok", true, "message", "MeterTwin shutting down"));
                })
                .GET("/api/explorer/search", r -> {
                    ProtocolFamily pf = parseFamily(r.param("protocol").orElse(null));
                    String q = r.param("q").orElse("");
                    String cat = r.param("category").orElse("");
                    int limit = r.param("limit").map(Integer::parseInt).orElse(120);
                    String meterAddr = r.param("meterAddr").orElse(null);
                    return ServerResponse.ok().body(catalog.explore(
                            pf, q, cat, limit, meterAddr, sim,
                            meterAddr != null ? mgr.findRuntimeByAddr(meterAddr) : null));
                })
                .GET("/api/explorer/classes/{classId}", r -> {
                    int cid = Integer.parseInt(r.pathVariable("classId"));
                    return cosemMeta.findClass(cid)
                            .map(spec -> ServerResponse.ok().body((Object) spec))
                            .orElseGet(() -> ServerResponse.status(404).body(Map.of("ok", false, "message", "COSEM Class not found: " + cid)));
                })
                .GET("/api/explorer/enums", r -> ServerResponse.ok().body(cosemMeta.allEnums()))
                .POST("/api/explorer/build-request", r -> {
                    BuildReqPayload p = r.body(BuildReqPayload.class);
                    ProtocolFamily pf = parseFamily(p.protocol());
                    if (pf == null) pf = ProtocolFamily.DLMS_COSEM;
                    MeterProfile prof = p.meterAddr() != null && !p.meterAddr().isBlank()
                            ? mgr.findProfileByAddr(p.meterAddr()) : null;
                    String wrap = catalog.buildSampleFrame(pf, p.code(), p.classId(), p.attrIndex(), prof, true).orElse("");
                    String pdu = catalog.buildSampleFrame(pf, p.code(), p.classId(), p.attrIndex(), prof, false).orElse(wrap);
                    return ServerResponse.ok().body(Map.of(
                            "protocol", pf,
                            "code", p.code(),
                            "wrapperHex", wrap,
                            "pduHex", pdu
                    ));
                })
                .GET("/api/explorer/custom-items", r -> ServerResponse.ok().body(catalog.listCustomItems()))
                .POST("/api/explorer/custom-items", r -> ServerResponse.ok().body(catalog.saveCustomItem(r.body(CatalogItem.class))))
                .POST("/api/explorer/custom-items/batch", r -> {
                    List<CatalogItem> batch = r.body(new ParameterizedTypeReference<>() {});
                    List<CatalogItem> saved = new ArrayList<>();
                    for (CatalogItem it : batch) {
                        saved.add(catalog.saveCustomItem(it));
                    }
                    return ServerResponse.ok().body(Map.of("imported", saved.size(), "items", saved));
                })
                .DELETE("/api/explorer/custom-items", r -> {
                    ProtocolFamily pf = parseFamily(r.param("protocol").orElse("DLMS_COSEM"));
                    String code = r.param("code").orElseThrow(() -> new IllegalArgumentException("code is required"));
                    catalog.deleteCustomItem(pf != null ? pf : ProtocolFamily.DLMS_COSEM, code);
                    return ServerResponse.ok().body(Map.of("ok", true));
                })
                .GET("/api/catalog", r -> {
                    ProtocolFamily pf = parseFamily(r.param("protocol").orElse(null));
                    String q = r.param("q").orElse("");
                    String cat = r.param("category").orElse("");
                    int limit = r.param("limit").map(Integer::parseInt).orElse(200);
                    return ServerResponse.ok().body(catalog.search(pf, q, cat, limit));
                })
                .POST("/api/catalog", r -> ServerResponse.ok().body(catalog.saveCustomItem(r.body(CatalogItem.class))))
                .DELETE("/api/catalog", r -> {
                    ProtocolFamily pf = parseFamily(r.param("protocol").orElse("DLMS_COSEM"));
                    String code = r.param("code").orElseThrow(() -> new IllegalArgumentException("code is required"));
                    catalog.deleteCustomItem(pf != null ? pf : ProtocolFamily.DLMS_COSEM, code);
                    return ServerResponse.ok().body(Map.of("ok", true));
                })
                .GET("/api/catalog/explain", r -> {
                    ProtocolFamily pf = parseFamily(r.param("protocol").orElse(null));
                    String code = r.param("code").orElse("");
                    return catalog.explain(pf, code)
                            .map(res -> ServerResponse.ok().body((Object) res))
                            .orElseGet(() -> ServerResponse.badRequest().body(Map.of("ok", false, "message", "Unknown code format")));
                })
                .GET("/api/catalog/sample-frame", r -> {
                    ProtocolFamily pf = parseFamily(r.param("protocol").orElse("DLMS_COSEM"));
                    String code = r.param("code").orElse("");
                    MeterProfile prof = r.param("meterAddr").map(mgr::findProfileByAddr).orElse(null);
                    return catalog.buildSampleFrame(pf, code, null, null, prof, true)
                            .map(hex -> ServerResponse.ok().body((Object) Map.of("protocol", pf, "code", code, "frameHex", hex)))
                            .orElseGet(() -> ServerResponse.badRequest().body(Map.of("ok", false, "message", "Unable to build sample frame")));
                })
                .POST("/api/decoder/decode", r -> handleDecode(r, mgr, decoder, catalog))
                .POST("/api/tools/decode", r -> handleDecode(r, mgr, decoder, catalog))
                .GET("/api/logs/live", r -> ServerResponse.ok().body(
                        broadcaster.getLogHistory(r.param("meterAddr").orElse(null))))
                .GET("/api/logs", r -> {
                    logWriter.flushNow();
                    String addr = r.param("meterAddr").orElse(null);
                    String obis = r.param("obis").orElse(null);
                    String level = r.param("level").orElse(null);
                    String dir = r.param("direction").orElse(null);
                    int limit = r.param("limit").map(Integer::parseInt).orElse(100);
                    int offset = r.param("offset").map(Integer::parseInt).orElse(0);
                    return ServerResponse.ok().body(Map.of(
                            "total", logWriter.count(),
                            "items", logWriter.query(addr, obis, level, dir, limit, offset)
                    ));
                })
                .DELETE("/api/logs", r -> {
                    broadcaster.clearLogs();
                    return ServerResponse.ok().body(Map.of("ok", true));
                })
                .GET("/api/loadtest", r -> ServerResponse.ok().body(
                        loadTest.snapshot(mgr.countOnlineMeters(), mgr.listMeters().size())))
                .POST("/api/loadtest/toggle", r -> {
                    loadTest.setEnabled(r.body(TogglePayload.class).enabled());
                    return ServerResponse.ok().body(loadTest.snapshot(mgr.countOnlineMeters(), mgr.listMeters().size()));
                })
                .POST("/api/loadtest/reset", r -> {
                    loadTest.reset();
                    return ServerResponse.ok().body(loadTest.snapshot(mgr.countOnlineMeters(), mgr.listMeters().size()));
                })
                .onError(NoSuchElementException.class, (e, r) -> ServerResponse.status(404).body(Map.of("ok", false, "message", String.valueOf(e.getMessage()))))
                .onError(IllegalArgumentException.class, (e, r) -> ServerResponse.badRequest().body(Map.of("ok", false, "message", String.valueOf(e.getMessage()))))
                .build();
    }

    private static ServerResponse healthResponse(MeterManager mgr, DcuTopologyService dcus, LoadTestService loadTest) {
        return ServerResponse.ok().body(Map.of(
                "status", "UP",
                "version", "0.1.0",
                "engine", "MeterTwin Core 0.1.0",
                "channels", mgr.listChannels().size(),
                "listeningChannels", mgr.countListeningChannels(),
                "meters", mgr.listMeters().size(),
                "onlineMeters", mgr.countOnlineMeters(),
                "dcus", dcus.listDcus().size(),
                "loadTestEnabled", loadTest.isEnabled()
        ));
    }

    private static ServerResponse handleDecode(
            ServerRequest r,
            MeterManager mgr,
            DlmsFrameDecoderService decoder,
            ProtocolCatalogService catalog) throws Exception {
        DecodePayload p = r.body(DecodePayload.class);
        MeterProfile baseProf = p.profile() != null ? p.profile()
                : (p.meterAddr() != null && !p.meterAddr().isBlank() ? mgr.findProfileByAddr(p.meterAddr()) : null);
        MeterProfile prof = baseProf != null ? baseProf.copy() : null;
        if ((p.blockCipherKey() != null && !p.blockCipherKey().isBlank())
                || (p.authenticationKey() != null && !p.authenticationKey().isBlank())
                || (p.systemTitle() != null && !p.systemTitle().isBlank())) {
            if (prof == null) prof = new MeterProfile();
            if (p.blockCipherKey() != null && !p.blockCipherKey().isBlank()) prof.setBlockCipherKey(p.blockCipherKey().trim());
            if (p.authenticationKey() != null && !p.authenticationKey().isBlank()) prof.setAuthenticationKey(p.authenticationKey().trim());
            if (p.systemTitle() != null && !p.systemTitle().isBlank()) prof.setServerSystemTitle(p.systemTitle().trim());
        }
        DlmsFrameDecoderService.DecodeResult res = decoder.decode(p.hex(), prof);
        List<Map<String, Object>> details = new ArrayList<>();
        if (res.obisList() != null) {
            for (String obis : res.obisList()) {
                CatalogItem item = catalog.findByProtocolAndCode(ProtocolFamily.DLMS_COSEM, obis).orElse(null);
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("obis", obis);
                m.put("nameZh", item != null ? item.nameZh() : obis);
                m.put("nameEn", item != null ? item.nameEn() : obis);
                m.put("classId", item != null ? item.classId() : null);
                details.add(m);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", res.ok());
        out.put("protocol", res.protocol());
        out.put("frameType", res.frameType());
        out.put("summary", res.summary());
        out.put("obisList", res.obisList());
        out.put("obisDetails", details);
        out.put("xml", res.xml());
        out.put("rawHex", res.rawHex());
        out.put("error", res.error());
        return ServerResponse.ok().body(out);
    }

    private static ProtocolFamily parseFamily(String raw) {
        if (raw == null || raw.isBlank() || "ALL".equalsIgnoreCase(raw)) {
            return null;
        }
        return ProtocolFamily.valueOf(raw.trim().toUpperCase());
    }
}
