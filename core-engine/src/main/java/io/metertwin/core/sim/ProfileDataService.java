package io.metertwin.core.sim;

import io.metertwin.core.model.CaptureObjectDef;
import io.metertwin.core.model.EventLogEntry;
import io.metertwin.core.model.MeterSimSnapshot;
import io.metertwin.core.model.MeterSimState;
import io.metertwin.core.model.VirtualMeterRuntime;
import io.metertwin.core.model.WorkingCondition;
import gurux.dlms.GXDLMSClient;
import gurux.dlms.GXDateTime;
import gurux.dlms.GXUInt16;
import gurux.dlms.GXUInt32;
import gurux.dlms.GXUInt8;
import gurux.dlms.ValueEventArgs;
import gurux.dlms.enums.DataType;
import gurux.dlms.enums.ObjectType;
import gurux.dlms.enums.Unit;
import gurux.dlms.objects.GXDLMSClock;
import gurux.dlms.objects.GXDLMSData;
import gurux.dlms.objects.GXDLMSDemandRegister;
import gurux.dlms.objects.GXDLMSExtendedRegister;
import gurux.dlms.objects.GXDLMSObject;
import gurux.dlms.objects.GXDLMSProfileGeneric;
import gurux.dlms.objects.GXDLMSRegister;
import gurux.dlms.objects.enums.SortMethod;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Class 7 GXDLMSProfileGeneric simulation service:
 * supports 15m/30m Load Profiles, Daily/Monthly Freezes, 4 Standard Event Logbooks,
 * Selective Access (RangeDescriptor & EntryDescriptor), LP gap injection, and UI previews.
 */
@Service
public class ProfileDataService {

    public static final String OBIS_LP_1 = "1.0.99.1.0.255";
    public static final String OBIS_LP_2 = "1.0.99.2.0.255";
    public static final String OBIS_DAILY = "0.0.98.2.0.255";
    public static final String OBIS_MONTHLY = "0.0.98.1.0.255";
    public static final String OBIS_LOG_STD = "0.0.99.98.0.255";
    public static final String OBIS_LOG_FRAUD = "0.0.99.98.1.255";
    public static final String OBIS_LOG_RELAY = "0.0.99.98.2.255";
    public static final String OBIS_LOG_PQ = "0.0.99.98.4.255";
    public static final String OBIS_DISPLAY_AUTO = "0.0.21.0.1.255";
    public static final String OBIS_DISPLAY_ALT = "0.0.21.0.2.255";

    private static final int MAX_BUILD_ROWS = 400;
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .withZone(ZoneId.systemDefault());

    public static final List<String> BUILTIN_PROFILE_OBIS = List.of(
            OBIS_LP_1, OBIS_LP_2, OBIS_DAILY, OBIS_MONTHLY,
            OBIS_LOG_STD, OBIS_LOG_FRAUD, OBIS_LOG_RELAY, OBIS_LOG_PQ,
            OBIS_DISPLAY_AUTO, OBIS_DISPLAY_ALT
    );

    public record ColumnMeta(String obis, int classId, int attrIndex, String label, String unit) {}

    public record PreviewRow(String timestamp, boolean missing, List<String> values) {}

    public record ProfilePreview(
            String obis,
            String name,
            long capturePeriodSec,
            int entriesInUse,
            int profileEntries,
            boolean gapActive,
            String gapWindow,
            boolean templateReady,
            List<ColumnMeta> columns,
            List<PreviewRow> rows
    ) {}

    public record TimeRange(Instant from, Instant to) {}

    private final MeterSimulationService simulationService;
    private final MeterPhysicsEngine physicsEngine;

    @Autowired
    public ProfileDataService(MeterSimulationService simulationService, MeterPhysicsEngine physicsEngine) {
        this.simulationService = simulationService;
        this.physicsEngine = physicsEngine;
    }

    public ProfileDataService(MeterSimulationService simulationService) {
        this(simulationService, new MeterPhysicsEngine());
    }

    public boolean isLogbook(String obis) {
        return obis != null && obis.startsWith("0.0.99.98.");
    }

    public boolean isLoadProfile(String obis) {
        return OBIS_LP_1.equals(obis) || OBIS_LP_2.equals(obis);
    }

