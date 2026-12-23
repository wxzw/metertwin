package io.metertwin.core.catalog;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.metertwin.core.dialect.TransportDialectCodec;
import io.metertwin.core.model.MeterProfile;
import io.metertwin.core.sim.ObisCatalogService;
import io.metertwin.core.spi.CatalogItem;
import io.metertwin.core.spi.CodeBreakdown;
import io.metertwin.core.spi.ProtocolCatalogProvider;
import io.metertwin.core.spi.ProtocolFamily;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

@Component
public class DlmsCatalogProvider implements ProtocolCatalogProvider {

    private final List<CatalogItem> mergedBuiltIns;

    public DlmsCatalogProvider(ObisCatalogService obisCatalogService, ObjectMapper mapper) {
        Map<String, CatalogItem> byCode = new LinkedHashMap<>();
        try (InputStream in = new ClassPathResource("catalogs/dlms-iec-standard.json").getInputStream()) {
            List<CatalogItem> jsonItems = mapper.readValue(in, new TypeReference<>() {});
            for (CatalogItem item : jsonItems) {
                byCode.put(item.code(), item);
            }
        } catch (Exception ignored) {
        }
        for (ObisCatalogService.CatalogEntry entry : obisCatalogService.all()) {
            if (!byCode.containsKey(entry.obis())) {
                byCode.put(entry.obis(), new CatalogItem(
                        ProtocolFamily.DLMS_COSEM,
                        entry.obis(),
                        toSpacedHexObis(entry.obis()),
                        toBlueBookCode(entry.obis()),
                        entry.name(),
                        entry.name(),
                        normalizeCategory(entry.group()),
                        entry.classId(),
                        classNameOf(entry.classId()),
                        entry.attrIndex(),
                        entry.dlmsDataType(),
                        entry.scaler(),
                        entry.unit(),
                        unitSymbolOf(entry.unit()),
                        entry.defaultMockValue(),
                        "STANDARD",
                        "IEC-62056"
                ));
            }
        }
        this.mergedBuiltIns = List.copyOf(byCode.values());
    }

    @Override
    public ProtocolFamily protocol() {
        return ProtocolFamily.DLMS_COSEM;
    }

    @Override
    public List<CatalogItem> builtInItems() {
        return mergedBuiltIns;
    }

