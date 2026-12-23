package io.metertwin.core.sim;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Slf4j
@Service
public class ObisCatalogService {

    public record CatalogEntry(
            String obis,
            String name,
            String group,
            int classId,
            int attrIndex,
            String dlmsDataType,
            Integer scaler,
            Integer unit,
            String defaultMockValue
    ) {}

    private final Map<String, CatalogEntry> byObis = new LinkedHashMap<>();
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${metertwin.data-dir:./data}")
    private String dataDir = "./data";

    public ObisCatalogService() {
        registerBuiltIns();
    }

    @PostConstruct
    public void loadExternalCatalogIfPresent() {
        Path file = Path.of(dataDir, "archive", "dlms-catalog.json");
        if (!Files.exists(file)) {
            return;
        }
        try {
            List<CatalogEntry> external = objectMapper.readValue(file.toFile(), new TypeReference<>() {});
            int added = 0;
            for (CatalogEntry entry : external) {
                if (entry != null && entry.obis() != null && !entry.obis().isBlank()) {
                    byObis.putIfAbsent(entry.obis().trim(), entry);
                    added++;
                }
            }
            log.info("Loaded {} external MeterTwin DLMS catalog entries from {}", added, file);
        } catch (Exception e) {
            log.warn("Failed to load external dlms-catalog.json: {}", e.getMessage());
        }
    }

    public CatalogEntry findByObis(String obis) {
        return obis == null ? null : byObis.get(obis.trim());
    }