    public boolean isDisplayProfile(String obis) {
        return OBIS_DISPLAY_AUTO.equals(obis) || OBIS_DISPLAY_ALT.equals(obis);
    }

    public String profileName(String obis) {
        if (obis == null) return "负荷曲线";
        return switch (obis) {
            case OBIS_LP_1 -> "负荷曲线 1 (15分钟)";
            case OBIS_LP_2 -> "负荷曲线 2 (30分钟)";
            case OBIS_DAILY -> "日冻结曲线 (Daily)";
            case OBIS_MONTHLY -> "月冻结曲线 (Monthly)";
            case OBIS_LOG_STD -> "标准事件日志本";
            case OBIS_LOG_FRAUD -> "防窃电/欺诈事件日志本";
            case OBIS_LOG_RELAY -> "拉合闸控制事件日志本";
            case OBIS_LOG_PQ -> "电能质量事件日志本";
            case OBIS_DISPLAY_AUTO -> "自动轮显列表 (Auto Display)";
            case OBIS_DISPLAY_ALT -> "按键轮显列表 (Alt Display)";
            default -> "通用曲线 (" + obis + ")";
        };
    }

    public long defaultCapturePeriod(String obis) {
        if (obis == null) return 900L;
        return switch (obis) {
            case OBIS_LP_1 -> 900L;
            case OBIS_LP_2 -> 1800L;
            case OBIS_DAILY -> 86400L;
            case OBIS_MONTHLY -> 2592000L;
            case OBIS_LOG_STD, OBIS_LOG_FRAUD, OBIS_LOG_RELAY, OBIS_LOG_PQ,
                 OBIS_DISPLAY_AUTO, OBIS_DISPLAY_ALT -> 0L;
            default -> 1800L;
        };
    }

    public long getCapturePeriod(String logicalAddr, String obis) {
        MeterSimState st = simulationService.getOrCreateState(logicalAddr);
        Map<String, Long> custom = st.getProfilePeriods();
        if (custom != null && custom.containsKey(obis)) {
            return custom.get(obis);
        }
        return defaultCapturePeriod(obis);
    }

    public int defaultProfileEntries(String obis) {
        if (isLogbook(obis)) return 200;
        if (OBIS_DAILY.equals(obis)) return 90;
        if (OBIS_MONTHLY.equals(obis)) return 24;
        return 2880;
    }

    public List<CaptureObjectDef> defaultCaptureObjects(String obis) {
        if (isDisplayProfile(obis)) {
            return List.of(
                    new CaptureObjectDef(8, "0.0.1.0.0.255", 2, 0),
                    new CaptureObjectDef(3, "1.0.1.8.0.255", 2, 0),
                    new CaptureObjectDef(3, "1.0.32.7.0.255", 2, 0)
            );
        }
        if (isLogbook(obis)) {
            String codeObis = switch (obis) {
                case OBIS_LOG_FRAUD -> "0.0.96.11.1.255";
                case OBIS_LOG_RELAY -> "0.0.96.11.2.255";
                case OBIS_LOG_PQ -> "0.0.96.11.4.255";
                default -> "0.0.96.11.0.255";
            };
            return List.of(
                    new CaptureObjectDef(8, "0.0.1.0.0.255", 2, 0),
                    new CaptureObjectDef(1, codeObis, 2, 0)
            );
        }
        if (OBIS_DAILY.equals(obis)) {
            return List.of(
                    new CaptureObjectDef(8, "0.0.1.0.0.255", 2, 0),
                    new CaptureObjectDef(3, "1.0.1.8.0.255", 2, 0),
                    new CaptureObjectDef(3, "1.0.1.8.1.255", 2, 0),
                    new CaptureObjectDef(3, "1.0.1.8.2.255", 2, 0),
                    new CaptureObjectDef(3, "1.0.1.8.3.255", 2, 0),
                    new CaptureObjectDef(3, "1.0.1.8.4.255", 2, 0),
                    new CaptureObjectDef(3, "1.0.2.8.0.255", 2, 0),
                    new CaptureObjectDef(3, "1.0.3.8.0.255", 2, 0)
            );
        }
        if (OBIS_MONTHLY.equals(obis)) {
            return List.of(
                    new CaptureObjectDef(8, "0.0.1.0.0.255", 2, 0),
                    new CaptureObjectDef(3, "1.0.1.8.0.255", 2, 0),
                    new CaptureObjectDef(3, "1.0.1.8.1.255", 2, 0),
                    new CaptureObjectDef(3, "1.0.1.8.2.255", 2, 0),
                    new CaptureObjectDef(3, "1.0.1.8.3.255", 2, 0),
                    new CaptureObjectDef(3, "1.0.1.8.4.255", 2, 0),
                    new CaptureObjectDef(3, "1.0.2.8.0.255", 2, 0),
                    new CaptureObjectDef(4, "1.0.1.6.0.255", 2, 0)
            );
        }
        if (isLoadProfile(obis)) {
            return List.of(
                    new CaptureObjectDef(8, "0.0.1.0.0.255", 2, 0),
                    new CaptureObjectDef(3, "1.0.1.8.0.255", 2, 0),
                    new CaptureObjectDef(3, "1.0.2.8.0.255", 2, 0),
                    new CaptureObjectDef(3, "1.0.3.8.0.255", 2, 0),
                    new CaptureObjectDef(3, "1.0.32.7.0.255", 2, 0),
                    new CaptureObjectDef(3, "1.0.31.7.0.255", 2, 0)
            );
        }
        return List.of(
                new CaptureObjectDef(8, "0.0.1.0.0.255", 2, 0),
                new CaptureObjectDef(3, "1.0.1.8.0.255", 2, 0),
                new CaptureObjectDef(3, "1.0.2.8.0.255", 2, 0)
        );
    }

