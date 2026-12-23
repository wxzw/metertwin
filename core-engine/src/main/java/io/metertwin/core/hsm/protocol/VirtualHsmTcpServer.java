package io.metertwin.core.hsm.protocol;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.ByteToMessageDecoder;
import lombok.extern.slf4j.Slf4j;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;

/**
 * Netty 4 Virtual HSM TCP Server supporting AUTO, CRLF, STX_ETX_LRC (0x02..0x03+LRC), and LEN_PREFIX_2B framing.
 */
@Slf4j
public class VirtualHsmTcpServer {

    public enum WireFrameStyle {
        CRLF,
        STX_ETX_LRC,
        LEN_PREFIX_2B
    }

    public record InboundWireFrame(String text, WireFrameStyle style) {
    }

    private final EventLoopGroup bossGroup = new NioEventLoopGroup(1);
    private final EventLoopGroup workerGroup = new NioEventLoopGroup(2);
    private final AtomicInteger activeConnections = new AtomicInteger(0);
    private final AtomicLong totalRequests = new AtomicLong(0);

    private volatile Channel serverChannel;
    private volatile String configuredMode = "AUTO";
    private volatile int boundPort = -1;
    private volatile String lastBindError = null;

    /**
     * Handler callback: (remoteAddr, rawPayloadText) -> nullable responseText (null means simulate TIMEOUT drop).
     */
    private final BiFunction<String, String, String> commandProcessor;

    public VirtualHsmTcpServer(BiFunction<String, String, String> commandProcessor) {
        this.commandProcessor = commandProcessor;
    }

    public synchronized void start(String host, int port, String framingMode) {
        stopChannelOnly();
        this.configuredMode = framingMode == null ? "AUTO" : framingMode.trim().toUpperCase(Locale.ROOT);
        this.lastBindError = null;
        try {
            ServerBootstrap b = new ServerBootstrap();
            b.group(bossGroup, workerGroup)
                    .channel(NioServerSocketChannel.class)
                    .option(ChannelOption.SO_REUSEADDR, true)
                    .childOption(ChannelOption.TCP_NODELAY, true)
                    .childOption(ChannelOption.SO_KEEPALIVE, true)
                    .childHandler(new ChannelInitializer<SocketChannel>() {
                        @Override
                        protected void initChannel(SocketChannel ch) {
                            ch.pipeline().addLast(new HsmFrameDecoder(configuredMode));
                            ch.pipeline().addLast(new HsmInboundHandler());
                        }
                    });
            String bindHost = (host == null || host.isBlank()) ? "0.0.0.0" : host.trim();
            ChannelFuture f = b.bind(new InetSocketAddress(bindHost, port)).sync();
            this.serverChannel = f.channel();
            this.boundPort = ((InetSocketAddress) this.serverChannel.localAddress()).getPort();
            log.info("Virtual STS HSM TCP Server listening on {}:{} (framing={})", bindHost, this.boundPort, this.configuredMode);
        } catch (Exception e) {
            this.boundPort = -1;
            this.lastBindError = e.getMessage();
            log.warn("Failed to bind Virtual STS HSM TCP port {}:{}: {}", host, port, e.getMessage());
        }
    }

    public synchronized void stopChannelOnly() {
        if (serverChannel != null) {
            try {
                serverChannel.close().syncUninterruptibly();
            } catch (Exception ignored) {
            }
            serverChannel = null;
        }
        boundPort = -1;
    }

    public synchronized void shutdown() {
        stopChannelOnly();
        bossGroup.shutdownGracefully();
        workerGroup.shutdownGracefully();
    }

    public boolean isRunning() {
        Channel ch = this.serverChannel;
        return ch != null && ch.isActive();
    }

    public int getBoundPort() {
        return boundPort;
    }

    public String getLastBindError() {
        return lastBindError;
    }

    public int getActiveConnections() {
        return activeConnections.get();
    }

    public long getTotalRequests() {
        return totalRequests.get();
    }

    private static final class HsmFrameDecoder extends ByteToMessageDecoder {
        private final String mode;

        HsmFrameDecoder(String mode) {
            this.mode = mode;
        }

        @Override
        protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
            if (!in.isReadable()) {
                return;
            }
            // Skip leading CR/LF noise between frames
            while (in.isReadable()) {
                byte b = in.getByte(in.readerIndex());
                if (b == '\r' || b == '\n') {
                    in.readByte();
                } else {
                    break;
                }
            }
            if (!in.isReadable()) {
                return;
            }

            byte first = in.getByte(in.readerIndex());

