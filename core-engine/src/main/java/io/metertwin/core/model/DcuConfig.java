package io.metertwin.core.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DcuConfig {
    private String id;
    private String logicalAddr;
    private String name;
    private String channelId;
    @Builder.Default
    private String gatewayMode = "WRAPPER_E6_E7";
    private MeterProfile profile;
    @Builder.Default
    private List<ChildNode> children = new ArrayList<>();

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ChildNode {
        private String meterAddr;
        private String routeKey;
        private String modelName;
        private MeterProfile profile;
        @Builder.Default
        private boolean online = true;
    }
}
