package io.metertwin.core.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * DLMS Class 18 (Image Transfer, 0.0.44.0.0.255) state machine and fault simulation config.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ImageTransferState {
    @Builder.Default
    private boolean enabled = true;

    @Builder.Default
    private int blockSize = 256;

    /**
     * DLMS ImageTransferStatus:
     * 0=NOT_INITIATED, 1=INITIATED, 2=VERIFICATION_INITIATED, 3=VERIFICATION_SUCCESSFUL,
     * 4=VERIFICATION_FAILED, 5=ACTIVATION_INITIATED, 6=ACTIVATION_SUCCESSFUL, 7=ACTIVATION_FAILED
     */
    @Builder.Default
    private int status = 0;

    @Builder.Default
    private String imageIdentifier = "";

    @Builder.Default
    private long imageSize = 0L;

    @Builder.Default
    private int totalBlocks = 0;

    @Builder.Default
    private Set<Integer> receivedBlocks = new LinkedHashSet<>();

    /** Block numbers configured to be dropped ONCE to test HES resume/retransmit. */
    @Builder.Default
    private Set<Integer> simulatedMissingBlocks = new LinkedHashSet<>();

    /** Tracks which simulated missing blocks have already been dropped once. */
    @Builder.Default
    private Set<Integer> droppedOnceBlocks = new LinkedHashSet<>();

    @Builder.Default
    private boolean simulateVerifyFail = false;

    @Builder.Default
    private boolean simulateActivateFail = false;

    @Builder.Default
    private String activeFirmwareVersion = "";

    @Builder.Default
    private long updatedAtMs = 0L;

    public int firstMissingBlock() {
        if (totalBlocks <= 0) {
            return 0;
        }
        Set<Integer> recv = receivedBlocks != null ? receivedBlocks : Set.of();
        for (int i = 0; i < totalBlocks; i++) {
            if (!recv.contains(i)) {
                return i;
            }
        }
        return totalBlocks;
    }

    public String transferStatusBitString() {
        if (totalBlocks <= 0) {
            return "";
        }
        Set<Integer> recv = receivedBlocks != null ? receivedBlocks : Set.of();
        StringBuilder sb = new StringBuilder(totalBlocks);
        for (int i = 0; i < totalBlocks; i++) {
            sb.append(recv.contains(i) ? '1' : '0');
        }
        return sb.toString();
    }

    public boolean allBlocksTransferred() {
        if (totalBlocks <= 0) return false;
        Set<Integer> recv = receivedBlocks != null ? receivedBlocks : Set.of();
        for (int i = 0; i < totalBlocks; i++) {
            if (!recv.contains(i)) return false;
        }
        return true;
    }

    public String statusLabel() {
        return switch (status) {
            case 0 -> "未启动 (NOT_INITIATED)";
            case 1 -> "传输中 (INITIATED)";
            case 2 -> "校验中 (VERIFYING)";
            case 3 -> "校验成功 (VERIFIED)";
            case 4 -> "校验失败 (VERIFY_FAILED)";
            case 5 -> "激活中 (ACTIVATING)";
            case 6 -> "激活成功 (ACTIVATED)";
            case 7 -> "激活失败 (ACTIVATE_FAILED)";
            default -> "状态#" + status;
        };
    }

    public ImageTransferState copy() {
        return ImageTransferState.builder()
                .enabled(enabled)
                .blockSize(blockSize)
                .status(status)
                .imageIdentifier(imageIdentifier)
                .imageSize(imageSize)
                .totalBlocks(totalBlocks)
                .receivedBlocks(receivedBlocks != null ? new LinkedHashSet<>(receivedBlocks) : new LinkedHashSet<>())
                .simulatedMissingBlocks(simulatedMissingBlocks != null ? new LinkedHashSet<>(simulatedMissingBlocks) : new LinkedHashSet<>())
                .droppedOnceBlocks(droppedOnceBlocks != null ? new LinkedHashSet<>(droppedOnceBlocks) : new LinkedHashSet<>())
                .simulateVerifyFail(simulateVerifyFail)
                .simulateActivateFail(simulateActivateFail)
                .activeFirmwareVersion(activeFirmwareVersion)
                .updatedAtMs(updatedAtMs)
                .build();
    }
}
