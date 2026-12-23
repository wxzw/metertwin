package io.metertwin.core.dialect;

import io.metertwin.core.model.LoginMode;
import io.metertwin.core.model.MeterProfile;
import io.metertwin.core.protocol.edmi.EdmiMiniESession;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Optional;

public final class TransportDialectCodec {

    private static final HexFormat HEX_UPPER = HexFormat.of().withUpperCase();
    private static final byte[] FIXED_OBIS = new byte[]{0x00, 0x00, 0x19, 0x09, 0x00, (byte) 0xFF};
    private static final byte[] DLMS_STANDARD_HEARTBEAT = new byte[]{0x00, 0x01, 0x00, 0x01, 0x00, 0x01, 0x00, 0x01, 0x01};
    private static final String DEFAULT_ASCII_LOGIN = "LOGIN:{ADDR}\r\n";
    private static final String DEFAULT_ASCII_HEARTBEAT = "HB:{ADDR}\r\n";

    private TransportDialectCodec() {}

    public static Optional<byte[]> buildLoginFrame(String logicalAddr, MeterProfile profile, TransportDialect dialect) {
        DialectType type = resolveLoginType(profile, dialect);
        return switch (type) {
            case NONE -> Optional.empty();
            case EDMI_MINI_E -> Optional.of(EdmiMiniESession.announce(logicalAddr, false));
            case ASCII_TEMPLATE -> {
                String tpl = (dialect != null && dialect.getLoginTemplate() != null && !dialect.getLoginTemplate().isBlank())
                        ? dialect.getLoginTemplate()
                        : DEFAULT_ASCII_LOGIN;
                yield Optional.of(interpolateAscii(tpl, logicalAddr));
            }
            case CUSTOM_HEX_TEMPLATE -> {
                String tpl = (dialect != null && dialect.getLoginTemplate() != null && !dialect.getLoginTemplate().isBlank())
                        ? dialect.getLoginTemplate()
                        : (profile != null ? profile.getCustomLoginHex() : null);
                if (tpl == null || tpl.isBlank()) {
                    yield Optional.empty();
                }
                yield Optional.of(decodeCustomHex(tpl, logicalAddr));
            }
            case DLMS_DATA_NOTIFICATION -> Optional.of(buildDlmsStandardLogin(
                    logicalAddr,
                    profile != null ? profile.getClientSap() : 1,
                    profile != null ? profile.getServerSap() : 1));
        };
    }

    public static Optional<byte[]> buildHeartbeatFrame(String logicalAddr, MeterProfile profile, TransportDialect dialect) {
        DialectType type = resolveHeartbeatType(profile, dialect);
        return switch (type) {
            case NONE -> Optional.empty();
            case EDMI_MINI_E -> Optional.of(EdmiMiniESession.announce(logicalAddr, true));
            case ASCII_TEMPLATE -> {
                String tpl = (dialect != null && dialect.getHeartbeatTemplate() != null && !dialect.getHeartbeatTemplate().isBlank())
                        ? dialect.getHeartbeatTemplate()
                        : DEFAULT_ASCII_HEARTBEAT;
                yield Optional.of(interpolateAscii(tpl, logicalAddr));
            }
            case CUSTOM_HEX_TEMPLATE -> {
                String tpl = (dialect != null && dialect.getHeartbeatTemplate() != null && !dialect.getHeartbeatTemplate().isBlank())
                        ? dialect.getHeartbeatTemplate()
                        : (profile != null ? profile.getCustomHeartbeatHex() : null);
                if (tpl == null || tpl.isBlank()) {
                    yield Optional.empty();
                }
                yield Optional.of(decodeCustomHex(tpl, logicalAddr));
            }
            case DLMS_DATA_NOTIFICATION -> Optional.of(DLMS_STANDARD_HEARTBEAT.clone());
        };
    }

    private static DialectType resolveLoginType(MeterProfile profile, TransportDialect dialect) {
        if (profile != null && profile.getLoginMode() == LoginMode.EDMI_MINI_E) {
            return DialectType.EDMI_MINI_E;
        }
        if (dialect != null && dialect.getLoginType() != null) {
            return dialect.getLoginType();
        }
        return mapLoginMode(profile != null ? profile.getLoginMode() : null);
    }

    private static DialectType resolveHeartbeatType(MeterProfile profile, TransportDialect dialect) {
        if (profile != null && profile.getLoginMode() == LoginMode.EDMI_MINI_E) {
            return DialectType.EDMI_MINI_E;
        }
        if (dialect != null && dialect.getHeartbeatType() != null) {
            return dialect.getHeartbeatType();
        }
        return mapLoginMode(profile != null ? profile.getLoginMode() : null);
    }

