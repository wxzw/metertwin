package io.metertwin.core.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class VirtualMeterRuntime {
    private String meterId;
    private String logicalAddr;

    @Builder.Default
    private volatile ConnectionStatus status = ConnectionStatus.OFFLINE;

    private volatile Long lastLoginTime;
    private volatile Long lastHeartbeatTime;
    private volatile Long lastHeartbeatAckTime;

    @Builder.Default
    private volatile long timeOffsetSeconds = 0L;

    @Builder.Default
    private volatile boolean relayClosed = true;

    /**
     * 0 = Disconnected, 1 = Connected, 2 = ReadyForReconnection
     */
    @Builder.Default
    private volatile int controlState = 1;

    @Builder.Default
    private volatile long invocationCounter = 1L;

    @Builder.Default
    private volatile boolean simulateTimeout = false;

    @Builder.Default
    private volatile boolean simulateRelayFail = false;

    private volatile String lastError;
}