    public List<CatalogEntry> search(String query, String group, int limit) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        String g = group == null ? "" : group.trim().toLowerCase(Locale.ROOT);
        int cap = Math.min(Math.max(limit, 1), 200);
        List<CatalogEntry> result = new ArrayList<>();
        for (CatalogEntry e : byObis.values()) {
            if (!g.isEmpty() && (e.group() == null || !e.group().toLowerCase(Locale.ROOT).contains(g))) {
                continue;
            }
            if (!q.isEmpty()) {
                String hay = (e.obis() + " " + e.name() + " " + e.group()).toLowerCase(Locale.ROOT);
                if (!hay.contains(q)) {
                    continue;
                }
            }
            result.add(e);
            if (result.size() >= cap) {
                break;
            }
        }
        return result;
    }

    public Collection<CatalogEntry> all() {
        return byObis.values();
    }

    private void add(String obis, String name, String group, int classId, int attr,
                     String dlmsDataType, Integer scaler, Integer unit, String mock) {
        byObis.put(obis, new CatalogEntry(obis, name, group, classId, attr, dlmsDataType, scaler, unit, mock));
    }

    private void registerBuiltIns() {
        // 1. Energy (Class 3 Register; Wh=30, VAh=31, varh=32)
        add("1.0.1.8.0.255", "正向有功总电能", "电能量", 3, 2, "double_long_unsigned", -2, 30, "123450");
        add("1.0.1.8.1.255", "正向有功尖费率 (T1)", "电能量", 3, 2, "double_long_unsigned", -2, 30, "24690");
        add("1.0.1.8.2.255", "正向有功峰费率 (T2)", "电能量", 3, 2, "double_long_unsigned", -2, 30, "43208");
        add("1.0.1.8.3.255", "正向有功平费率 (T3)", "电能量", 3, 2, "double_long_unsigned", -2, 30, "34566");
        add("1.0.1.8.4.255", "正向有功谷费率 (T4)", "电能量", 3, 2, "double_long_unsigned", -2, 30, "20986");
        add("1.0.2.8.0.255", "反向有功总电能", "电能量", 3, 2, "double_long_unsigned", -2, 30, "0");
        add("1.0.2.8.1.255", "反向有功费率 1 (T1)", "电能量", 3, 2, "double_long_unsigned", -2, 30, "0");
        add("1.0.2.8.2.255", "反向有功费率 2 (T2)", "电能量", 3, 2, "double_long_unsigned", -2, 30, "0");
        add("1.0.2.8.3.255", "反向有功费率 3 (T3)", "电能量", 3, 2, "double_long_unsigned", -2, 30, "0");
        add("1.0.2.8.4.255", "反向有功费率 4 (T4)", "电能量", 3, 2, "double_long_unsigned", -2, 30, "0");
        add("1.0.15.8.0.255", "组合有功总电能 (|+A|+|-A|)", "电能量", 3, 2, "double_long_unsigned", -2, 30, "123450");
        add("1.0.16.8.0.255", "净有功总电能 (+A - -A)", "电能量", 3, 2, "double_long", -2, 30, "123450");
        add("1.0.3.8.0.255", "正向无功总电能", "电能量", 3, 2, "double_long_unsigned", -2, 32, "18500");
        add("1.0.4.8.0.255", "反向无功总电能", "电能量", 3, 2, "double_long_unsigned", -2, 32, "1200");
        add("1.0.5.8.0.255", "一象限无功总电能 (Q1)", "电能量", 3, 2, "double_long_unsigned", -2, 32, "15000");
        add("1.0.6.8.0.255", "二象限无功总电能 (Q2)", "电能量", 3, 2, "double_long_unsigned", -2, 32, "3500");
        add("1.0.7.8.0.255", "三象限无功总电能 (Q3)", "电能量", 3, 2, "double_long_unsigned", -2, 32, "800");
        add("1.0.8.8.0.255", "四象限无功总电能 (Q4)", "电能量", 3, 2, "double_long_unsigned", -2, 32, "400");
        add("1.0.9.8.0.255", "正向视在总电能", "电能量", 3, 2, "double_long_unsigned", -2, 31, "126000");
        add("1.0.10.8.0.255", "反向视在总电能", "电能量", 3, 2, "double_long_unsigned", -2, 31, "0");

        // 2. Instantaneous (W=27, VA=28, var=29, A=33, V=35, Hz=44)
        add("1.0.32.7.0.255", "A相电压 (L1)", "瞬时量", 3, 2, "long_unsigned", -1, 35, "2212");
        add("1.0.52.7.0.255", "B相电压 (L2)", "瞬时量", 3, 2, "long_unsigned", -1, 35, "2208");
        add("1.0.72.7.0.255", "C相电压 (L3)", "瞬时量", 3, 2, "long_unsigned", -1, 35, "2215");
        add("1.0.31.7.0.255", "A相电流 (L1)", "瞬时量", 3, 2, "long_unsigned", -2, 33, "580");
        add("1.0.51.7.0.255", "B相电流 (L2)", "瞬时量", 3, 2, "long_unsigned", -2, 33, "0");
        add("1.0.71.7.0.255", "C相电流 (L3)", "瞬时量", 3, 2, "long_unsigned", -2, 33, "0");
        add("1.0.91.7.0.255", "零线电流 (In)", "瞬时量", 3, 2, "long_unsigned", -2, 33, "580");
        add("1.0.1.7.0.255", "总正向有功功率", "瞬时量", 3, 2, "double_long_unsigned", 0, 27, "1240");
        add("1.0.2.7.0.255", "总反向有功功率", "瞬时量", 3, 2, "double_long_unsigned", 0, 27, "0");
        add("1.0.21.7.0.255", "A相正向有功功率", "瞬时量", 3, 2, "double_long_unsigned", 0, 27, "1240");
        add("1.0.41.7.0.255", "B相正向有功功率", "瞬时量", 3, 2, "double_long_unsigned", 0, 27, "0");
        add("1.0.61.7.0.255", "C相正向有功功率", "瞬时量", 3, 2, "double_long_unsigned", 0, 27, "0");
        add("1.0.3.7.0.255", "总正向无功功率", "瞬时量", 3, 2, "double_long_unsigned", 0, 29, "310");
        add("1.0.4.7.0.255", "总反向无功功率", "瞬时量", 3, 2, "double_long_unsigned", 0, 29, "0");
        add("1.0.9.7.0.255", "总正向视在功率", "瞬时量", 3, 2, "double_long_unsigned", 0, 28, "1280");
        add("1.0.13.7.0.255", "总功率因数 (cosφ)", "瞬时量", 3, 2, "long_unsigned", -3, 0, "970");
        add("1.0.33.7.0.255", "A相功率因数", "瞬时量", 3, 2, "long_unsigned", -3, 0, "970");
        add("1.0.53.7.0.255", "B相功率因数", "瞬时量", 3, 2, "long_unsigned", -3, 0, "970");
        add("1.0.73.7.0.255", "C相功率因数", "瞬时量", 3, 2, "long_unsigned", -3, 0, "970");
        add("1.0.14.7.0.255", "电网频率", "瞬时量", 3, 2, "long_unsigned", -2, 44, "5001");

        // 3. Max Demand (Class 4 ExtendedRegister)
        add("1.0.1.6.0.255", "当月正向有功最大需量", "最大需量", 4, 2, "double_long_unsigned", 0, 27, "2450");
        add("1.0.2.6.0.255", "当月反向有功最大需量", "最大需量", 4, 2, "double_long_unsigned", 0, 27, "0");
        add("1.0.3.6.0.255", "当月正向无功最大需量", "最大需量", 4, 2, "double_long_unsigned", 0, 29, "620");

        // 4. Firmware, Device IDs & Status
        add("1.6.0.2.0.255", "boot firmware identifier", "固件升级", 1, 2, "octet_string", null, null, "BOOT-V2.01");
        add("1.0.0.2.0.255", "Active firmware identifier", "固件升级", 1, 2, "octet_string", null, null, "MTWN-FW-2.4.1");
        add("1.0.0.2.8.255", "Active firmware signature", "固件升级", 1, 2, "octet_string", null, null, "SIG-9A3F01C2");
        add("1.0.0.2.128.255", "Active firmware build date", "固件升级", 1, 2, "octet_string", null, null, "2026-12-01");
        add("1.1.0.2.0.255", "Active firmware identifier 1", "固件升级", 1, 2, "octet_string", null, null, "COMM-FW-1.8.0");
        add("1.1.0.2.8.255", "Active firmware signature 1", "固件升级", 1, 2, "octet_string", null, null, "SIG-1B4C88E0");
        add("1.1.0.2.128.255", "Active firmware build date1", "固件升级", 1, 2, "octet_string", null, null, "2026-11-20");
        add("1.0.0.3.128.255", "Firmware flag", "固件升级", 1, 2, "octet_string", null, null, "ACTIVE-01");
        add("1.7.0.2.0.255", "Meter Nic identifier", "固件升级", 1, 2, "octet_string", null, null, "NIC-4G-MTWN01");
        add("0.0.44.0.0.255", "Image transfer", "固件升级", 18, 2, "double_long_unsigned", null, null, "256");
        add("0.0.15.0.2.255", "Image transfer activation scheduler", "固件升级", 22, 2, "octet_string", null, null, "SCHED-IDLE");
        add("0.0.10.0.107.255", "Predefined Scripts - Image activation", "固件升级", 9, 2, "octet_string", null, null, "SCRIPT-IMG-ACT");
        add("0.0.96.1.128.255", "设备扩展参数标识", "设备信息", 1, 2, "octet_string", null, null, "PARAM-DEFAULT");
        add("0.0.96.7.128.255", "number of legal firmware upgrade", "固件升级", 1, 2, "long_unsigned", null, null, "2");
        add("0.0.96.7.129.255", "number of nonlegal firmware upgrade", "固件升级", 1, 2, "long_unsigned", null, null, "0");

        add("0.0.42.0.0.255", "COSEM 逻辑设备名 (LDN)", "设备信息", 1, 2, "octet_string", null, null, "MTWN00000001");
        add("0.0.96.1.0.255", "电表出厂表号 (Device ID 1)", "设备信息", 1, 2, "octet_string", null, null, "100000001");
        add("0.0.96.1.1.255", "制造商标识 (Device ID 2)", "设备信息", 1, 2, "octet_string", null, null, "METERTWIN-OSS");
        add("0.0.96.1.2.255", "设备型号标识 (Device ID 3)", "设备信息", 1, 2, "octet_string", null, null, "DDSD101-LA");
        add("0.0.96.14.0.255", "当前运行费率", "设备信息", 1, 2, "octet_string", null, null, "T2");
        add("0.0.96.6.3.255", "电池电压", "设备信息", 3, 2, "long_unsigned", -2, 35, "364");
        add("0.0.96.12.5.255", "无线信号强度 (CSQ)", "设备信息", 1, 2, "unsigned", null, null, "23");
        add("0.0.96.7.21.255", "累计停电次数", "状态与告警", 1, 2, "long_unsigned", null, null, "3");
        add("0.0.96.7.9.255", "累计长时停电次数", "状态与告警", 1, 2, "long_unsigned", null, null, "1");
        add("0.0.97.97.0.255", "错误寄存器 (Error Register)", "状态与告警", 1, 2, "double_long_unsigned", null, null, "0");
        add("0.0.97.98.0.255", "告警寄存器 1 (Alarm Register)", "状态与告警", 1, 2, "double_long_unsigned", null, null, "0");
        add("0.0.97.98.10.255", "告警过滤器 1", "状态与告警", 1, 2, "double_long_unsigned", null, null, "4294967295");
        add("0.0.96.10.1.255", "负荷曲线状态字", "状态与告警", 1, 2, "unsigned", null, null, "0");
        add("0.0.96.11.0.255", "标准事件代码", "状态与告警", 1, 2, "enum", null, null, "0");
        add("0.0.96.11.1.255", "防窃电事件代码", "状态与告警", 1, 2, "enum", null, null, "0");
        add("0.0.96.11.2.255", "拉合闸事件代码", "状态与告警", 1, 2, "enum", null, null, "0");
        add("0.0.1.0.0.255", "电表时钟 (Clock)", "核心对象", 8, 2, "date_time", null, null, "");
        add("0.0.96.3.10.255", "继电器拉合闸控制", "核心对象", 70, 2, "boolean", null, null, "true");

        // 5. Class 7 Load/Freeze Profiles & Logbooks (Step 2 & Step 3)
        add("1.0.99.1.0.255", "负荷曲线 1 (15分钟)", "冻结与曲线", 7, 2, "array", null, null, "LP-15M");
        add("1.0.99.2.0.255", "负荷曲线 2 (30分钟)", "冻结与曲线", 7, 2, "array", null, null, "LP-30M");
        add("0.0.98.2.0.255", "日冻结曲线", "冻结与曲线", 7, 2, "array", null, null, "DAILY");
        add("0.0.98.1.0.255", "月冻结曲线", "冻结与曲线", 7, 2, "array", null, null, "MONTHLY");
        add("0.0.99.98.0.255", "标准事件日志本", "告警与事件", 7, 2, "array", null, null, "LOG-STD");
        add("0.0.99.98.1.255", "防窃电/欺诈事件日志本", "告警与事件", 7, 2, "array", null, null, "LOG-FRAUD");
        add("0.0.99.98.2.255", "拉合闸控制事件日志本", "告警与事件", 7, 2, "array", null, null, "LOG-RELAY");
        add("0.0.99.98.4.255", "电能质量事件日志本", "告警与事件", 7, 2, "array", null, null, "LOG-PQ");

        // 6. Business Parameter Templates & Display / Status
        add("0.0.21.0.1.255", "自动轮显列表 (Auto Display)", "业务模板", 7, 2, "array", null, null, "DISP-AUTO");
        add("0.0.21.0.2.255", "按键轮显列表 (Alt Display)", "业务模板", 7, 2, "array", null, null, "DISP-ALT");
        add("0.0.13.0.0.255", "分时电价日历 (TOU Activity Calendar)", "业务模板", 20, 2, "octet_string", null, null, "TOU-CAL");
        add("0.0.11.0.0.255", "节假日表 (Special Days Table)", "业务模板", 11, 2, "array", null, null, "HOLIDAY");
        add("0.0.17.0.0.255", "负荷限流器 (Load Limiter)", "业务模板", 71, 4, "uint32", null, null, "LIMITER");
        add("0.0.97.98.11.255", "告警过滤器 1 (Alarm Filter 1)", "业务模板", 1, 2, "uint32", null, null, "0");
        add("0.0.97.98.12.255", "告警过滤器 2 (Alarm Filter 2)", "业务模板", 1, 2, "uint32", null, null, "0");
        add("0.0.96.10.2.255", "负荷曲线状态字 (Profile Status 2)", "核心对象", 1, 2, "uint8", null, null, "0");
        add("0.0.96.10.5.255", "冻结曲线状态字 (Profile Status 5)", "核心对象", 1, 2, "uint8", null, null, "0");

        // 7. Firmware Upgrade & Prepayment / Security
        add("0.0.44.0.0.255", "固件远程升级 (Image Transfer)", "固件与安全", 18, 6, "enum", null, null, "0");
        add("0.0.43.0.0.255", "安全配置 (Security Setup)", "固件与安全", 64, 2, "uint8", null, null, "48");
        add("0.0.19.0.0.255", "预付费账户 (Account)", "预付费与限流", 111, 2, "int32", -2, null, "10000");
        add("0.0.19.10.0.255", "预付费余额 (Credit)", "预付费与限流", 112, 2, "int32", -2, null, "10000");
        add("0.0.19.20.0.255", "预付费扣费 (Charge)", "预付费与限流", 113, 2, "int32", -2, null, "65");
        add("0.0.19.40.0.255", "STS Token 充值入口", "预付费与限流", 1, 2, "octet_string", null, null, "");

        // 8. DCU Concentrator Extended Parameters
        add("0.0.128.14.1.255", "时钟超差阈值 (Clock Over Threshold)", "DCU 参数", 1, 2, "uint16", null, null, "30");
        add("0.0.128.14.2.255", "月超差阈值 (Month Over Threshold)", "DCU 参数", 1, 2, "uint16", null, null, "300");
        add("0.0.128.14.3.255", "广播对时时间 (Broadcast Time Check)", "DCU 参数", 1, 2, "visible_string", null, null, "00:00:00");
        add("0.0.128.14.4.255", "信号强度 (Signal Strength)", "DCU 参数", 1, 2, "uint8", null, null, "23");
        add("0.0.128.14.6.255", "负荷曲线密度 (LP Density)", "DCU 参数", 1, 2, "uint16", null, null, "15");
        add("1.0.96.138.0.255", "心跳周期 (Heart Beat Cycle)", "DCU 参数", 1, 2, "uint16", null, null, "5");
        add("1.0.96.142.0.255", "自动注册模式 (Auto Register Mode)", "DCU 参数", 1, 2, "uint8", null, null, "1");
        add("1.0.96.143.0.255", "推送状态 (Push Status)", "DCU 参数", 1, 2, "uint8", null, null, "1");
        add("0.0.128.96.0.255", "通用参数 (DCU General Param)", "DCU 参数", 1, 2, "uint16", null, null, "0");
    }
}