            // 1. STX (0x02) .. ETX (0x03) + 1-byte LRC
            if ("STX_ETX_LRC".equals(mode) || ("AUTO".equals(mode) && first == 0x02)) {
                if (first != 0x02) {
                    int stxIdx = in.indexOf(in.readerIndex(), in.writerIndex(), (byte) 0x02);
                    if (stxIdx < 0) {
                        in.clear();
                        return;
                    }
                    in.readerIndex(stxIdx);
                }
                int etxIdx = in.indexOf(in.readerIndex() + 1, in.writerIndex(), (byte) 0x03);
                if (etxIdx < 0) {
                    return; // Wait for ETX
                }
                int payloadLen = etxIdx - (in.readerIndex() + 1);
                in.readByte(); // consume STX
                byte[] bytes = new byte[payloadLen];
                in.readBytes(bytes);
                in.readByte(); // consume ETX
                if (in.isReadable()) {
                    byte next = in.getByte(in.readerIndex());
                    if (next != 0x02) {
                        in.readByte(); // consume LRC byte
                    }
                }
                out.add(new InboundWireFrame(new String(bytes, StandardCharsets.UTF_8).trim(), WireFrameStyle.STX_ETX_LRC));
                return;
            }

            // 2. 2-Byte Big-Endian Length Prefix
            if ("LEN_PREFIX_2B".equals(mode) || ("AUTO".equals(mode) && (first == 0x00 || first == 0x01))) {
                if (in.readableBytes() < 2) {
                    return;
                }
                int len = in.getUnsignedShort(in.readerIndex());
                if (len <= 0 || len > 8192) {
                    in.clear();
                    return;
                }
                if (in.readableBytes() < 2 + len) {
                    return;
                }
                in.skipBytes(2);
                byte[] bytes = new byte[len];
                in.readBytes(bytes);
                out.add(new InboundWireFrame(new String(bytes, StandardCharsets.UTF_8).trim(), WireFrameStyle.LEN_PREFIX_2B));
                return;
            }

            // 3. CRLF or raw single-packet ASCII command
            int lfIdx = in.indexOf(in.readerIndex(), in.writerIndex(), (byte) '\n');
            if (lfIdx >= 0) {
                int len = lfIdx - in.readerIndex();
                byte[] bytes = new byte[len];
                in.readBytes(bytes);
                in.readByte(); // consume LF
                out.add(new InboundWireFrame(new String(bytes, StandardCharsets.UTF_8).trim(), WireFrameStyle.CRLF));
                return;
            }

            if ("AUTO".equals(mode)) {
                String peek = in.toString(StandardCharsets.UTF_8).trim();
                String upper = peek.toUpperCase(Locale.ROOT);
                if (upper.startsWith("SM?") || upper.startsWith("ID?") || upper.equals("PING")
                        || upper.startsWith("TR,") || upper.startsWith("VC,")
                        || upper.startsWith("CM,") || upper.startsWith("MT,")
                        || upper.startsWith("KC,") || upper.startsWith("TK,")) {
                    byte[] bytes = new byte[in.readableBytes()];
                    in.readBytes(bytes);
                    out.add(new InboundWireFrame(new String(bytes, StandardCharsets.UTF_8).trim(), WireFrameStyle.CRLF));
                }
            }
        }
    }

    private final class HsmInboundHandler extends ChannelInboundHandlerAdapter {
        @Override
        public void channelActive(ChannelHandlerContext ctx) {
            activeConnections.incrementAndGet();
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            activeConnections.decrementAndGet();
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (!(msg instanceof InboundWireFrame frame) || frame.text().isEmpty()) {
                return;
            }
            totalRequests.incrementAndGet();
            String remote = ctx.channel().remoteAddress() != null ? ctx.channel().remoteAddress().toString() : "tcp-client";
            String replyText = commandProcessor.apply(remote, frame.text());
            if (replyText == null) {
                // Simulated HSM TIMEOUT fault: intentionally withhold response
                return;
            }
            ByteBuf outBuf = encodeOutbound(replyText, frame.style());
            ctx.writeAndFlush(outBuf);
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            log.debug("Virtual HSM client connection closed on error: {}", cause.getMessage());
            ctx.close();
        }
    }

    public static ByteBuf encodeOutbound(String text, WireFrameStyle style) {
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        return switch (style) {
            case STX_ETX_LRC -> {
                ByteBuf buf = Unpooled.buffer(payload.length + 3);
                buf.writeByte(0x02);
                buf.writeBytes(payload);
                buf.writeByte(0x03);
                int lrc = 0x03;
                for (byte b : payload) {
                    lrc ^= (b & 0xFF);
                }
                buf.writeByte(lrc & 0xFF);
                yield buf;
            }
            case LEN_PREFIX_2B -> {
                ByteBuf buf = Unpooled.buffer(payload.length + 2);
                buf.writeShort(payload.length);
                buf.writeBytes(payload);
                yield buf;
            }
            case CRLF -> Unpooled.copiedBuffer(text + "\r\n", StandardCharsets.UTF_8);
        };
    }
}
