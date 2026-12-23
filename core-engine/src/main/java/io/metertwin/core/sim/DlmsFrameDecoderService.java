package io.metertwin.core.sim;

import io.metertwin.core.model.AuthLevel;
import io.metertwin.core.model.MeterProfile;
import io.metertwin.core.dialect.TransportDialectCodec;
import gurux.dlms.GXByteBuffer;
import gurux.dlms.GXDLMSTranslator;
import gurux.dlms.TranslatorOutputType;
import gurux.dlms.enums.Security;
import gurux.dlms.internal.GXCommon;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Built-in bidirectional DLMS/COSEM frame decoder powered by Gurux GXDLMSTranslator.
 * Handles raw DLMS TCP Wrapper frames, raw APDUs, custom Wrapper Login/Heartbeat frames,
 * DCU 0xE6/0xE7 gateway envelopes, and HLS-GMAC encrypted APDUs.
 */
@Service
public class DlmsFrameDecoderService {

    private static final Pattern LN_PATTERN = Pattern.compile("<(?:InstanceId|LogicalName)\\s+Value=\"([0-9A-Fa-f]{12})\"");
    private static final Pattern CMD_PATTERN = Pattern.compile("<(GetRequest|GetResponse|SetRequest|SetResponse|ActionRequest|ActionResponse|DataNotification|EventNotificationRequest|AssociationRequest|AssociationResponse|ReleaseRequest|ReleaseResponse|ExceptionResponse|glo_[A-Za-z0-9_]+|ded_[A-Za-z0-9_]+)\\b");

    public record DecodeResult(
            boolean ok,
            String protocol,
            String frameType,
            String summary,
            List<String> obisList,
            String xml,
            String rawHex,
            String error
    ) {}

    public DecodeResult decode(String hexInput, MeterProfile profileOpt) {
        if (hexInput == null || hexInput.isBlank()) {
            return new DecodeResult(false, "UNKNOWN", "EMPTY", "请输入 Hex 报文", List.of(), "", "", "Hex 为空");
        }
        String cleaned = hexInput.replaceAll("[^0-9A-Fa-f]", "").toUpperCase();
        if (cleaned.length() < 4 || (cleaned.length() & 1) != 0) {
            return new DecodeResult(false, "UNKNOWN", "INVALID", "Hex 格式无效（长度需为偶数且至少 2 字节）",
                    List.of(), "", cleaned, "无效 Hex 长度: " + cleaned.length());
        }

        byte[] raw = TransportDialectCodec.parseHex(cleaned);
        String spaced = TransportDialectCodec.toSpacedHex(raw);

        // 1. Detect custom Wrapper 0xDD Login / Heartbeat frame
        if (raw.length >= 10 && raw[0] == 0x00 && raw[1] == 0x01) {
            int payloadLen = ((raw[6] & 0xFF) << 8) | (raw[7] & 0xFF);
            if (payloadLen == raw.length - 8) {
                int firstPayload = raw[8] & 0xFF;
                if (firstPayload == 0xDD) {
                    String addr = extractPrintable(raw, 9, raw.length - 9);
                    return new DecodeResult(true, "CUSTOM-WRAPPER", "LOGIN_HEARTBEAT",
                            "自定义登录/心跳帧 (0xDD)" + (addr.isEmpty() ? "" : " · 表号 " + addr),
                            List.of(), "<CustomLoginHeartbeat raw=\"" + cleaned + "\" />", spaced, null);
                }
                // DCU Gateway 0xE6 (Request) / 0xE7 (Response)
                if ((firstPayload == 0xE6 || firstPayload == 0xE7) && raw.length > 12) {
                    int netId = raw[9] & 0xFF;
                    int addrLen = raw[10] & 0xFF;
                    if (11 + addrLen < raw.length) {
                        byte[] addrBytes = new byte[addrLen];
                        System.arraycopy(raw, 11, addrBytes, 0, addrLen);
                        String child = extractPrintable(addrBytes, 0, addrLen);
                        if (child.isEmpty()) child = TransportDialectCodec.toSpacedHex(addrBytes);
                        int innerApduLen = raw.length - (11 + addrLen);
                        byte[] innerWrapper = new byte[8 + innerApduLen];
                        System.arraycopy(raw, 0, innerWrapper, 0, 6);
                        innerWrapper[6] = (byte) ((innerApduLen >>> 8) & 0xFF);
                        innerWrapper[7] = (byte) (innerApduLen & 0xFF);
                        System.arraycopy(raw, 11 + addrLen, innerWrapper, 8, innerApduLen);
                        DecodeResult inner = decodeDlmsBytes(innerWrapper, spaced, profileOpt);
                        String dir = firstPayload == 0xE6 ? "网关下行 (0xE6)" : "网关上行 (0xE7)";
                        return new DecodeResult(inner.ok(), "DLMS-GATEWAY",
                                (firstPayload == 0xE6 ? "GW_REQ/" : "GW_RES/") + inner.frameType(),
                                dir + " [Net=" + netId + ", 子表=" + child + "] → " + inner.summary(),
                                inner.obisList(), inner.xml(), spaced, inner.error());
                    }
                }
            }
        }

        return decodeDlmsBytes(raw, spaced, profileOpt);
    }