    public List<CaptureObjectDef> getActiveCaptureObjects(String logicalAddr, String obis) {
        List<CaptureObjectDef> configured = simulationService.getConfiguredCaptureObjects(logicalAddr, obis);
        if (configured != null && !configured.isEmpty()) {
            return configured;
        }
        MeterSimState st = simulationService.getOrCreateState(logicalAddr);
        if (st.isRequireTemplateConfig() && !simulationService.isCaptureConfigured(logicalAddr, obis)) {
            return List.of();
        }
        return defaultCaptureObjects(obis);
    }

    public void syncProfileCaptureObjects(String logicalAddr, GXDLMSProfileGeneric pg) {
        if (pg == null) return;
        List<CaptureObjectDef> defs = getActiveCaptureObjects(logicalAddr, pg.getLogicalName());
        applyCaptureObjects(pg, defs);
    }

    private void applyCaptureObjects(GXDLMSProfileGeneric pg, List<CaptureObjectDef> defs) {
        pg.getCaptureObjects().clear();
        GXDLMSObject sortObj = null;
        int sortAttr = 2;
        for (CaptureObjectDef def : defs) {
            GXDLMSObject obj = createCaptureCosemObject(def);
            pg.addCaptureObject(obj, def.getAttrIndex(), def.getDataIndex());
            if (sortObj == null && (def.getClassId() == 8 || "0.0.1.0.0.255".equals(def.getObis()))) {
                sortObj = obj;
                sortAttr = def.getAttrIndex();
            }
        }
        if (sortObj != null) {
            pg.setSortObject(sortObj);
            pg.setSortObjectAttributeIndex(sortAttr);
        } else {
            pg.setSortObject(null);
        }
    }

