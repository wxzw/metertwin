package io.metertwin.core.channel;

import io.metertwin.core.dialect.TransportDialect;
import io.metertwin.core.dialect.TransportDialectCodec;
import io.metertwin.core.model.ChannelConfig;
import io.metertwin.core.model.ConnectionStatus;
import io.metertwin.core.model.MeterProfile;
import io.metertwin.core.model.VirtualMeterConfig;
import io.metertwin.core.model.VirtualMeterRuntime;
import io.metertwin.core.protocol.dlms.DlmsGatewayRouter;
import io.metertwin.core.protocol.dlms.DlmsWrapperFrameDecoder;
import io.metertwin.core.protocol.edmi.EdmiMiniEDecoder;
import io.metertwin.core.sim.LoadTestService;
import io.metertwin.core.spi.FrameReply;
import io.metertwin.core.spi.ProtocolFamily;
import io.metertwin.core.spi.ProtocolSession;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

@Slf4j
public class OutboundTcpClient {

    public interface SessionCallbacks {
        void onLog(String direction, String level, String icon, String summary, String hex);
        void onStateChanged();
    }

    private final VirtualMeterConfig config;
    private final VirtualMeterRuntime runtime;
    private final ProtocolSession protocolSession;
    private final EventLoopGroup workerGroup;
    private final ScheduledExecutorService scheduler;
    private final SessionCallbacks callbacks;

    private volatile Channel channel;
    private volatile LoadTestService loadTestService;
    private volatile ChannelConfig currentChannel;
    private volatile ScheduledFuture<?> heartbeatFuture;
    private volatile ScheduledFuture<?> reconnectFuture;
    private volatile boolean silentBlackhole;
    private volatile int chaosDelayMs;
    private volatile double chaosPacketLossProb;
    private volatile boolean suppressAutoReconnect;
    private boolean connectionRequested;
    private long generation;

    public OutboundTcpClient(
            VirtualMeterConfig config,
            VirtualMeterRuntime runtime,
            ProtocolSession protocolSession,
            EventLoopGroup workerGroup,
            ScheduledExecutorService scheduler,
            SessionCallbacks callbacks) {
        this.config = config;
        this.runtime = runtime;
        this.protocolSession = protocolSession;
        this.workerGroup = workerGroup;
        this.scheduler = scheduler;
        this.callbacks = callbacks;
    }

    public void setLoadTestService(LoadTestService loadTestService) {
        this.loadTestService = loadTestService;
    }

