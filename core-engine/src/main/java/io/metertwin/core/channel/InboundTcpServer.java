package io.metertwin.core.channel;

import io.metertwin.core.dialect.TransportDialectCodec;
import io.metertwin.core.model.ChannelConfig;
import io.metertwin.core.model.VirtualMeterRuntime;
import io.metertwin.core.protocol.dlms.DlmsWrapperFrameDecoder;
import io.metertwin.core.sim.LoadTestService;
import io.metertwin.core.spi.FrameReply;
import io.metertwin.core.spi.ProtocolSession;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import lombok.extern.slf4j.Slf4j;

import java.net.InetSocketAddress;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * Local TCP server listener enabling external clients (e.g. GXDLMSDirector, Gurux scripts)
 * to poll virtual meters directly without requiring a head-end TCP server.
 */
@Slf4j
public class InboundTcpServer {

    public record MeterRouteTarget(
            String meterId,
            String logicalAddr,
            VirtualMeterRuntime runtime,
            ProtocolSession session
    ) {}

    public interface ListenerCallbacks {
        void onLog(String meterId, String logicalAddr, String direction, String level, String icon, String summary, String hex);
        void onStateChanged(String meterId);
    }

    private final ChannelConfig channelConfig;
    private final EventLoopGroup bossGroup;
    private final EventLoopGroup workerGroup;
    private final ScheduledExecutorService scheduler;
    private final Function<Integer, MeterRouteTarget> routeResolver;
    private final ListenerCallbacks callbacks;
    private final LoadTestService loadTestService;

    private final AtomicInteger activeConnections = new AtomicInteger(0);
    private volatile Channel serverChannel;
    private volatile int boundPort;
    private volatile String lastError;

    public InboundTcpServer(
            ChannelConfig channelConfig,
            EventLoopGroup bossGroup,
            EventLoopGroup workerGroup,
            ScheduledExecutorService scheduler,
            Function<Integer, MeterRouteTarget> routeResolver,
            ListenerCallbacks callbacks,
            LoadTestService loadTestService) {
        this.channelConfig = channelConfig;
        this.bossGroup = bossGroup;
        this.workerGroup = workerGroup;
        this.scheduler = scheduler;
        this.routeResolver = routeResolver;
        this.callbacks = callbacks;
        this.loadTestService = loadTestService;
    }

    public synchronized void start() {
        if (isListening()) {
            return;
        }
        lastError = null;
        try {
            ServerBootstrap bootstrap = new ServerBootstrap();
            bootstrap.group(bossGroup, workerGroup)
                    .channel(NioServerSocketChannel.class)
                    .option(ChannelOption.SO_BACKLOG, 128)
                    .childOption(ChannelOption.TCP_NODELAY, true)
                    .childOption(ChannelOption.SO_KEEPALIVE, true)
                    .childHandler(new ChannelInitializer<SocketChannel>() {
                        @Override
                        protected void initChannel(SocketChannel ch) {
                            ch.pipeline().addLast(new DlmsWrapperFrameDecoder());
                            ch.pipeline().addLast(new InboundConnectionHandler());
                        }
                    });

            Channel ch = bootstrap.bind(channelConfig.getHost(), channelConfig.getPort()).sync().channel();
            this.serverChannel = ch;
            InetSocketAddress addr = (InetSocketAddress) ch.localAddress();
            this.boundPort = addr.getPort();
            log.info("Inbound TCP listener '{}' started on {}:{}", channelConfig.getName(), channelConfig.getHost(), boundPort);
        } catch (Exception e) {
            this.lastError = e.getMessage();
            throw new IllegalStateException("Failed to start TCP listener on "
                    + channelConfig.getHost() + ":" + channelConfig.getPort() + " — " + e.getMessage(), e);
        }
    }

    public synchronized void stop() {
        Channel ch = this.serverChannel;
        this.serverChannel = null;
        this.boundPort = 0;
        if (ch != null) {
            ch.close().syncUninterruptibly();
            log.info("Inbound TCP listener '{}' stopped", channelConfig.getName());
        }
    }

