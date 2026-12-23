package io.metertwin.core.spi;

public interface EventPushProvider {
    boolean sendPushFrameByAddr(String logicalAddr, byte[] frame, String summary);
}
