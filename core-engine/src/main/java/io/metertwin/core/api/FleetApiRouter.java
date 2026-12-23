package io.metertwin.core.api;

import io.metertwin.core.importer.CsvArchiveImporter;
import io.metertwin.core.importer.QuickPasteImporter;
import io.metertwin.core.importer.WorkspaceBundleService;
import io.metertwin.core.model.ChannelConfig;
import io.metertwin.core.model.DcuConfig;
import io.metertwin.core.service.DcuTopologyService;
import io.metertwin.core.service.MeterManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

import java.util.Map;
import java.util.NoSuchElementException;

@Configuration
public class FleetApiRouter {

    @Bean
    public RouterFunction<ServerResponse> fleetEndpoints(
            MeterManager mgr,
            DcuTopologyService dcus,
            QuickPasteImporter quickPaste,
            CsvArchiveImporter csvImporter,
            WorkspaceBundleService bundleService) {

        return RouterFunctions.route()
                .GET("/api/templates", r -> ServerResponse.ok().body(mgr.listTemplates()))
                .GET("/api/channels", r -> ServerResponse.ok().body(mgr.listChannels()))
                .POST("/api/channels", r -> ServerResponse.ok().body(mgr.saveChannel(r.body(ChannelConfig.class))))
                .PUT("/api/channels/{cid}", r -> {
                    ChannelConfig body = r.body(ChannelConfig.class);
                    body.setId(r.pathVariable("cid"));
                    return ServerResponse.ok().body(mgr.saveChannel(body));
                })
                .DELETE("/api/channels/{cid}", r -> {
                    mgr.deleteChannel(r.pathVariable("cid"));
                    return ServerResponse.ok().body(Map.of("ok", true));
                })
                .POST("/api/channels/{cid}/start", r -> ServerResponse.ok().body(mgr.startChannel(r.pathVariable("cid"))))
                .POST("/api/channels/{cid}/stop", r -> ServerResponse.ok().body(mgr.stopChannel(r.pathVariable("cid"))))
                .GET("/api/meters", r -> ServerResponse.ok().body(mgr.listMeters()))
                .GET("/api/meters/paged", r -> ServerResponse.ok().body(mgr.listMetersPaged(
                        r.param("page").map(Integer::parseInt).orElse(1),
                        r.param("size").map(Integer::parseInt).orElse(20),
                        r.param("status").orElse("ALL"),
                        r.param("q").orElse(""),
                        r.param("channelId").orElse("ALL"),
                        r.param("persona").orElse("ALL"),
                        r.param("condition").orElse("ALL"),
                        r.param("sort").orElse("online")
                )))
                .POST("/api/meters", r -> ServerResponse.ok().body(mgr.createMeter(r.body(MeterManager.CreateMeterRequest.class))))
                .POST("/api/meters/batch", r -> ServerResponse.ok().body(mgr.batchCreateMeters(r.body(MeterManager.BatchCreateRequest.class))))
                .POST("/api/meters/batch-create", r -> ServerResponse.ok().body(mgr.batchCreateMeters(r.body(MeterManager.BatchCreateRequest.class))))
                .PUT("/api/meters/{mid}", r -> ServerResponse.ok().body(
                        mgr.updateMeter(r.pathVariable("mid"), r.body(MeterManager.UpdateMeterRequest.class))))
                .DELETE("/api/meters/{mid}", r -> {
                    mgr.deleteMeter(r.pathVariable("mid"));
                    return ServerResponse.ok().body(Map.of("ok", true));
                })
                .POST("/api/meters/{mid}/online", r -> ServerResponse.ok().body(mgr.online(r.pathVariable("mid"))))
                .POST("/api/meters/{mid}/offline", r -> ServerResponse.ok().body(mgr.offline(r.pathVariable("mid"))))
                .POST("/api/meters/online-all", r -> {
                    mgr.onlineAll(r.param("channelId").orElse(null));
                    return ServerResponse.ok().body(Map.of("ok", true));
                })
                .POST("/api/meters/offline-all", r -> {
                    mgr.offlineAll(r.param("channelId").orElse(null));
                    return ServerResponse.ok().body(Map.of("ok", true));
                })
                .POST("/api/meters/{mid}/heartbeat", r -> {
                    mgr.triggerHeartbeat(r.pathVariable("mid"));
                    return ServerResponse.ok().body(Map.of("ok", true));
                })
                .POST("/api/meters/{mid}/state", r -> ServerResponse.ok().body(
                        mgr.updateState(r.pathVariable("mid"), r.body(MeterManager.StateUpdateRequest.class))))
                .GET("/api/dcus", r -> ServerResponse.ok().body(dcus.listDcus()))
                .POST("/api/dcus", r -> ServerResponse.ok().body(dcus.createDcu(r.body(DcuTopologyService.CreateDcuRequest.class))))
                .PUT("/api/dcus/{did}", r -> ServerResponse.ok().body(
                        dcus.updateDcu(r.pathVariable("did"), r.body(DcuTopologyService.CreateDcuRequest.class))))
                .DELETE("/api/dcus/{did}", r -> {
                    dcus.deleteDcu(r.pathVariable("did"));
                    return ServerResponse.ok().body(Map.of("ok", true));
                })
                .POST("/api/dcus/{did}/children", r -> ServerResponse.ok().body(
                        dcus.addChild(r.pathVariable("did"), r.body(DcuConfig.ChildNode.class))))
                .POST("/api/dcus/{did}/children/status", r -> {
                    DcuTopologyService.ChildStatusRequest req = r.body(DcuTopologyService.ChildStatusRequest.class);
                    return ServerResponse.ok().body(dcus.setChildrenOnline(r.pathVariable("did"), req.getMeterAddrs(), req.isOnline()));
                })
                .POST("/api/dcus/{did}/children/batch-remove", r -> {
                    DcuTopologyService.ChildBatchRemoveRequest req = r.body(DcuTopologyService.ChildBatchRemoveRequest.class);
                    return ServerResponse.ok().body(dcus.removeChildren(r.pathVariable("did"), req.getMeterAddrs()));
                })
                .DELETE("/api/dcus/{did}/children/{addr}", r -> ServerResponse.ok().body(
                        dcus.removeChild(r.pathVariable("did"), r.pathVariable("addr"))))
                .POST("/api/dcus/{did}/online", r -> ServerResponse.ok().body(dcus.online(r.pathVariable("did"))))
                .POST("/api/dcus/{did}/offline", r -> ServerResponse.ok().body(dcus.offline(r.pathVariable("did"))))
                .POST("/api/dcus/{did}/heartbeat", r -> {
                    dcus.triggerHeartbeat(r.pathVariable("did"));
                    return ServerResponse.ok().body(Map.of("ok", true));
                })
                .POST("/api/dcus/{did}/storm", r -> {
                    DcuTopologyService.FeederStormRequest req = r.body(DcuTopologyService.FeederStormRequest.class);
                    return ServerResponse.ok().body(dcus.triggerFeederStorm(
                            r.pathVariable("did"), req.isPowerDown(), req.getRatioPercent(), req.isPushNow()));
                })
                .POST("/api/import/quick-paste", r -> ServerResponse.ok().body(
                        quickPaste.importText(r.body(QuickPasteImporter.PasteRequest.class))))
                .POST("/api/import/csv/preview", r -> {
                    CsvArchiveImporter.CsvCommitRequest req = r.body(CsvArchiveImporter.CsvCommitRequest.class);
                    return ServerResponse.ok().body(csvImporter.preview(req.csvText(), req.defaultChannelId(), req.defaultTemplateId()));
                })
                .POST("/api/import/csv/commit", r -> ServerResponse.ok().body(
                        csvImporter.commit(r.body(CsvArchiveImporter.CsvCommitRequest.class))))
                .GET("/api/workspace/bundle", r -> ServerResponse.ok().body(bundleService.exportBundle()))
                .POST("/api/workspace/bundle", r -> ServerResponse.ok().body(
                        bundleService.importBundle(
                                r.body(WorkspaceBundleService.WorkspaceBundle.class),
                                r.param("mode").orElse("MERGE"))))
                .GET("/api/workspace/profiles", r -> ServerResponse.ok().body(bundleService.listProfiles()))
                .POST("/api/workspace/profiles/{name}", r -> ServerResponse.ok().body(
                        bundleService.saveProfile(r.pathVariable("name"))))
                .POST("/api/workspace/profiles/{name}/load", r -> ServerResponse.ok().body(
                        bundleService.loadProfile(r.pathVariable("name"))))
                .DELETE("/api/workspace/profiles/{name}", r -> {
                    bundleService.deleteProfile(r.pathVariable("name"));
                    return ServerResponse.ok().body(Map.of("ok", true));
                })
                .onError(NoSuchElementException.class, (e, r) -> ServerResponse.status(404).body(Map.of("ok", false, "message", String.valueOf(e.getMessage()))))
                .onError(IllegalArgumentException.class, (e, r) -> ServerResponse.badRequest().body(Map.of("ok", false, "message", String.valueOf(e.getMessage()))))
                .onError(IllegalStateException.class, (e, r) -> ServerResponse.status(409).body(Map.of("ok", false, "message", String.valueOf(e.getMessage()))))
                .build();
    }
}
