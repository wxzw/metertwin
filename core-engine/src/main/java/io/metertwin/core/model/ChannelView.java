package io.metertwin.core.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelView {
    private ChannelConfig config;
    private boolean listening;
    private int boundPort;
    private int activeConnections;
    private int meterCount;
    private int onlineMeterCount;
    private String lastError;
}
