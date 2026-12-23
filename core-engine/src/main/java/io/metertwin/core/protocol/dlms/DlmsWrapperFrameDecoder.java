package io.metertwin.core.protocol.dlms;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;

import java.util.List;

/**
 * Splits incoming TCP byte stream into complete IEC 62056-47 Wrapper frames,
 * falling back to passing raw readable bytes through for non-Wrapper payloads.
 */
public class DlmsWrapperFrameDecoder extends ByteToMessageDecoder {

    private static final int WRAPPER_HEADER_LEN = 8;


    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
        // Mini-E login is NUL terminated. Keep credentials together even when TCP splits the frame.
        int start = in.readerIndex();
        if (in.readableBytes() >= 2 && (in.getUnsignedByte(start) & 0xF0) == 0x80 && in.getByte(start + 1) == 'L') {
            int end = in.indexOf(start + 2, in.writerIndex(), (byte) 0);
            if (end < 0 && in.readableBytes() <= 1024) return;
            if (end < 0 || end - start > 1024) {
                throw new io.netty.handler.codec.TooLongFrameException("EDMI 登录帧超长");
            }
            // The simulator only needs the header to report the protocol mismatch.
            out.add(new byte[]{in.readByte(), in.readByte()});
            in.skipBytes(end - start - 1);
            return;
        }
        if (in.readableBytes() < WRAPPER_HEADER_LEN) {
            if (in.readableBytes() >= 2 && in.getUnsignedShort(in.readerIndex()) != 1) {
                byte[] raw = new byte[in.readableBytes()];
                in.readBytes(raw);
                out.add(raw);
            }
            return;
        }

        int version = in.getUnsignedShort(in.readerIndex());
        if (version == 1) {
            int payloadLen = in.getUnsignedShort(in.readerIndex() + 6);

            int totalLen = WRAPPER_HEADER_LEN + payloadLen;
            if (in.readableBytes() < totalLen) {
                return;
            }
            byte[] frame = new byte[totalLen];
            in.readBytes(frame);
            out.add(frame);
        } else {
            byte[] raw = new byte[in.readableBytes()];
            in.readBytes(raw);
            out.add(raw);
        }
    }
}

