package io.metertwin.core.protocol.dlms;

import io.metertwin.core.dialect.TransportDialectCodec;
import io.metertwin.core.model.AuthLevel;
import io.metertwin.core.model.MeterProfile;
import gurux.dlms.GXByteBuffer;
import gurux.dlms.GXDLMSNotify;
import gurux.dlms.GXDateTime;
import gurux.dlms.GXUInt16;
import gurux.dlms.GXUInt32;
import gurux.dlms.enums.Command;
import gurux.dlms.enums.DataType;
import gurux.dlms.enums.InterfaceType;
import gurux.dlms.enums.Security;
import gurux.dlms.internal.GXCommon;
import gurux.dlms.secure.GXCiphering;

import java.nio.charset.StandardCharsets;
import java.util.Date;

/**
 * Builds standard DLMS/COSEM TCP Wrapper unsolicited alarm push frames
 * (DataNotification 0x0F and EventNotificationRequest 0xC2) compatible with DLMS/COSEM HES / head-end systems.
 */
public final class PushNotificationCodec {

    private PushNotificationCodec() {}

    public static byte[] buildPushFrame(String logicalAddr, MeterProfile profile, String format,
                                        String logbookObis, int eventCode, long alarmRegister, Date eventDate) {
        return buildPushFrame(logicalAddr, profile, format, logbookObis, eventCode, alarmRegister, eventDate, 1L);
    }

    public static byte[] buildPushFrame(String logicalAddr, MeterProfile profile, String format,
                                        String logbookObis, int eventCode, long alarmRegister, Date eventDate,
                                        long invocationCounter) {
        return buildPushFrame(logicalAddr, profile, format, logbookObis, eventCode,
                alarmRegister, 0L, 0L, eventDate, invocationCounter);
    }

    public static byte[] buildPushFrame(String logicalAddr, MeterProfile profile, String format,
                                        String logbookObis, int eventCode,
                                        long alarmDesc1, long alarmDesc2, long alarmDesc3,
                                        Date eventDate, long invocationCounter) {
        String fmt = format == null ? "DATA_NOTIFICATION" : format.trim().toUpperCase();
        int serverSap = profile != null ? profile.getServerSap() : 1;
        int clientSap = profile != null && profile.getClientSap() > 0 ? profile.getClientSap() : 1;
        String obis = (logbookObis == null || logbookObis.isBlank()) ? "0.0.99.98.0.255" : logbookObis.trim();
        Date ts = eventDate != null ? eventDate : new Date();

        byte[] plainFrame = "EVENT_NOTIFICATION".equals(fmt)
                ? buildEventNotificationFrame(serverSap, clientSap, obis, eventCode, ts)
                : buildDataNotificationFrame(logicalAddr, serverSap, clientSap, alarmDesc1, alarmDesc2, alarmDesc3, ts);

        if (profile != null && profile.getAuthLevel() == AuthLevel.HLS_GMAC
                && profile.getBlockCipherKey() != null && !profile.getBlockCipherKey().isBlank()
                && profile.getAuthenticationKey() != null && !profile.getAuthenticationKey().isBlank()
                && plainFrame.length > 8) {
            return encryptWrapperPush(plainFrame, serverSap, clientSap, profile, Math.max(1L, invocationCounter));
        }
        return plainFrame;
    }

    private static byte[] encryptWrapperPush(byte[] plainWrapperFrame, int serverSap, int clientSap,
                                             MeterProfile profile, long invocationCounter) {
        try {
            byte[] plainApdu = java.util.Arrays.copyOfRange(plainWrapperFrame, 8, plainWrapperFrame.length);
            byte[] sysTitle = (profile.getServerSystemTitle() != null && !profile.getServerSystemTitle().isBlank())
                    ? TransportDialectCodec.parseHex(profile.getServerSystemTitle())
                    : "MTWN0001".getBytes(StandardCharsets.US_ASCII);
            GXCiphering cipher = new GXCiphering(sysTitle);
            cipher.setSecurity(Security.AUTHENTICATION_ENCRYPTION);
            cipher.setBlockCipherKey(TransportDialectCodec.parseHex(profile.getBlockCipherKey()));
            cipher.setAuthenticationKey(TransportDialectCodec.parseHex(profile.getAuthenticationKey()));
            cipher.setInvocationCounter(invocationCounter);
            gurux.dlms.secure.AesGcmParameter p = new gurux.dlms.secure.AesGcmParameter(
                    null, Command.GENERAL_GLO_CIPHERING, Security.AUTHENTICATION_ENCRYPTION,
                    gurux.dlms.objects.enums.SecuritySuite.SUITE_0,
                    invocationCounter, sysTitle, cipher.getBlockCipherKey(), cipher.getAuthenticationKey());
            byte[] ciphered = gurux.dlms.secure.GXCiphering.encrypt(p, plainApdu);
            return wrapTcp(serverSap, clientSap, ciphered);
        } catch (Exception e) {
            return plainWrapperFrame;
        }
    }

