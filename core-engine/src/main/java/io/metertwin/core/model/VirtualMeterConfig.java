package io.metertwin.core.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class VirtualMeterConfig {
    private String id;
    private String logicalAddr;
    private String name;
    private String channelId;
    private String templateId;
    private boolean autoOnline;
    private MeterProfile profile;
}