    private DecodeResult decodeDlmsBytes(byte[] bytes, String spacedHex, MeterProfile profileOpt) {
        try {
            GXDLMSTranslator translator = new GXDLMSTranslator(TranslatorOutputType.SIMPLE_XML);
            translator.setComments(true);
            if (profileOpt != null && profileOpt.getAuthLevel() == AuthLevel.HLS_GMAC) {
                translator.setSecurity(Security.AUTHENTICATION_ENCRYPTION);
                if (profileOpt.getBlockCipherKey() != null && !profileOpt.getBlockCipherKey().isBlank()) {
                    translator.setBlockCipherKey(TransportDialectCodec.parseHex(profileOpt.getBlockCipherKey()));
                }
                if (profileOpt.getAuthenticationKey() != null && !profileOpt.getAuthenticationKey().isBlank()) {
                    translator.setAuthenticationKey(TransportDialectCodec.parseHex(profileOpt.getAuthenticationKey()));
                }
                if (profileOpt.getServerSystemTitle() != null && !profileOpt.getServerSystemTitle().isBlank()) {
                    translator.setSystemTitle(TransportDialectCodec.parseHex(profileOpt.getServerSystemTitle()));
                }
            }

            String xml;
            if (bytes.length > 8 && bytes[0] == 0x00 && bytes[1] == 0x01) {
                xml = translator.messageToXml(bytes);
            } else {
                xml = translator.pduToXml(new GXByteBuffer(bytes));
            }
            if (xml == null || xml.isBlank()) {
                return new DecodeResult(false, "DLMS", "UNKNOWN", "未能识别为有效 DLMS 报文", List.of(), "", spacedHex, "解码结果为空");
            }

            String frameType = "DLMS_PDU";
            Matcher cm = CMD_PATTERN.matcher(xml);
            if (cm.find()) {
                frameType = cm.group(1);
            }

            Set<String> obisSet = new LinkedHashSet<>();
            Matcher lm = LN_PATTERN.matcher(xml);
            while (lm.find()) {
                try {
                    byte[] lnBytes = TransportDialectCodec.parseHex(lm.group(1));
                    obisSet.add(GXCommon.toLogicalName(lnBytes));
                } catch (Exception ignored) {
                }
            }
            List<String> obisList = new ArrayList<>(obisSet);
            String summary = humanizeFrameType(frameType)
                    + (obisList.isEmpty() ? "" : " · OBIS: " + String.join(", ", obisList));
            return new DecodeResult(true, "DLMS/COSEM", frameType, summary, obisList, xml.trim(), spacedHex, null);
        } catch (Exception e) {
            return new DecodeResult(false, "DLMS", "DECODE_ERROR",
                    "解析失败: " + e.getMessage(), List.of(), "", spacedHex, e.getMessage());
        }
    }

    private String humanizeFrameType(String type) {
        return switch (type) {
            case "GetRequest" -> "读请求 (Get-Request)";
            case "GetResponse" -> "读应答 (Get-Response)";
            case "SetRequest" -> "写请求 (Set-Request)";
            case "SetResponse" -> "写应答 (Set-Response)";
            case "ActionRequest" -> "方法调用 (Action-Request)";
            case "ActionResponse" -> "方法应答 (Action-Response)";
            case "DataNotification" -> "主动数据上报 (DataNotification)";
            case "EventNotificationRequest" -> "主动事件上报 (EventNotification)";
            case "AssociationRequest" -> "建立连接 (AARQ)";
            case "AssociationResponse" -> "连接应答 (AARE)";
            case "ReleaseRequest" -> "断开连接 (RLRQ)";
            case "ReleaseResponse" -> "断开应答 (RLRE)";
            default -> type;
        };
    }

    private String extractPrintable(byte[] buf, int offset, int len) {
        StringBuilder sb = new StringBuilder();
        for (int i = offset; i < Math.min(buf.length, offset + len); i++) {
            int b = buf[i] & 0xFF;
            if (b >= 32 && b <= 126) sb.append((char) b);
        }
        return sb.toString().trim();
    }
}