    private static byte[] buildDataNotificationFrame(String logicalAddr, int serverSap, int clientSap,
                                                     long alarmDesc1, long alarmDesc2, long alarmDesc3, Date eventDate) {
        try {
            GXDLMSNotify notify = new GXDLMSNotify(true, clientSap, serverSap, InterfaceType.WRAPPER);
            GXByteBuffer body = new GXByteBuffer();
            body.setUInt8(DataType.STRUCTURE.getValue());
            GXCommon.setObjectCount(5, body);
            // 1. Push Setup OBIS (0.4.25.9.0.255 standard alarm push setup OBIS)
            GXCommon.setData(null, body, DataType.OCTET_STRING, GXCommon.logicalNameToBytes("0.4.25.9.0.255"));
            // 2. Meter Logical Address / LDN
            GXCommon.setData(null, body, DataType.OCTET_STRING,
                    (logicalAddr != null ? logicalAddr : "0").getBytes(StandardCharsets.UTF_8));
            // 3. Alarm Descriptor 1 bitmask (sort=3, sub_data_item_id=1020010017102)
            GXCommon.setData(null, body, DataType.UINT32, new GXUInt32(Math.max(0L, alarmDesc1)));
            // 4. Alarm Descriptor 2 bitmask (sort=4, sub_data_item_id=1020010021102)
            GXCommon.setData(null, body, DataType.UINT32, new GXUInt32(Math.max(0L, alarmDesc2)));
            // 5. Alarm Descriptor 3 bitmask (sort=5, sub_data_item_id=1020010183102)
            GXCommon.setData(null, body, DataType.UINT32, new GXUInt32(Math.max(0L, alarmDesc3)));

            byte[][] frames = notify.generateDataNotificationMessages(eventDate, body);
            return frames != null && frames.length > 0 ? frames[0] : new byte[0];
        } catch (Exception e) {
            throw new IllegalStateException("构建 DataNotification 报文失败: " + e.getMessage(), e);
        }
    }

    private static byte[] buildEventNotificationFrame(int serverSap, int clientSap,
                                                      String logbookObis, int eventCode, Date eventDate) {
        GXByteBuffer apdu = new GXByteBuffer();
        // 0xC2 Event-Notification-Request
        apdu.setUInt8(Command.EVENT_NOTIFICATION);
        // time OPTIONAL: absent = 0 (timestamp is carried in Structure[0] as childUploadDate, compatible with strict head-end parsers)
        apdu.setUInt8(0);
        // Cosem-Attribute-Descriptor: classId=7 (UInt16), OBIS (6B), attrIndex=2 (Int8)
        apdu.setUInt16(7);
        apdu.set(GXCommon.logicalNameToBytes(logbookObis));
        apdu.setUInt8(2);
        // attribute-value: Structure(2) { OctetString(12B DateTime), UInt16(eventCode) }
        apdu.setUInt8(DataType.STRUCTURE.getValue());
        GXCommon.setObjectCount(2, apdu);
        GXCommon.setData(null, apdu, DataType.OCTET_STRING, new GXDateTime(eventDate));
        GXCommon.setData(null, apdu, DataType.UINT16, new GXUInt16(Math.max(0, eventCode)));

        return wrapTcp(serverSap, clientSap, apdu.array());
    }

    /** Wraps an inner DLMS TCP Wrapper push frame inside a DLMS Gateway Response (0xE7) for DCU/PLC child meters. */
    public static byte[] wrapGatewayPush(String childAddr, byte[] innerWrapperFrame) {
        if (innerWrapperFrame == null || innerWrapperFrame.length < 9) {
            return innerWrapperFrame;
        }
        byte[] addrBytes = (childAddr != null && childAddr.matches("[a-fA-F0-9]{4}"))
                ? TransportDialectCodec.parseHex(childAddr)
                : (childAddr != null ? childAddr : "").getBytes(StandardCharsets.US_ASCII);
        int apduLen = innerWrapperFrame.length - 8;
        int gwLen = 3 + addrBytes.length + apduLen;
        byte[] out = new byte[8 + gwLen];
        System.arraycopy(innerWrapperFrame, 0, out, 0, 6);
        out[6] = (byte) ((gwLen >>> 8) & 0xFF);
        out[7] = (byte) (gwLen & 0xFF);
        out[8] = (byte) 0xE7; // GatewayResponse
        out[9] = 0x00;        // Network ID
        out[10] = (byte) (addrBytes.length & 0xFF);
        System.arraycopy(addrBytes, 0, out, 11, addrBytes.length);
        System.arraycopy(innerWrapperFrame, 8, out, 11 + addrBytes.length, apduLen);
        return out;
    }

    private static byte[] wrapTcp(int sourceWPort, int destWPort, byte[] apdu) {
        byte[] frame = new byte[8 + apdu.length];
        frame[0] = 0x00;
        frame[1] = 0x01;
        frame[2] = (byte) ((sourceWPort >>> 8) & 0xFF);
        frame[3] = (byte) (sourceWPort & 0xFF);
        frame[4] = (byte) ((destWPort >>> 8) & 0xFF);
        frame[5] = (byte) (destWPort & 0xFF);
        frame[6] = (byte) ((apdu.length >>> 8) & 0xFF);
        frame[7] = (byte) (apdu.length & 0xFF);
        System.arraycopy(apdu, 0, frame, 8, apdu.length);
        return frame;
    }
}