    private GXDLMSObject createCaptureCosemObject(CaptureObjectDef def) {
        int cid = def.getClassId();
        String obis = def.getObis();
        if (cid == 8 || "0.0.1.0.0.255".equals(obis)) {
            return new GXDLMSClock(obis);
        }
        if (cid == 3) {
            if ("1.0.32.7.0.255".equals(obis) || "1.0.52.7.0.255".equals(obis) || "1.0.72.7.0.255".equals(obis)) {
                return reg(obis, 0.1, Unit.VOLTAGE);
            }
            if ("1.0.31.7.0.255".equals(obis) || "1.0.51.7.0.255".equals(obis) || "1.0.71.7.0.255".equals(obis)) {
                return reg(obis, 0.01, Unit.CURRENT);
            }
            if (obis.startsWith("1.0.3.8.") || obis.startsWith("1.0.4.8.")) {
                return reg(obis, 1, Unit.REACTIVE_ENERGY);
            }
            return reg(obis, 1, Unit.ACTIVE_ENERGY);
        }
        if (cid == 4) {
            GXDLMSExtendedRegister er = new GXDLMSExtendedRegister(obis);
            er.setScaler(1.0);
            er.setUnit(Unit.ACTIVE_POWER);
            return er;
        }
        if (cid == 5) {
            GXDLMSDemandRegister dr = new GXDLMSDemandRegister(obis);
            dr.setScaler(1.0);
            dr.setUnit(Unit.ACTIVE_POWER);
            return dr;
        }
        if (cid == 1) {
            return new GXDLMSData(obis);
        }
        try {
            ObjectType ot = ObjectType.forValue(cid);
            if (ot != null && ot != ObjectType.NONE) {
                GXDLMSObject created = GXDLMSClient.createObject(ot);
                if (created != null) {
                    created.setLogicalName(obis);
                    return created;
                }
            }
        } catch (Exception ignored) {
        }
        return new GXDLMSData(obis);
    }

    public GXDLMSProfileGeneric createProfileObject(String obis) {
        GXDLMSProfileGeneric pg = new GXDLMSProfileGeneric(obis);
        pg.setSortMethod(SortMethod.FIFO);
        pg.setCapturePeriod(defaultCapturePeriod(obis));
        pg.setProfileEntries(defaultProfileEntries(obis));
        applyCaptureObjects(pg, defaultCaptureObjects(obis));
        return pg;
    }

    public List<Object[]> buildRows(String logicalAddr, VirtualMeterRuntime runtime, String obis,
                                    Instant fromOpt, Instant toOpt) {
        if (isDisplayProfile(obis)) {
            return List.of();
        }
        List<CaptureObjectDef> cols = getActiveCaptureObjects(logicalAddr, obis);
        if (cols.isEmpty()) {
            return List.of();
        }
        MeterSimState st = simulationService.getOrCreateState(logicalAddr);
        if (isLogbook(obis)) {
            List<EventLogEntry> entries = new ArrayList<>(simulationService.listEvents(logicalAddr, obis));
            Collections.reverse(entries);
            List<Object[]> rows = new ArrayList<>();
            for (EventLogEntry e : entries) {
                Instant ts = Instant.ofEpochMilli(e.getTimestampMs());
                if (fromOpt != null && ts.isBefore(fromOpt)) continue;
                if (toOpt != null && ts.isAfter(toOpt)) continue;
                Object[] row = new Object[cols.size()];
                for (int i = 0; i < cols.size(); i++) {
                    row[i] = resolveLogbookColumnValue(cols.get(i), ts, e.getEventCode());
                }
                rows.add(row);
            }
            return rows;
        }

        long offsetSec = runtime != null ? runtime.getTimeOffsetSeconds() : 0L;
        Instant liveNow = VirtualClockService.currentNow();
        Instant meterNow = liveNow.plusSeconds(offsetSec);
        MeterSimSnapshot liveSnap = simulationService.getSnapshot(logicalAddr, runtime);
        boolean gapActive = isGapActive(st, obis);
        List<Instant> slots = buildTimeSlots(obis, meterNow, getCapturePeriod(logicalAddr, obis), fromOpt, toOpt);

        List<Object[]> rows = new ArrayList<>();
        for (Instant meterSlot : slots) {
            if (gapActive && isInGapWindow(meterSlot, meterNow, st)) {
                continue;
            }
            Instant wallEquivalent = meterSlot.minusSeconds(offsetSec);
            MeterPhysicsEngine.HistoricalPoint pt = physicsEngine.computeHistoricalPoint(
                    logicalAddr, st, liveSnap, liveNow, offsetSec, wallEquivalent);
            Object[] row = new Object[cols.size()];
            for (int i = 0; i < cols.size(); i++) {
                row[i] = resolveHistoricalColumnValue(cols.get(i), meterSlot, pt, liveSnap);
            }
            rows.add(row);
        }
        return rows;
    }