    public boolean isListening() {
        return serverChannel != null && serverChannel.isActive();
    }

    public int getBoundPort() {
        return isListening() ? boundPort : 0;
    }

    public int getActiveConnections() {
        return activeConnections.get();
    }

    public String getLastError() {
        return lastError;
    }

    private class InboundConnectionHandler extends SimpleChannelInboundHandler<byte[]> {
        private final Set<MeterRouteTarget> touchedTargets = ConcurrentHashMap.newKeySet();

        @Override
        public void channelActive(ChannelHandlerContext ctx) {
            activeConnections.incrementAndGet();
        }

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, byte[] frame) {
            Integer serverSap = extractWrapperServerSap(frame);
            MeterRouteTarget target = routeResolver.apply(serverSap);
            if (target == null) {
                callbacks.onLog(null, null, "SYS", "WARN", "⚠️",
                        "No meter bound to inbound channel " + channelConfig.getId()
                                + (serverSap != null ? " (Server SAP " + serverSap + ")" : ""), null);
                return;
            }
            touchedTargets.add(target);

            if (frame.length < 8 || frame[0] != 0 || frame[1] != 1) {
                callbacks.onLog(target.meterId(), target.logicalAddr(), "DOWN", "WARN", "📩",
                        "Ignored non-Wrapper inbound frame (" + frame.length + "B)",
                        TransportDialectCodec.toSpacedHex(frame));
                return;
            }

            callbacks.onLog(target.meterId(), target.logicalAddr(), "DOWN", "INFO", "📩",
                    "Inbound DLMS request (" + frame.length + "B, SAP " + serverSap + ")",
                    TransportDialectCodec.toSpacedHex(frame));

            if (target.runtime().isSimulateTimeout()) {
                callbacks.onLog(target.meterId(), target.logicalAddr(), "SYS", "WARN", "⏱️",
                        "Timeout simulation enabled; dropping inbound request", null);
                return;
            }

            long t0 = System.nanoTime();
            FrameReply reply = target.session().processFrameWithDelay(frame);
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
            if (loadTestService != null) {
                loadTestService.recordExchange(elapsedMs,
                        reply != null && reply.bytes() != null && reply.bytes().length > 0, false);
            }
            callbacks.onStateChanged(target.meterId());

            if (reply != null && reply.bytes() != null && reply.bytes().length > 0) {
                byte[] payload = reply.bytes();
                long delayMs = reply.delayMs();
                if (delayMs > 0) {
                    callbacks.onLog(target.meterId(), target.logicalAddr(), "SYS", "WARN", "🐢",
                            "Delaying inbound DLMS reply by " + delayMs + "ms (" + payload.length + "B)", null);
                    scheduler.schedule(() -> {
                        if (ctx.channel().isActive()) {
                            ctx.writeAndFlush(Unpooled.wrappedBuffer(payload));
                            callbacks.onLog(target.meterId(), target.logicalAddr(), "UP", "INFO", "📤",
                                    "Sent delayed inbound DLMS reply (" + payload.length + "B)",
                                    TransportDialectCodec.toSpacedHex(payload));
                        }
                    }, delayMs, TimeUnit.MILLISECONDS);
                } else {
                    ctx.writeAndFlush(Unpooled.wrappedBuffer(payload));
                    callbacks.onLog(target.meterId(), target.logicalAddr(), "UP", "INFO", "📤",
                            "Sent inbound DLMS reply (" + payload.length + "B)",
                            TransportDialectCodec.toSpacedHex(payload));
                }
            }
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            activeConnections.decrementAndGet();
            for (MeterRouteTarget target : touchedTargets) {
                target.session().resetSession();
            }
            touchedTargets.clear();
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            log.debug("Inbound TCP error on {}: {}", channelConfig.getId(), cause.getMessage());
            ctx.close();
        }
    }

    public static Integer extractWrapperServerSap(byte[] frame) {
        if (frame == null || frame.length < 8) {
            return null;
        }
        if (frame[0] != 0x00 || frame[1] != 0x01) {
            return null;
        }
        return ((frame[4] & 0xFF) << 8) | (frame[5] & 0xFF);
    }
}
