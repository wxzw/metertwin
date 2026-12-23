package io.metertwin.core.protocol.edmi;

import io.metertwin.core.model.VirtualMeterRuntime;
import io.metertwin.core.spi.ProtocolFamily;
import io.metertwin.core.spi.ProtocolSession;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * EDMI Mini-E TCP session implementing {@link ProtocolSession}.
 * Produces big-endian CRC16/XMODEM replies for login, logout, serial (F002) and relay status (F059).
 */
public final class EdmiMiniESession implements ProtocolSession {

    private final VirtualMeterRuntime runtime;
    private volatile boolean loggedIn;

    public EdmiMiniESession(VirtualMeterRuntime runtime) {
        this.runtime = runtime;
    }

    @Override
    public ProtocolFamily protocol() {
        return ProtocolFamily.EDMI_CMD;
    }

    @Override
    public void resetSession() {
        this.loggedIn = false;
    }

    public boolean isLoggedIn() {
        return loggedIn;
    }

    @Override
    public byte[] processFrame(byte[] request) {
        if (request == null || request.length < 2) {
            return null;
        }
        byte seq = request[0];
        if (request[1] == 'L') {
            loggedIn = request.length >= 3 && request[2] == 1;
            return loggedIn ? crc(new byte[]{seq, 6}) : crc(new byte[]{seq, 0x18, 1});
        }
        if (request[1] == 'X') {
            loggedIn = false;
            return crc(new byte[]{seq, 6});
        }
        if (!loggedIn) {
            return crc(new byte[]{seq, 0x18, 1});
        }
        if (request[1] != 'R' || request.length < 4) {
            return crc(new byte[]{seq, 0x18, 2});
        }
        int reg = ((request[2] & 0xFF) << 8) | (request[3] & 0xFF);
        return switch (reg) {
            case 0xF002 -> buildReply(seq, reg, (runtime.getLogicalAddr() + "\0").getBytes(StandardCharsets.US_ASCII), 'R');
            case 0xF059 -> buildReply(seq, reg, new byte[]{0, (byte) (runtime.isRelayClosed() ? 3 : 2)}, 'R');
            default -> crc(new byte[]{seq, 0x18, 2});
        };
    }

    public static byte[] announce(String address, boolean heartbeat) {
        if (address == null || !address.matches("[1-9][0-9]{0,9}") || Long.parseLong(address) > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("EDMI Mini-E address must be a decimal integer in [1, 2147483647]");
        }
        byte[] ids = ("MTWN" + address + "\0SIM" + address + "\0").getBytes(StandardCharsets.US_ASCII);
        byte[] data = ByteBuffer.allocate(4 + ids.length).putInt(Integer.parseInt(address)).put(ids).array();
        return buildReply((byte) 0x8F, heartbeat ? 0xFFE4 : 0xFFE5, data, 'P');
    }

    public static byte[] crc(byte[] payload) {
        int sum = 0;
        for (byte b : payload) {
            sum ^= (b & 0xFF) << 8;
            for (int bit = 0; bit < 8; bit++) {
                sum = (sum << 1) ^ ((sum & 0x8000) == 0 ? 0 : 0x1021);
            }
        }
        return ByteBuffer.allocate(payload.length + 2).put(payload).putShort((short) sum).array();
    }

    private static byte[] buildReply(byte seq, int register, byte[] data, char tag) {
        return crc(ByteBuffer.allocate(data.length + 4)
                .put(seq)
                .put((byte) tag)
                .putShort((short) register)
                .put(data)
                .array());
    }
}