    public ProfilePreview buildPreview(String logicalAddr, VirtualMeterRuntime runtime, String obis, int maxRows) {
        String targetObis = (obis == null || obis.isBlank()) ? OBIS_LP_1 : obis.trim();
        MeterSimState st = simulationService.getOrCreateState(logicalAddr);
        long offsetSec = runtime != null ? runtime.getTimeOffsetSeconds() : 0L;
        Instant liveNow = VirtualClockService.currentNow();
        Instant meterNow = liveNow.plusSeconds(offsetSec);
        MeterSimSnapshot liveSnap = simulationService.getSnapshot(logicalAddr, runtime);
        long periodSec = getCapturePeriod(logicalAddr, targetObis);
        boolean gapActive = isGapActive(st, targetObis);
        boolean templateReady = simulationService.isProfileReadyForRead(logicalAddr, targetObis);
        String gapWindow = String.format(Locale.ROOT, "%02d:00-%02d:00", st.getLpGapStartHour(), st.getLpGapEndHour());

        List<CaptureObjectDef> activeCols = getActiveCaptureObjects(logicalAddr, targetObis);
        List<CaptureObjectDef> displayCols = activeCols.isEmpty() ? defaultCaptureObjects(targetObis) : activeCols;
        List<ColumnMeta> cols = toColumnMetas(targetObis, displayCols);
        List<PreviewRow> previewRows = new ArrayList<>();

        if (isDisplayProfile(targetObis)) {
            return new ProfilePreview(targetObis, profileName(targetObis), periodSec,
                    activeCols.size(), defaultProfileEntries(targetObis), false, gapWindow, templateReady, cols, previewRows);
        }

        if (isLogbook(targetObis)) {
            List<EventLogEntry> entries = simulationService.listEvents(logicalAddr, targetObis);
            for (int i = 0; i < Math.min(maxRows, entries.size()); i++) {
                EventLogEntry e = entries.get(i);
                List<String> vals = new ArrayList<>();
                for (int c = 1; c < displayCols.size(); c++) {
                    vals.add(c == 1 ? (e.getEventCode() + " · " + e.getName()) : "-");
                }
                if (vals.isEmpty()) vals.add(e.getEventCode() + " · " + e.getName());
                previewRows.add(new PreviewRow(
                        TS_FMT.format(Instant.ofEpochMilli(e.getTimestampMs())),
                        false,
                        vals
                ));
            }
            return new ProfilePreview(targetObis, profileName(targetObis), periodSec,
                    entries.size(), defaultProfileEntries(targetObis), false, gapWindow, templateReady, cols, previewRows);
        }

        List<Instant> slots = buildTimeSlots(targetObis, meterNow, periodSec, null, null);
        for (int i = slots.size() - 1; i >= 0 && previewRows.size() < maxRows; i--) {
            Instant slot = slots.get(i);
            boolean missing = gapActive && isInGapWindow(slot, meterNow, st);
            if (missing) {
                previewRows.add(new PreviewRow(TS_FMT.format(slot), true, List.of("缺数空洞 (已注入)")));
                continue;
            }
            MeterPhysicsEngine.HistoricalPoint pt = physicsEngine.computeHistoricalPoint(
                    logicalAddr, st, liveSnap, liveNow, offsetSec, slot.minusSeconds(offsetSec));
            previewRows.add(new PreviewRow(TS_FMT.format(slot), false, formatDynamicPreviewValues(displayCols, slot, pt, liveSnap)));
        }

        int presentCount = (int) slots.stream().filter(t -> !(gapActive && isInGapWindow(t, meterNow, st))).count();
        return new ProfilePreview(targetObis, profileName(targetObis), periodSec,
                presentCount, defaultProfileEntries(targetObis), gapActive, gapWindow, templateReady, cols, previewRows);
    }

    public TimeRange extractRange(ValueEventArgs arg) {
        if (arg == null || arg.getSelector() != 1 || arg.getParameters() == null) {
            return null;
        }
        Object params = arg.getParameters();
        List<?> list = null;
        if (params instanceof List<?> l) {
            list = l;
        } else if (params instanceof Object[] arr) {
            list = List.of(arr);
        }
        if (list == null || list.size() < 3) {
            return null;
        }
        Instant from = toInstant(list.get(1));
        Instant to = toInstant(list.get(2));
        if (from == null && to == null) {
            return null;
        }
        return new TimeRange(from, to);
    }