    private static DialectType mapLoginMode(LoginMode mode) {
        if (mode == null) {
            return DialectType.NONE;
        }
        return switch (mode) {
            case NONE -> DialectType.NONE;
            case DLMS_STANDARD -> DialectType.DLMS_DATA_NOTIFICATION;
            case ASCII_TEXT -> DialectType.ASCII_TEMPLATE;
            case CUSTOM_HEX -> DialectType.CUSTOM_HEX_TEMPLATE;
            case EDMI_MINI_E -> DialectType.EDMI_MINI_E;
        };
    }

    public static byte[] interpolateAscii(String template, String logicalAddr) {
        String rendered = template
                .replace("{ADDR}", logicalAddr != null ? logicalAddr : "")
                .replace("\\r", "\r")
                .replace("\\n", "\n")
                .replace("\\t", "\t");
        return rendered.getBytes(StandardCharsets.US_ASCII);
    }

    public static boolean isHeartbeatAck(byte[] frame) {
        if (frame == null || frame.length != 8) {
            return false;
        }
        return frame[0] == 0x00 && frame[1] == 0x01 && frame[6] == 0x00 && frame[7] == 0x00;
    }

    /**
     * Builds a standard IEC 62056-47 Wrapper DataNotification registration frame:
     * Structure(3) { OctetString(0000190900FF), OctetString(0000190900FF), OctetString(utf8(logicalAddr)) }
     */
    public static byte[] buildDlmsStandardLogin(String logicalAddr, int clientSap, int serverSap) {
        byte[] addrBytes = (logicalAddr != null ? logicalAddr : "").getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream pdu = new ByteArrayOutputStream();
        pdu.write(0x0F); // DataNotification
        pdu.write(0x00);
        pdu.write(0x00);
        pdu.write(0x00);
        pdu.write(0x01);
        pdu.write(0x00);
        pdu.write(0x02); // Structure
        pdu.write(0x03); // 3 elements
        pdu.write(0x09);
        pdu.write(0x06);
        pdu.writeBytes(FIXED_OBIS);
        pdu.write(0x09);
        pdu.write(0x06);
        pdu.writeBytes(FIXED_OBIS);
        pdu.write(0x09);
        writeBerLength(pdu, addrBytes.length);
        pdu.writeBytes(addrBytes);

        byte[] pduBytes = pdu.toByteArray();
        byte[] frame = new byte[8 + pduBytes.length];
        frame[0] = 0x00;
        frame[1] = 0x01;
        frame[2] = (byte) ((clientSap >> 8) & 0xFF);
        frame[3] = (byte) (clientSap & 0xFF);
        frame[4] = (byte) ((serverSap >> 8) & 0xFF);
        frame[5] = (byte) (serverSap & 0xFF);
        frame[6] = (byte) ((pduBytes.length >> 8) & 0xFF);
        frame[7] = (byte) (pduBytes.length & 0xFF);
        System.arraycopy(pduBytes, 0, frame, 8, pduBytes.length);
        return frame;
    }

    private static void writeBerLength(ByteArrayOutputStream out, int len) {
        if (len <= 0x7F) {
            out.write(len);
        } else if (len <= 0xFF) {
            out.write(0x81);
            out.write(len);
        } else {
            out.write(0x82);
            out.write((len >> 8) & 0xFF);
            out.write(len & 0xFF);
        }
    }

    public static byte[] decodeCustomHex(String templateHex, String logicalAddr) {
        byte[] addrUtf8 = (logicalAddr != null ? logicalAddr : "").getBytes(StandardCharsets.UTF_8);
        String addrAsciiHex = HEX_UPPER.formatHex(addrUtf8);
        String addrLenHex = String.format("%02X", addrUtf8.length & 0xFF);
        String cleaned = templateHex
                .replace("{ADDR_LEN_HEX}", addrLenHex)
                .replace("{ADDR_ASCII}", addrAsciiHex)
                .replace("{ADDR_HEX}", (logicalAddr != null ? logicalAddr : "").replaceAll("\\s+", ""))
                .replaceAll("\\s+", "");
        if (cleaned.length() % 2 != 0) {
            throw new IllegalArgumentException("Invalid hex length in custom frame: " + templateHex);
        }
        return HexFormat.of().parseHex(cleaned);
    }

    public static byte[] parseHex(String hex) {
        if (hex == null || hex.isBlank()) {
            return new byte[0];
        }
        String cleaned = hex.replaceAll("\\s+", "");
        return HexFormat.of().parseHex(cleaned);
    }

    public static String toSpacedHex(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(bytes.length * 3);
        for (int i = 0; i < bytes.length; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(String.format("%02X", bytes[i] & 0xFF));
        }
        return sb.toString();
    }
}
