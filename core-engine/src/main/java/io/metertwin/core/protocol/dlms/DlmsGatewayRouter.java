package io.metertwin.core.protocol.dlms;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Map;
import java.util.function.BiConsumer;

import io.metertwin.core.spi.EventPushPayload;
import io.metertwin.core.spi.FrameReply;
import io.metertwin.core.spi.ProtocolFamily;
import io.metertwin.core.spi.ProtocolSession;
import java.util.Optional;

/** One Wrapper stream, separate association and state per physical address. */
public final class DlmsGatewayRouter implements ProtocolSession {
    private final ProtocolSession local;
    private final Map<String, ProtocolSession> children;
    private final BiConsumer<String, String> log;

    public DlmsGatewayRouter(ProtocolSession local, Map<String, ProtocolSession> children, BiConsumer<String, String> log) {
        this.local = local;
        this.children = Map.copyOf(children);
        this.log = log;
    }

    @Override
    public ProtocolFamily protocol() {
        return ProtocolFamily.DLMS_COSEM;
    }

    @Override
    public void resetSession() {
        local.resetSession();
        children.values().forEach(ProtocolSession::resetSession);
    }

    @Override
    public Optional<byte[]> buildEventPushFrame(EventPushPayload payload) {
        return local.buildEventPushFrame(payload);
    }

    @Override
    public byte[] processFrame(byte[] frame) {
        FrameReply reply = processFrameWithDelay(frame);
        return reply == null ? null : reply.bytes();
    }

    @Override
    public FrameReply processFrameWithDelay(byte[] frame) {
        if (frame.length < 9 || frame[0] != 0 || frame[1] != 1 ||
                Short.toUnsignedInt(ByteBuffer.wrap(frame).getShort(6)) != frame.length - 8) return null;
        if ((frame[8] & 255) != 0xe6) return local.processFrameWithDelay(frame);
        if (frame.length < 12) return null;
        int size = frame[10] & 255;
        int offset = 11 + size;
        if (size == 0 || offset >= frame.length) return null;
        String address = size == 2 ? HexFormat.of().withUpperCase().formatHex(frame, 11, offset)
                : new String(frame, 11, size, StandardCharsets.US_ASCII);
        ProtocolSession target = children.get(address);
        byte[] reply;
        long delayMs = 0L;
        if (target == null) {
            log.accept(address, "未挂接，返回空透传应答");
            reply = new byte[]{0, 1, frame[4], frame[5], frame[2], frame[3], 0, 0};
        } else {
            int len = frame.length - offset;
            byte[] request = ByteBuffer.allocate(8 + len).put(frame, 0, 6).putShort((short) len)
                    .put(frame, offset, len).array();
            FrameReply childReply = target.processFrameWithDelay(request);
            if (childReply == null || childReply.bytes() == null || childReply.bytes().length < 9
                    || childReply.bytes().length - 8 + size + 3 > 65535) {
                log.accept(address, "从表未应答");
                return null;
            }
            reply = childReply.bytes();
            delayMs = childReply.delayMs();
            log.accept(address, "已透传 · 请求 " + len + " B / 应答 " + (reply.length - 8) + " B");
        }
        int length = offset - 8 + reply.length - 8;
        byte[] wrapped = ByteBuffer.allocate(8 + length).put(reply, 0, 6).putShort((short) length)
                .put((byte) 0xe7).put(frame, 9, size + 2).put(reply, 8, reply.length - 8).array();
        return new FrameReply(wrapped, delayMs);
    }
}
