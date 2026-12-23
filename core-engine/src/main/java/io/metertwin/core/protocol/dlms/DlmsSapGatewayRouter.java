package io.metertwin.core.protocol.dlms;

import io.metertwin.core.spi.EventPushPayload;
import io.metertwin.core.spi.FrameReply;
import io.metertwin.core.spi.ProtocolFamily;
import io.metertwin.core.spi.ProtocolSession;

import java.nio.ByteBuffer;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;

/**
 * Routes standard DLMS Wrapper frames by Server SAP (bytes 4..5) without a 0xE6 envelope.
 */
public final class DlmsSapGatewayRouter implements ProtocolSession {

    private final int dcuSap;
    private final ProtocolSession local;
    private final Map<Integer, ProtocolSession> childrenBySap;
    private final BiConsumer<String, String> log;

    public DlmsSapGatewayRouter(int dcuSap, ProtocolSession local, Map<Integer, ProtocolSession> childrenBySap, BiConsumer<String, String> log) {
        this.dcuSap = dcuSap;
        this.local = local;
        this.childrenBySap = Map.copyOf(childrenBySap);
        this.log = log;
    }

    @Override
    public ProtocolFamily protocol() {
        return ProtocolFamily.DLMS_COSEM;
    }

    @Override
    public void resetSession() {
        local.resetSession();
        childrenBySap.values().forEach(ProtocolSession::resetSession);
    }

    @Override
    public Optional<byte[]> buildEventPushFrame(EventPushPayload payload) {
        return local.buildEventPushFrame(payload);
    }

    @Override
    public byte[] processFrame(byte[] frame) {
        FrameReply r = processFrameWithDelay(frame);
        return r == null ? null : r.bytes();
    }

    @Override
    public FrameReply processFrameWithDelay(byte[] frame) {
        if (frame == null || frame.length < 8 || frame[0] != 0 || frame[1] != 1) {
            return local.processFrameWithDelay(frame);
        }
        int targetSap = Short.toUnsignedInt(ByteBuffer.wrap(frame, 4, 2).getShort());
        if (targetSap == dcuSap || !childrenBySap.containsKey(targetSap)) {
            return local.processFrameWithDelay(frame);
        }
        ProtocolSession child = childrenBySap.get(targetSap);
        FrameReply reply = child.processFrameWithDelay(frame);
        log.accept("SAP-" + targetSap, reply != null ? "SAP 路由子表已应答" : "SAP 路由子表无响应");
        return reply;
    }
}
