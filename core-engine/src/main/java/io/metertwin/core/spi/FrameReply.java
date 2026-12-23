package io.metertwin.core.spi;

public record FrameReply(byte[] bytes, long delayMs) {
    public FrameReply(byte[] bytes) {
        this(bytes, 0L);
    }
}
