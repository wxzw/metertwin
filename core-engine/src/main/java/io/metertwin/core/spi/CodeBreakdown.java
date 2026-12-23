package io.metertwin.core.spi;

import java.util.List;

public record CodeBreakdown(
        ProtocolFamily protocol,
        String normalizedCode,
        String standardCode,
        String hexCode,
        String summaryZh,
        String summaryEn,
        boolean vendorSpecific,
        List<Segment> segments
) {
    public record Segment(
            String key,
            String rawValue,
            String labelZh,
            String labelEn,
            String meaningZh,
            String meaningEn
    ) {}
}
