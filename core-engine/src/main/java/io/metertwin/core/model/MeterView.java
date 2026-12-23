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
public class MeterView {
    private static final DateTimeFormatter ISO_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    private VirtualMeterConfig config;
    private VirtualMeterRuntime runtime;
    private String meterTimeIso;
    private MeterSimSnapshot sim;

    public static MeterView from(VirtualMeterConfig config, VirtualMeterRuntime runtime) {
        return from(config, runtime, null);
    }

    public static MeterView from(VirtualMeterConfig config, VirtualMeterRuntime runtime, MeterSimSnapshot sim) {
        long offset = runtime != null ? runtime.getTimeOffsetSeconds() : 0L;
        String timeStr = ISO_FMT.format(VirtualClockService.currentNow().plusSeconds(offset));
        return MeterView.builder()
                .config(config)
                .runtime(runtime)
                .meterTimeIso(timeStr)
                .sim(sim)
                .build();
    }
}
