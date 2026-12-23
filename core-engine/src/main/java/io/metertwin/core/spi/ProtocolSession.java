package io.metertwin.core.spi;

import java.util.Optional;

public interface ProtocolSession {
    ProtocolFamily protocol();

    void resetSession();

    byte[] processFrame(byte[] requestFrame);

    default FrameReply processFrameWithDelay(byte[] requestFrame) {
        byte[] bytes = processFrame(requestFrame);
        return bytes == null ? null : new FrameReply(bytes, 0L);
    }

    default Optional<byte[]> buildEventPushFrame(EventPushPayload payload) {
        return Optional.empty();
    }
}