    private Instant toInstant(Object obj) {
        if (obj == null) return null;
        if (obj instanceof GXDateTime gx) {
            return gx.getMeterCalendar() != null ? gx.getMeterCalendar().toInstant() : null;
        }
        if (obj instanceof Date d) {
            return d.toInstant();
        }
        if (obj instanceof byte[] bytes && bytes.length >= 4) {
            try {
                GXDateTime gx = (GXDateTime) GXDLMSClient.changeType(bytes, DataType.DATETIME, false);
                if (gx != null && gx.getMeterCalendar() != null) {
                    return gx.getMeterCalendar().toInstant();
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private Object resolveLogbookColumnValue(CaptureObjectDef def, Instant ts, int eventCode) {
        String obis = def.getObis();
        if (def.getClassId() == 8 || "0.0.1.0.0.255".equals(obis)) {
            return new GXDateTime(Date.from(ts));
        }
        if (obis != null && obis.startsWith("0.0.96.11.")) {
            return new GXUInt16(Math.max(0, eventCode));
        }
        if (obis != null && obis.startsWith("0.0.96.10.")) {
            return new GXUInt8((short) 0);
        }
        return new GXUInt16(Math.max(0, eventCode));
    }

    private Object resolveHistoricalColumnValue(CaptureObjectDef def, Instant slot,
                                                MeterPhysicsEngine.HistoricalPoint pt, MeterSimSnapshot liveSnap) {
        String obis = def.getObis();
        if (def.getClassId() == 8 || "0.0.1.0.0.255".equals(obis)) {
            return new GXDateTime(Date.from(slot));
        }
        if ((def.getClassId() == 4 || def.getClassId() == 5) && def.getAttrIndex() == 5) {
            return new GXDateTime(Date.from(slot));
        }
        if (obis != null && obis.startsWith("0.0.96.10.")) {
            return new GXUInt8((short) 0);
        }
        if (obis == null) return new GXUInt32(0);
        return switch (obis) {
            case "1.0.1.8.0.255" -> u32Energy(pt.impActiveTotal());
            case "1.0.1.8.1.255" -> u32Energy(pt.impActiveT1());
            case "1.0.1.8.2.255" -> u32Energy(pt.impActiveT2());
            case "1.0.1.8.3.255" -> u32Energy(pt.impActiveT3());
            case "1.0.1.8.4.255" -> u32Energy(pt.impActiveT4());
            case "1.0.2.8.0.255" -> u32Energy(pt.expActiveTotal());
            case "1.0.3.8.0.255" -> u32Energy(pt.impReactiveTotal());
            case "1.0.4.8.0.255" -> u32Energy(pt.impReactiveTotal() * 0.15);
            case "1.0.32.7.0.255", "1.0.52.7.0.255", "1.0.72.7.0.255" ->
                    new GXUInt16((int) Math.max(0, Math.min(65535, Math.round(pt.voltageL1() * 10.0))));
            case "1.0.31.7.0.255", "1.0.51.7.0.255", "1.0.71.7.0.255" ->
                    new GXUInt16((int) Math.max(0, Math.min(65535, Math.round(pt.currentL1() * 100.0))));
            case "1.0.1.6.0.255", "1.0.1.6.1.255", "1.0.1.6.2.255", "1.0.1.6.3.255", "1.0.1.6.4.255" ->
                    new GXUInt32(Math.max(0L, Math.round(pt.maxDemandActive() * 1000.0)));
            case "1.0.1.7.0.255", "1.0.2.7.0.255" ->
                    new GXUInt32(Math.max(0L, Math.round((liveSnap != null ? liveSnap.getActivePowerTotal() : 0.0) * 1000.0)));
            default -> new GXUInt32(0);
        };
    }

    private List<String> formatDynamicPreviewValues(List<CaptureObjectDef> cols, Instant slot,
                                                    MeterPhysicsEngine.HistoricalPoint pt, MeterSimSnapshot liveSnap) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < cols.size(); i++) {
            CaptureObjectDef def = cols.get(i);
            if (i == 0 && (def.getClassId() == 8 || "0.0.1.0.0.255".equals(def.getObis()))) {
                continue;
            }
            out.add(formatSinglePreviewValue(def, slot, pt, liveSnap));
        }
        return out;
    }

    private String formatSinglePreviewValue(CaptureObjectDef def, Instant slot,
                                            MeterPhysicsEngine.HistoricalPoint pt, MeterSimSnapshot liveSnap) {
        String obis = def.getObis();
        if (def.getClassId() == 8 || "0.0.1.0.0.255".equals(obis)) return TS_FMT.format(slot);
        if ((def.getClassId() == 4 || def.getClassId() == 5) && def.getAttrIndex() == 5) return TS_FMT.format(slot);
        if (obis != null && obis.startsWith("0.0.96.10.")) return "0x00";
        if (obis == null) return "0";
        return switch (obis) {
            case "1.0.1.8.0.255" -> fmt2(pt.impActiveTotal());
            case "1.0.1.8.1.255" -> fmt2(pt.impActiveT1());
            case "1.0.1.8.2.255" -> fmt2(pt.impActiveT2());
            case "1.0.1.8.3.255" -> fmt2(pt.impActiveT3());
            case "1.0.1.8.4.255" -> fmt2(pt.impActiveT4());
            case "1.0.2.8.0.255" -> fmt2(pt.expActiveTotal());
            case "1.0.3.8.0.255" -> fmt2(pt.impReactiveTotal());
            case "1.0.4.8.0.255" -> fmt2(pt.impReactiveTotal() * 0.15);
            case "1.0.32.7.0.255", "1.0.52.7.0.255", "1.0.72.7.0.255" ->
                    String.format(Locale.ROOT, "%.1f", pt.voltageL1());
            case "1.0.31.7.0.255", "1.0.51.7.0.255", "1.0.71.7.0.255" -> fmt2(pt.currentL1());
            case "1.0.1.6.0.255", "1.0.1.6.1.255", "1.0.1.6.2.255", "1.0.1.6.3.255", "1.0.1.6.4.255" ->
                    fmt2(pt.maxDemandActive());
            case "1.0.1.7.0.255", "1.0.2.7.0.255" ->
                    fmt2(liveSnap != null ? liveSnap.getActivePowerTotal() : 0.0);
            default -> "0";
        };
    }

    private List<ColumnMeta> toColumnMetas(String profileObis, List<CaptureObjectDef> defs) {
        List<ColumnMeta> out = new ArrayList<>();
        ObisCatalogService cat = simulationService.getCatalogService();
        for (CaptureObjectDef def : defs) {
            String obis = def.getObis();
            String label;
            String unit = "";
            if ("0.0.1.0.0.255".equals(obis)) {
                label = isLogbook(profileObis) ? "事件时间" : (OBIS_DAILY.equals(profileObis) ? "冻结时间" : "采集时间");
            } else if (obis != null && obis.startsWith("0.0.96.11.")) {
                label = "事件代码与描述";
            } else if (obis != null && obis.startsWith("0.0.96.10.")) {
                label = "状态字";
            } else {
                ObisCatalogService.CatalogEntry entry = cat != null ? cat.findByObis(obis) : null;
                label = switch (obis) {
                    case "1.0.1.8.0.255" -> "+A 总";
                    case "1.0.1.8.1.255" -> "T1 尖";
                    case "1.0.1.8.2.255" -> "T2 峰";
                    case "1.0.1.8.3.255" -> "T3 平";
                    case "1.0.1.8.4.255" -> "T4 谷";
                    case "1.0.2.8.0.255" -> "-A 总";
                    case "1.0.3.8.0.255" -> "+R 总";
                    case "1.0.32.7.0.255" -> "A相电压";
                    case "1.0.31.7.0.255" -> "A相电流";
                    case "1.0.1.6.0.255" -> "最大需量";
                    default -> entry != null ? entry.name() : obis;
                };
                if (obis.startsWith("1.0.1.8.") || obis.startsWith("1.0.2.8.")) unit = "kWh";
                else if (obis.startsWith("1.0.3.8.") || obis.startsWith("1.0.4.8.")) unit = "kvarh";
                else if (obis.startsWith("1.0.32.7.") || obis.startsWith("1.0.52.7.") || obis.startsWith("1.0.72.7.")) unit = "V";
                else if (obis.startsWith("1.0.31.7.") || obis.startsWith("1.0.51.7.") || obis.startsWith("1.0.71.7.")) unit = "A";
                else if (obis.startsWith("1.0.1.6.") || obis.startsWith("1.0.1.7.")) unit = "kW";
            }
            out.add(new ColumnMeta(obis, def.getClassId(), def.getAttrIndex(), label, unit));
        }
        return out;
    }

    private List<Instant> buildTimeSlots(String obis, Instant meterNow, long periodSec, Instant fromOpt, Instant toOpt) {
        ZoneId zone = ZoneId.systemDefault();
        List<Instant> slots = new ArrayList<>();
        if (OBIS_MONTHLY.equals(obis)) {
            ZonedDateTime endM = (toOpt != null ? toOpt : meterNow).atZone(zone)
                    .withDayOfMonth(1).truncatedTo(ChronoUnit.DAYS);
            ZonedDateTime startM = fromOpt != null
                    ? fromOpt.atZone(zone).withDayOfMonth(1).truncatedTo(ChronoUnit.DAYS)
                    : endM.minusMonths(11);
            ZonedDateTime cur = startM;
            while (!cur.isAfter(endM) && slots.size() < MAX_BUILD_ROWS) {
                Instant t = cur.toInstant();
                if ((fromOpt == null || !t.isBefore(fromOpt)) && (toOpt == null || !t.isAfter(toOpt))) {
                    slots.add(t);
                }
                cur = cur.plusMonths(1);
            }
            return slots;
        }
        if (OBIS_DAILY.equals(obis)) {
            ZonedDateTime endD = (toOpt != null ? toOpt : meterNow).atZone(zone).truncatedTo(ChronoUnit.DAYS);
            ZonedDateTime startD = fromOpt != null
                    ? fromOpt.atZone(zone).truncatedTo(ChronoUnit.DAYS)
                    : endD.minusDays(13);
            ZonedDateTime cur = startD;
            while (!cur.isAfter(endD) && slots.size() < MAX_BUILD_ROWS) {
                Instant t = cur.toInstant();
                if ((fromOpt == null || !t.isBefore(fromOpt)) && (toOpt == null || !t.isAfter(toOpt))) {
                    slots.add(t);
                }
                cur = cur.plusDays(1);
            }
            return slots;
        }

        long step = Math.max(60L, periodSec > 0 ? periodSec : 900L);
        long endEpoch = ((toOpt != null ? toOpt : meterNow).getEpochSecond() / step) * step;
        long defaultSpan = 48L * 3600L;
        long startEpoch = fromOpt != null
                ? ((fromOpt.getEpochSecond() + step - 1) / step) * step
                : endEpoch - defaultSpan + step;
        if (endEpoch >= startEpoch && (endEpoch - startEpoch) / step + 1 > MAX_BUILD_ROWS) {
            startEpoch = endEpoch - (long) (MAX_BUILD_ROWS - 1) * step;
        }
        for (long sec = startEpoch; sec <= endEpoch && slots.size() < MAX_BUILD_ROWS; sec += step) {
            slots.add(Instant.ofEpochSecond(sec));
        }
        return slots;
    }

    private boolean isGapActive(MeterSimState st, String obis) {
        if (!isLoadProfile(obis)) return false;
        return st.isLpGapEnabled() || st.getCondition() == WorkingCondition.LP_GAP;
    }

    private boolean isInGapWindow(Instant slot, Instant meterNow, MeterSimState st) {
        ZoneId zone = ZoneId.systemDefault();
        ZonedDateTime slotZ = slot.atZone(zone);
        ZonedDateTime nowZ = meterNow.atZone(zone);
        if (!slotZ.toLocalDate().equals(nowZ.toLocalDate())) {
            return false;
        }
        int h = slotZ.getHour();
        return h >= st.getLpGapStartHour() && h < st.getLpGapEndHour();
    }

    private static GXDLMSRegister reg(String obis, double scaler, Unit unit) {
        GXDLMSRegister r = new GXDLMSRegister(obis);
        r.setScaler(scaler);
        r.setUnit(unit);
        return r;
    }

    private static GXUInt32 u32Energy(double kwh) {
        return new GXUInt32(Math.max(0L, Math.min(0xFFFFFFFFL, Math.round(kwh * 100.0))));
    }

    private static String fmt2(double v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }
}