    @Override
    public Optional<CodeBreakdown> explainCode(String rawInput) {
        int[] parts = parseObisParts(rawInput);
        if (parts == null) {
            return Optional.empty();
        }
        String dotted = formatDotted(parts);
        String stdCode = parts[0] + "-" + parts[1] + ":" + parts[2] + "." + parts[3] + "." + parts[4] + "*" + parts[5];
        String hexSpaced = String.format(Locale.ROOT, "%02X %02X %02X %02X %02X %02X",
                parts[0], parts[1], parts[2], parts[3], parts[4], parts[5]);
        boolean vendor = (parts[1] >= 128 && parts[1] <= 199)
                || (parts[2] >= 128 && parts[2] <= 254)
                || (parts[4] >= 128 && parts[4] <= 254);

        String mediaZh = switch (parts[0]) {
            case 0 -> "抽象/公共对象 (Abstract)";
            case 1 -> "电力计量 (Electricity)";
            case 4 -> "供热分配 (Heat Cost)";
            case 6 -> "热能 (Heat)";
            case 7 -> "燃气 (Gas)";
            case 8 -> "水表 (Water)";
            default -> "扩展介质 A=" + parts[0];
        };
        String mediaEn = switch (parts[0]) {
            case 0 -> "Abstract Objects";
            case 1 -> "Electricity";
            case 7 -> "Gas";
            case 8 -> "Water";
            default -> "Media Group " + parts[0];
        };
        String chanZh = parts[1] == 0 ? "默认通用通道 (0)" : (parts[1] >= 128 ? "厂商私有通道 (" + parts[1] + ")" : "测量通道 #" + parts[1]);
        String chanEn = parts[1] == 0 ? "No specific channel" : (parts[1] >= 128 ? "Manufacturer channel " + parts[1] : "Channel #" + parts[1]);
        String qtyZh = quantityZh(parts[0], parts[2]);
        String qtyEn = quantityEn(parts[0], parts[2]);
        String procZh = processZh(parts[0], parts[3]);
        String procEn = processEn(parts[0], parts[3]);
        String tariffZh = parts[4] == 0 ? "总计 (Total)" : (parts[4] >= 128 ? "厂商自定义子项 (" + parts[4] + ")" : "费率 T" + parts[4] + " / 谐波 #" + parts[4]);
        String tariffEn = parts[4] == 0 ? "Total" : (parts[4] >= 128 ? "Manufacturer sub-item " + parts[4] : "Tariff T" + parts[4] + " / Harmonic #" + parts[4]);
        String billZh = parts[5] == 255 ? "当前最新值 (255)" : "历史结算周期 #" + parts[5];
        String billEn = parts[5] == 255 ? "Current value (255)" : "Billing period #" + parts[5];

        List<CodeBreakdown.Segment> segs = List.of(
                new CodeBreakdown.Segment("A", String.valueOf(parts[0]), "Group A · 介质", "Group A · Media", mediaZh, mediaEn),
                new CodeBreakdown.Segment("B", String.valueOf(parts[1]), "Group B · 通道", "Group B · Channel", chanZh, chanEn),
                new CodeBreakdown.Segment("C", String.valueOf(parts[2]), "Group C · 物理量", "Group C · Quantity", qtyZh, qtyEn),
                new CodeBreakdown.Segment("D", String.valueOf(parts[3]), "Group D · 处理", "Group D · Process", procZh, procEn),
                new CodeBreakdown.Segment("E", String.valueOf(parts[4]), "Group E · 费率", "Group E · Tariff", tariffZh, tariffEn),
                new CodeBreakdown.Segment("F", String.valueOf(parts[5]), "Group F · 账期", "Group F · Billing", billZh, billEn)
        );
        return Optional.of(new CodeBreakdown(
                ProtocolFamily.DLMS_COSEM,
                dotted,
                stdCode,
                hexSpaced,
                mediaZh + " · " + qtyZh + " · " + procZh + " · " + tariffZh,
                mediaEn + " · " + qtyEn + " · " + procEn + " · " + tariffEn,
                vendor,
                segs
        ));
    }

    @Override
    public Optional<String> buildSampleReadFrameHex(CatalogItem item, MeterProfile profile) {
        return buildReadFrameHex(item.code(), item.classId(), item.defaultAttr(), profile, true);
    }

    public Optional<String> buildReadFrameHex(String code, Integer classIdOpt, Integer attrOpt, MeterProfile profile, boolean includeWrapper) {
        int[] parts = parseObisParts(code);
        if (parts == null) {
            return Optional.empty();
        }
        int clientSap = profile != null ? profile.getClientSap() : 1;
        int serverSap = profile != null ? profile.getServerSap() : 1;
        int classId = classIdOpt != null ? classIdOpt : 3;
        int attr = attrOpt != null ? attrOpt : 2;

        ByteBuffer apdu = ByteBuffer.allocate(13);
        apdu.put((byte) 0xC0).put((byte) 0x01).put((byte) 0xC1);
        apdu.putShort((short) classId);
        for (int p : parts) apdu.put((byte) (p & 0xFF));
        apdu.put((byte) (attr & 0xFF)).put((byte) 0x00);
        byte[] pduBytes = apdu.array();

        if (!includeWrapper) {
            return Optional.of(TransportDialectCodec.toSpacedHex(pduBytes));
        }
        ByteBuffer wrap = ByteBuffer.allocate(8 + pduBytes.length);
        wrap.putShort((short) 1);
        wrap.putShort((short) clientSap);
        wrap.putShort((short) serverSap);
        wrap.putShort((short) pduBytes.length);
        wrap.put(pduBytes);
        return Optional.of(TransportDialectCodec.toSpacedHex(wrap.array()));
    }