    public synchronized void connect(ChannelConfig targetChannel) {
        connectionRequested = true;
        long attempt = ++generation;
        cancelTasks();
        closeChannelQuietly();
        protocolSession.resetSession();
        this.currentChannel = targetChannel;

        runtime.setStatus(ConnectionStatus.CONNECTING);
        runtime.setLastError(null);
        runtime.setLastHeartbeatTime(null);
        runtime.setLastHeartbeatAckTime(null);
        callbacks.onStateChanged();

        Bootstrap bootstrap = new Bootstrap();
        bootstrap.group(workerGroup)
                .channel(NioSocketChannel.class)
                .option(ChannelOption.TCP_NODELAY, true)
                .option(ChannelOption.SO_KEEPALIVE, true)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 5000)
                .handler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        if (protocolSession.protocol() == ProtocolFamily.EDMI_CMD) {
                            ch.pipeline().addLast(new EdmiMiniEDecoder(effectiveProfile().getLlsPassword()));
                        } else {
                            ch.pipeline().addLast(new DlmsWrapperFrameDecoder());
                        }
                        ch.pipeline().addLast(new OutboundHandler(attempt));
                    }
                });

        bootstrap.connect(targetChannel.getHost(), targetChannel.getPort()).addListener((ChannelFuture future) -> {
            synchronized (OutboundTcpClient.this) {
                if (attempt == generation && !future.isSuccess()) {
                    String msg = future.cause() != null ? future.cause().getMessage() : "Connection failed";
                    runtime.setStatus(ConnectionStatus.OFFLINE);
                    runtime.setLastError(msg);
                    callbacks.onLog("SYS", "ERROR", "❌",
                            "Failed to connect to " + targetChannel.getHost() + ":" + targetChannel.getPort() + ": " + msg, null);
                    callbacks.onStateChanged();
                    scheduleReconnectIfNeeded();
                }
            }
        });
    }

    public synchronized void disconnect(boolean manual) {
        connectionRequested = false;
        silentBlackhole = false;
        ++generation;
        cancelTasks();
        closeChannelQuietly();
        protocolSession.resetSession();
        runtime.setStatus(ConnectionStatus.OFFLINE);
        callbacks.onStateChanged();
        if (manual) {
            callbacks.onLog("SYS", "INFO", "🔌", "Meter disconnected manually", null);
        }
    }

    /**
     * Network chaos abrupt TCP drop (SO_LINGER=0 -> RST) without triggering Netty auto-reconnect.
     */
    public synchronized void disconnectAbrupt() {
        connectionRequested = false;
        silentBlackhole = false;
        ++generation;
        cancelTasks();
        Channel ch = this.channel;
        this.channel = null;
        if (ch != null && ch.isOpen()) {
            try {
                ch.config().setOption(ChannelOption.SO_LINGER, 0);
            } catch (Exception ignored) {
            }
            ch.close();
        }
        protocolSession.resetSession();
        runtime.setStatus(ConnectionStatus.OFFLINE);
        callbacks.onStateChanged();
        callbacks.onLog("SYS", "WARN", "⚡", "Network chaos abrupt drop (RST)", null);
    }

    /**
     * Network chaos graceful FIN disconnect without triggering Netty auto-reconnect.
     */
    public synchronized void disconnectByChaos() {
        connectionRequested = false;
        silentBlackhole = false;
        ++generation;
        cancelTasks();
        closeChannelQuietly();
        protocolSession.resetSession();
        runtime.setStatus(ConnectionStatus.OFFLINE);
        callbacks.onStateChanged();
        callbacks.onLog("SYS", "WARN", "🌊", "Network chaos graceful disconnect (FIN)", null);
    }

    /**
     * Silent blackhole (zombie socket): keeps TCP open, suppresses heartbeats and drops all incoming frames.
     */
    public synchronized void setSilentBlackhole(boolean enabled) {
        if (this.silentBlackhole == enabled) {
            return;
        }
        this.silentBlackhole = enabled;
        if (enabled) {
            callbacks.onLog("SYS", "WARN", "🕳️", "Network chaos silent blackhole enabled (heartbeat & replies suppressed)", null);
        } else {
            callbacks.onLog("SYS", "SUCCESS", "📶", "Network chaos silent blackhole cleared (link recovered)", null);
            if (channel != null && channel.isActive()) {
                sendHeartbeatNow();
            }
        }
        callbacks.onStateChanged();
    }

    public boolean isSilentBlackhole() {
        return silentBlackhole;
    }

    public void setChaosImpairment(int extraDelayMs, double packetLossProb, boolean suppressAutoReconnect) {
        this.chaosDelayMs = Math.max(0, extraDelayMs);
        this.chaosPacketLossProb = Math.max(0.0, Math.min(1.0, packetLossProb));
        this.suppressAutoReconnect = suppressAutoReconnect;
    }

    public synchronized boolean sendHeartbeatNow() {
        if (silentBlackhole) {
            return false;
        }
        Channel ch = this.channel;
        if (ch == null || !ch.isActive()) {
            callbacks.onLog("SYS", "WARN", "⚠️", "Not connected; cannot send heartbeat", null);
            return false;
        }
        Optional<byte[]> hbOpt = TransportDialectCodec.buildHeartbeatFrame(
                config.getLogicalAddr(), effectiveProfile(), currentDialect());
        if (hbOpt.isEmpty()) {
            callbacks.onLog("SYS", "INFO", "💓", "Current dialect has no heartbeat frame configured", null);
            return false;
        }
        byte[] hb = hbOpt.get();
        sendBytes(ch, hb);
        runtime.setLastHeartbeatTime(System.currentTimeMillis());
        callbacks.onLog("UP", "INFO", "💓", "Heartbeat frame sent", TransportDialectCodec.toSpacedHex(hb));
        callbacks.onStateChanged();
        return true;
    }

    public synchronized boolean sendPushFrame(byte[] frame, String summary) {
        if (silentBlackhole) {
            return false;
        }
        Channel ch = this.channel;
        if (ch == null || !ch.isActive() || frame == null || frame.length == 0) {
            return false;
        }
        sendBytes(ch, frame);
        callbacks.onLog("UP", "WARN", "🚨", summary, TransportDialectCodec.toSpacedHex(frame));
        callbacks.onStateChanged();
        return true;
    }

    public boolean isActive() {
        return channel != null && channel.isActive();
    }

    public synchronized boolean isConnectionRequested() {
        return connectionRequested;
    }

    private MeterProfile effectiveProfile() {
        return config.getProfile() != null ? config.getProfile() : new MeterProfile();
    }

    private TransportDialect currentDialect() {
        return currentChannel != null ? currentChannel.getDialect() : null;
    }

    private void sendBytes(Channel ch, byte[] data) {
        ByteBuf buf = Unpooled.wrappedBuffer(data);
        ch.writeAndFlush(buf);
    }

    private void startHeartbeatSchedule() {
        Optional<byte[]> probe = TransportDialectCodec.buildHeartbeatFrame(
                config.getLogicalAddr(), effectiveProfile(), currentDialect());
        if (probe.isEmpty()) {
            return;
        }
        int interval = Math.max(5, effectiveProfile().getHeartbeatIntervalSec());
        long attempt = generation;
        heartbeatFuture = scheduler.scheduleAtFixedRate(() -> {
            try {
                synchronized (OutboundTcpClient.this) {
                    if (attempt == generation && channel != null && channel.isActive()) {
                        sendHeartbeatNow();
                    }
                }
            } catch (Exception e) {
                log.warn("Heartbeat task error for {}: {}", config.getLogicalAddr(), e.getMessage());
            }
        }, interval, interval, TimeUnit.SECONDS);
    }

    private void scheduleReconnectIfNeeded() {
        if (!connectionRequested || !effectiveProfile().isAutoReconnect() || currentChannel == null) {
            return;
        }
        if (reconnectFuture != null && !reconnectFuture.isDone()) {
            return;
        }
        callbacks.onLog("SYS", "INFO", "🔄",
                "Reconnecting to " + currentChannel.getHost() + ":" + currentChannel.getPort() + " in 5s", null);
        long attempt = generation;
        reconnectFuture = scheduler.schedule(() -> {
            synchronized (OutboundTcpClient.this) {
                if (attempt == generation && connectionRequested) {
                    connect(currentChannel);
                }
            }
        }, 5, TimeUnit.SECONDS);
    }

    private void cancelTasks() {
        if (heartbeatFuture != null) {
            heartbeatFuture.cancel(false);
            heartbeatFuture = null;
        }
        if (reconnectFuture != null) {
            reconnectFuture.cancel(false);
            reconnectFuture = null;
        }
    }

    private void closeChannelQuietly() {
        Channel ch = this.channel;
        this.channel = null;
        if (ch != null && ch.isOpen()) {
            ch.close();
        }
    }

    private static boolean isEdmiLogin(byte[] frame) {
        return frame.length >= 2 && (frame[0] & 0xF0) == 0x80 && frame[1] == 'L';
    }

    private class OutboundHandler extends SimpleChannelInboundHandler<byte[]> {
        private final long attempt;

        OutboundHandler(long attempt) {
            this.attempt = attempt;
        }

        @Override
        public void channelActive(ChannelHandlerContext ctx) {
            synchronized (OutboundTcpClient.this) {
                if (attempt != generation) {
                    ctx.close();
                    return;
                }
                channel = ctx.channel();
                runtime.setStatus(ConnectionStatus.ONLINE);
                runtime.setLastLoginTime(System.currentTimeMillis());
                runtime.setLastError(null);

                String targetDesc = currentChannel != null
                        ? currentChannel.getHost() + ":" + currentChannel.getPort()
                        : "HES";
                Optional<byte[]> loginFrameOpt = TransportDialectCodec.buildLoginFrame(
                        config.getLogicalAddr(), effectiveProfile(), currentDialect());
                if (loginFrameOpt.isPresent()) {
                    byte[] loginFrame = loginFrameOpt.get();
                    sendBytes(ctx.channel(), loginFrame);
                    callbacks.onLog("UP", "SUCCESS", "✅",
                            "Connected to " + targetDesc + " and sent login frame (" + protocolSession.protocol() + ")",
                            TransportDialectCodec.toSpacedHex(loginFrame));
                } else {
                    callbacks.onLog("SYS", "SUCCESS", "✅",
                            "Connected to " + targetDesc + " (silent mode, waiting for head-end polling)", null);
                }
                callbacks.onStateChanged();
                startHeartbeatSchedule();
            }
        }

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, byte[] frame) {
            synchronized (OutboundTcpClient.this) {
                if (attempt != generation || channel != ctx.channel()) {
                    return;
                }
                if (silentBlackhole) {
                    return;
                }
                if (chaosPacketLossProb > 0.0
                        && java.util.concurrent.ThreadLocalRandom.current().nextDouble() < chaosPacketLossProb) {
                    callbacks.onLog("SYS", "WARN", "📉",
                            "Network chaos dropped downlink frame (" + frame.length + "B)", null);
                    return;
                }
                if (protocolSession.protocol() == ProtocolFamily.EDMI_CMD) {
                    if (frame.length >= 2 && frame[1] == 6) {
                        runtime.setLastHeartbeatAckTime(System.currentTimeMillis());
                        callbacks.onStateChanged();
                        return;
                    }
                    String op = switch (frame[1]) {
                        case 'L' -> "login";
                        case 'X' -> "logout";
                        default -> "read %02X%02X".formatted(frame[2], frame[3]);
                    };
                    callbacks.onLog("DOWN", "INFO", "📩", "EDMI " + op, null);
                    if (runtime.isSimulateTimeout()) {
                        return;
                    }
                    byte[] answer = protocolSession.processFrame(frame);
                    if (answer != null && answer.length > 0) {
                        sendBytes(ctx.channel(), answer);
                        boolean rejected = answer.length > 1 && answer[1] == 0x18;
                        callbacks.onLog("UP", rejected ? "ERROR" : "SUCCESS", rejected ? "⚠️" : "📤",
                                "EDMI " + op + (rejected ? " rejected" : " reply"),
                                TransportDialectCodec.toSpacedHex(answer));
                    }
                    return;
                }

                if (TransportDialectCodec.isHeartbeatAck(frame)) {
                    runtime.setLastHeartbeatAckTime(System.currentTimeMillis());
                    callbacks.onLog("DOWN", "SUCCESS", "💓",
                            "Received login/heartbeat ACK", TransportDialectCodec.toSpacedHex(frame));
                    callbacks.onStateChanged();
                    return;
                }

                if (isEdmiLogin(frame)) {
                    String error = "Protocol mismatch: received EDMI login frame on a DLMS session.";
                    runtime.setLastError(error);
                    callbacks.onLog("DOWN", "ERROR", "⚠️", error, null);
                    callbacks.onStateChanged();
                    return;
                }

                if (frame.length < 8 || frame[0] != 0 || frame[1] != 1) {
                    String text = new String(frame, StandardCharsets.US_ASCII);
                    boolean printable = text.chars().allMatch(c -> (c >= 32 && c <= 126) || c == '\r' || c == '\n' || c == '\t');
                    callbacks.onLog("DOWN", "INFO", "📩",
                            printable ? "Received text frame: " + text : "Received non-Wrapper frame (" + frame.length + "B)",
                            TransportDialectCodec.toSpacedHex(frame));
                    return;
                }

                callbacks.onLog("DOWN", "INFO", "📩",
                        "Received DLMS frame (" + frame.length + "B)",
                        protocolSession instanceof DlmsGatewayRouter ? null : TransportDialectCodec.toSpacedHex(frame));

                long t0 = System.nanoTime();
                FrameReply reply = protocolSession.processFrameWithDelay(frame);
                long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
                if (loadTestService != null) {
                    loadTestService.recordExchange(elapsedMs, reply != null && reply.bytes() != null && reply.bytes().length > 0, false);
                }
                if (reply != null && reply.bytes() != null && reply.bytes().length > 0) {
                    byte[] payload = reply.bytes();
                    long jitterDelay = chaosDelayMs > 0
                            ? java.util.concurrent.ThreadLocalRandom.current().nextLong(Math.max(1L, chaosDelayMs / 2L), chaosDelayMs + 1L)
                            : 0L;
                    long delayMs = reply.delayMs() + jitterDelay;
                    if (delayMs > 0) {
                        callbacks.onLog("SYS", "WARN", "🐢",
                                "Delayed response scheduled in " + delayMs + "ms (" + payload.length + "B)", null);
                        scheduler.schedule(() -> {
                            synchronized (OutboundTcpClient.this) {
                                if (!silentBlackhole && attempt == generation && channel == ctx.channel() && channel != null && channel.isActive()) {
                                    sendBytes(ctx.channel(), payload);
                                    callbacks.onLog("UP", "INFO", "📤",
                                            "Sent delayed DLMS reply (" + payload.length + "B)",
                                            TransportDialectCodec.toSpacedHex(payload));
                                }
                            }
                        }, delayMs, TimeUnit.MILLISECONDS);
                    } else {
                        sendBytes(ctx.channel(), payload);
                        callbacks.onLog("UP", "INFO", "📤",
                                "Sent DLMS reply (" + payload.length + "B)",
                                TransportDialectCodec.toSpacedHex(payload));
                    }
                }
            }
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            synchronized (OutboundTcpClient.this) {
                if (attempt == generation && channel == ctx.channel()) {
                    channel = null;
                    cancelTasks();
                    protocolSession.resetSession();
                    runtime.setStatus(ConnectionStatus.OFFLINE);
                    callbacks.onLog("SYS", "WARN", "⚠️", "TCP connection closed", null);
                    callbacks.onStateChanged();
                    scheduleReconnectIfNeeded();
                }
            }
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            synchronized (OutboundTcpClient.this) {
                if (attempt == generation) {
                    runtime.setLastError(cause.getMessage());
                    callbacks.onLog("SYS", "ERROR", "❌", "TCP channel error: " + cause.getMessage(), null);
                }
                ctx.close();
            }
        }
    }
}
