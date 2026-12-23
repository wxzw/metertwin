package io.metertwin.core.protocol.edmi;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.CorruptedFrameException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;

/**
 * Netty frame decoder for EDMI Mini-E TCP command streams.
 * Login frames carry credentials and are validated immediately without logging raw payloads.
 */
public final class EdmiMiniEDecoder extends ByteToMessageDecoder {

    private final byte[] expectedCredentials;

    public EdmiMiniEDecoder(String password) {
        String safePwd = password != null ? password : "";
        this.expectedCredentials = ("ADMIN," + safePwd).getBytes(StandardCharsets.US_ASCII);
    }

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
        if (in.readableBytes() < 2) {
            return;
        }
        int start = in.readerIndex();
        if ((in.getUnsignedByte(start) & 0xF0) != 0x80) {
            throw new CorruptedFrameException("Invalid EDMI Mini-E frame header");
        }
        int tag = in.getUnsignedByte(start + 1);
        switch (tag) {
            case 'L' -> {
                int end = in.indexOf(start + 2, in.writerIndex(), (byte) 0);
                if ((end < 0 ? in.writerIndex() : end) - start > 1024) {
                    throw new CorruptedFrameException("EDMI Mini-E login frame exceeds max length");
                }
                if (end < 0) {
                    return;
                }
                byte[] credentials = new byte[end - start - 2];
                in.getBytes(start + 2, credentials);
                boolean valid = MessageDigest.isEqual(expectedCredentials, credentials);
                Arrays.fill(credentials, (byte) 0);
                out.add(new byte[]{in.getByte(start), 'L', (byte) (valid ? 1 : 0)});
                in.skipBytes(end - start + 1);
            }
            case 'R', 'X', 6 -> {
                int length = tag == 'R' ? 4 : 2;
                if (in.readableBytes() < length) {
                    return;
                }
                byte[] frame = new byte[length];
                in.readBytes(frame);
                out.add(frame);
            }
            default -> throw new CorruptedFrameException("Unsupported EDMI Mini-E request tag: " + tag);
        }
    }
}