    public static Optional<String> recognizeHexObis(String raw) {
        if (raw == null || raw.isBlank()) return Optional.empty();
        String cleaned = raw.trim().replaceAll("(?i)^0x", "").replaceAll("[\\s\\-:]", "");
        if (!cleaned.matches("[0-9A-Fa-f]{12}")) {
            return Optional.empty();
        }
        byte[] b = HexFormat.of().parseHex(cleaned);
        return Optional.of((b[0] & 0xFF) + "." + (b[1] & 0xFF) + "." + (b[2] & 0xFF)
                + "." + (b[3] & 0xFF) + "." + (b[4] & 0xFF) + "." + (b[5] & 0xFF));
    }

    public static int[] parseObisParts(String raw) {
        if (raw == null || raw.isBlank()) return null;
        Optional<String> fromHex = recognizeHexObis(raw);
        String normalized = fromHex.orElse(raw.trim());

        String[] tokens = normalized.split("[.:\\-*]+");
        List<Integer> nums = new ArrayList<>();
        for (String t : tokens) {
            if (t.isBlank()) continue;
            try {
                int v = Integer.parseInt(t.trim());
                if (v < 0 || v > 255) return null;
                nums.add(v);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (nums.size() == 6) {
            return nums.stream().mapToInt(Integer::intValue).toArray();
        }
        if (nums.size() == 5) {
            // e.g. 1-0:1.8.0 -> assume F=255
            return new int[]{nums.get(0), nums.get(1), nums.get(2), nums.get(3), nums.get(4), 255};
        }
        if (nums.size() == 3) {
            // e.g. 1.8.0 -> assume 1.0.C.D.E.255
            return new int[]{1, 0, nums.get(0), nums.get(1), nums.get(2), 255};
        }
        return null;
    }

    public static String formatDotted(int[] p) {
        return p[0] + "." + p[1] + "." + p[2] + "." + p[3] + "." + p[4] + "." + p[5];
    }

    private static String toSpacedHexObis(String dotted) {
        int[] p = parseObisParts(dotted);
        if (p == null) return "";
        return String.format(Locale.ROOT, "%02X %02X %02X %02X %02X %02X", p[0], p[1], p[2], p[3], p[4], p[5]);
    }

    private static String toBlueBookCode(String dotted) {
        int[] p = parseObisParts(dotted);
        if (p == null) return dotted;
        return p[0] + "-" + p[1] + ":" + p[2] + "." + p[3] + "." + p[4] + "*" + p[5];
    }

    private static String normalizeCategory(String group) {
        if (group == null) return "control";
        if (group.contains("电能")) return "energy";
        if (group.contains("瞬时")) return "instantaneous";
        if (group.contains("需量")) return "demand";
        if (group.contains("冻结") || group.contains("曲线")) return "profile";
        if (group.contains("告警") || group.contains("事件")) return "event";
        if (group.contains("固件")) return "firmware";
        if (group.contains("预付费")) return "prepay";
        if (group.contains("安全")) return "security";
        return "control";
    }

    private static String classNameOf(int classId) {
        return switch (classId) {
            case 1 -> "Data (GXDLMSData)";
            case 3 -> "Register (GXDLMSRegister)";
            case 4 -> "ExtendedRegister (GXDLMSExtendedRegister)";
            case 7 -> "ProfileGeneric (GXDLMSProfileGeneric)";
            case 8 -> "Clock (GXDLMSClock)";
            case 18 -> "ImageTransfer (GXDLMSImageTransfer)";
            case 64 -> "SecuritySetup (GXDLMSSecuritySetup)";
            case 70 -> "DisconnectControl (GXDLMSDisconnectControl)";
            case 71 -> "Limiter (GXDLMSLimiter)";
            case 111 -> "Account (GXDLMSAccount)";
            default -> "IC-" + classId;
        };
    }

    private static String unitSymbolOf(Integer unit) {
        if (unit == null) return "";
        return switch (unit) {
            case 27 -> "W";
            case 28 -> "VA";
            case 29 -> "var";
            case 30 -> "Wh";
            case 31 -> "VAh";
            case 32 -> "varh";
            case 33 -> "A";
            case 35 -> "V";
            case 44 -> "Hz";
            default -> "";
        };
    }

    private static String quantityZh(int a, int c) {
        if (c >= 128 && c <= 254) return "厂商自定义物理量 (Manufacturer Specific)";
        if (a == 0) {
            return switch (c) {
                case 1 -> "实时时钟 (Clock)";
                case 17 -> "负荷限流器 (Limiter)";
                case 19 -> "预付费账户/信用 (Prepayment)";
                case 42 -> "COSEM 逻辑设备名 (LDN)";
                case 43 -> "安全设置与帧计数器";
                case 44 -> "固件远程升级 (Image Transfer)";
                case 96 -> "设备参数/断路器/状态";
                case 97 -> "错误与告警寄存器";
                case 98 -> "冻结账单列表";
                case 99 -> "事件与负荷曲线记录集";
                default -> "抽象物理量 C=" + c;
            };
        }
        return switch (c) {
            case 1 -> "正向有功 (+A/+P)";
            case 2 -> "反向有功 (-A/-P)";
            case 3 -> "正向无功 (+R/+Q)";
            case 4 -> "反向无功 (-R/-Q)";
            case 5, 6, 7, 8 -> "四象限无功 (Q1-Q4)";
            case 9, 10 -> "视在功率/电能 (VA)";
            case 13 -> "功率因数 (PF)";
            case 14 -> "电网频率 (Hz)";
            case 21, 41, 61 -> "A/B/C 相有功";
            case 31, 51, 71 -> "A/B/C 相电流";
            case 32, 52, 72 -> "A/B/C 相电压";
            case 91 -> "零线电流 (Neutral)";
            case 99 -> "负荷曲线记录";
            default -> "电力物理量 C=" + c;
        };
    }

    private static String quantityEn(int a, int c) {
        if (c >= 128 && c <= 254) return "Manufacturer Specific (C=" + c + ")";
        if (a == 0) {
            return switch (c) {
                case 1 -> "Clock";
                case 17 -> "Limiter";
                case 19 -> "Prepayment";
                case 42 -> "Logical Device Name (LDN)";
                case 43 -> "Security & Invocation Counter";
                case 44 -> "Image Transfer (OTA)";
                case 96 -> "Service / Disconnect / Status";
                case 97 -> "Error & Alarm Registers";
                case 98 -> "Billing Profile List";
                case 99 -> "Profile & Event Logbooks";
                default -> "Abstract Quantity C=" + c;
            };
        }
        return switch (c) {
            case 1 -> "Active Power/Energy Import (+A)";
            case 2 -> "Active Power/Energy Export (-A)";
            case 3 -> "Reactive Import (+R)";
            case 4 -> "Reactive Export (-R)";
            case 9, 10 -> "Apparent Power/Energy (VA)";
            case 13 -> "Power Factor";
            case 14 -> "Supply Frequency";
            case 31, 51, 71 -> "Phase Current (L1/L2/L3)";
            case 32, 52, 72 -> "Phase Voltage (L1/L2/L3)";
            case 91 -> "Neutral Current";
            case 99 -> "Load Profile";
            default -> "Electric Quantity C=" + c;
        };
    }

    private static String processZh(int a, int d) {
        if (a == 0) return "子标识 D=" + d;
        return switch (d) {
            case 6 -> "最大需量 (Max Demand)";
            case 7 -> "当前瞬时值 (Instantaneous)";
            case 8 -> "时间积分累计电量 (Time Integral)";
            case 29 -> "区间积分值 (Interval Integral)";
            default -> "处理方式 D=" + d;
        };
    }

    private static String processEn(int a, int d) {
        if (a == 0) return "Sub-id D=" + d;
        return switch (d) {
            case 6 -> "Maximum Demand";
            case 7 -> "Instantaneous Value";
            case 8 -> "Time Integral Total";
            case 29 -> "Interval Integral";
            default -> "Processing Mode D=" + d;
        };
    }
}
