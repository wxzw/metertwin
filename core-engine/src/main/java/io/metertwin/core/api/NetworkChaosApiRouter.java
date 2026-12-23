package io.metertwin.core.api;

import io.metertwin.core.sim.NetworkChaosService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

import java.nio.charset.StandardCharsets;

@Configuration
public class NetworkChaosApiRouter {

    @Bean
    public RouterFunction<ServerResponse> networkChaosEndpoints(NetworkChaosService chaos) {
        return RouterFunctions.route()
                .GET("/api/network-sim", r -> ServerResponse.ok().body(chaos.snapshot()))
                .POST("/api/network-sim/preset/{presetId}", r ->
                        ServerResponse.ok().body(chaos.applyPreset(r.pathVariable("presetId"))))
                .POST("/api/network-sim/config", r ->
                        ServerResponse.ok().body(chaos.updateConfig(r.body(NetworkChaosService.NetworkChaosConfig.class))))
                .POST("/api/network-sim/reset-stats", r ->
                        ServerResponse.ok().body(chaos.resetStats()))
                .POST("/api/network-sim/pin/{addr}", r ->
                        ServerResponse.ok().body(chaos.togglePin(r.pathVariable("addr"))))
                .POST("/api/network-sim/wave", r ->
                        ServerResponse.ok().body(chaos.triggerManualWave()))
                .GET("/api/network-sim/report.csv", r -> {
                    String csv = chaos.exportSlaReportCsv();
                    return ServerResponse.ok()
                            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"metertwin-sla-report.csv\"")
                            .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                            .body(csv.getBytes(StandardCharsets.UTF_8));
                })
                .build();
    }
}
