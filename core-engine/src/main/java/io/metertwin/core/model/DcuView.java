package io.metertwin.core.model;

import io.metertwin.core.sim.VirtualClockService;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DcuView {
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    private DcuConfig config;
    private VirtualMeterRuntime runtime;
    private int childCount;
    private int onlineChildCount;
    private String dcuTimeIso;

    public static DcuView from(DcuConfig cfg, VirtualMeterRuntime rt) {
        long offset = rt != null ? rt.getTimeOffsetSeconds() : 0L;
        int children = cfg.getChildren() != null ? cfg.getChildren().size() : 0;
        int onlineChildren = cfg.getChildren() != null
                ? (int) cfg.getChildren().stream().filter(DcuConfig.ChildNode::isOnline).count()
                : 0;
        return DcuView.builder()
                .config(cfg)
                .runtime(rt)
                .childCount(children)
                .onlineChildCount(onlineChildren)
                .dcuTimeIso(FMT.format(VirtualClockService.currentNow().plusSeconds(offset)))
                .build();
    }
}
