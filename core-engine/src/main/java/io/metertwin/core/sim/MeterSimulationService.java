package io.metertwin.core.sim;

import io.metertwin.core.model.CaptureObjectDef;
import io.metertwin.core.model.CustomObisOverride;
import io.metertwin.core.model.EventLogEntry;
import io.metertwin.core.model.EventPreset;
import io.metertwin.core.model.ImageTransferState;
import io.metertwin.core.model.ItemFaultMode;
import io.metertwin.core.model.MeterPersona;
import io.metertwin.core.model.MeterSimSnapshot;
import io.metertwin.core.model.MeterSimState;
import io.metertwin.core.model.PrepayState;
import io.metertwin.core.model.TemplateStatusEntry;
import io.metertwin.core.model.VirtualMeterRuntime;
import io.metertwin.core.model.WorkingCondition;
import io.metertwin.core.dialect.TransportDialectCodec;
import io.metertwin.core.hsm.crypto.StsKeyDeriver;
import io.metertwin.core.hsm.crypto.StsPanUtil;
import io.metertwin.core.hsm.crypto.StsTokenCodec;
import io.metertwin.core.hsm.model.StsDecodedToken;
import io.metertwin.core.hsm.service.VirtualHsmService;
import io.metertwin.core.storage.MeterTwinStateRepository;
import gurux.dlms.GXBitString;
import gurux.dlms.GXDateTime;
import gurux.dlms.GXUInt16;
import gurux.dlms.GXUInt32;
import gurux.dlms.GXUInt8;
import gurux.dlms.enums.DataType;
import gurux.dlms.enums.ErrorCode;
import gurux.dlms.enums.ObjectType;
import gurux.dlms.enums.Unit;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicLong;

@Slf4j
@Service
public class MeterSimulationService {

    private static final int MAX_RECENT_READS = 30;
    private static final int MAX_EVENTS_PER_METER = 80;
    private static final DateTimeFormatter SHORT_TIME = DateTimeFormatter.ofPattern("HH:mm:ss")
            .withZone(ZoneId.systemDefault());
    private final AtomicLong eventSeq = new AtomicLong(System.currentTimeMillis());

    public record SimResolution(
            boolean handled,
            boolean dropFrame,
            long delayMs,
            ErrorCode errorCode,
            Object typedValue,
            DataType gxDataType,
            int scaler,
            Unit unit,
            Date captureTime,
            String displayName,
            String displayValue,
            boolean autoMocked
    ) {
        public static SimResolution notHandled() {
            return new SimResolution(false, false, 0, null, null, DataType.NONE, 0, Unit.NONE, null, null, null, false);
        }

        public static SimResolution drop(String name, String reason) {
            return new SimResolution(true, true, 0, null, null, DataType.NONE, 0, Unit.NONE, null, name, reason, false);
        }

        public static SimResolution error(ErrorCode code, String name, String reason) {
            return new SimResolution(true, false, 0, code, null, DataType.NONE, 0, Unit.NONE, null, name, reason, false);
        }
    }

    private final ObisCatalogService catalogService;
    private final MeterPhysicsEngine physicsEngine;
    private final MeterTwinStateRepository storageService;

    @Autowired(required = false)
    private VirtualHsmService virtualHsmService;

    public interface AutoAlarmPushCallback {
        boolean onAutoAlarm(String logicalAddr, String logbookObis, int eventCode, long alarmDesc1, String summary);
    }

    private volatile AutoAlarmPushCallback autoAlarmPushCallback;

    public void setVirtualHsmService(VirtualHsmService virtualHsmService) {
        this.virtualHsmService = virtualHsmService;
    }

    public void setAutoAlarmPushCallback(AutoAlarmPushCallback callback) {
        this.autoAlarmPushCallback = callback;
    }

    public record StsTokenApplyResult(
            boolean accepted,
            int cosemStatusCode,
            String statusName,
            String tokenType,
            String message,
            StsDecodedToken decoded
    ) {
    }

    private final Map<String, MeterSimState> states = new ConcurrentHashMap<>();
    private final Map<String, Deque<MeterSimSnapshot.ObisReadRecord>> recentReadsMap = new ConcurrentHashMap<>();

    @Autowired
    public MeterSimulationService(ObisCatalogService catalogService,
                                  MeterPhysicsEngine physicsEngine,
                                  MeterTwinStateRepository storageService) {
        this.catalogService = catalogService;
        this.physicsEngine = physicsEngine;
        this.storageService = storageService;
    }

    /** Lightweight standalone constructor for unit tests without Spring context. */
    public static MeterSimulationService standalone() {
        return new MeterSimulationService(new ObisCatalogService(), new MeterPhysicsEngine(), null);
    }

    @PostConstruct
    public void init() {
        if (storageService != null) {
            Map<String, MeterSimState> loaded = storageService.loadSimStates();
            if (loaded != null) {
                loaded.forEach((addr, st) -> {
                    if (addr != null && st != null) {
                        states.put(addr, st);
                    }
                });
            }
        }
    }

    public MeterSimState getOrCreateState(String logicalAddr) {
        return states.computeIfAbsent(logicalAddr, k -> {
            MeterSimState st = MeterSimState.builder().build();
            ensureSeedEvents(st);
            return st;
        });
    }

    public ObisCatalogService getCatalogService() {
        return catalogService;
    }

    public MeterSimSnapshot getSnapshot(String logicalAddr, VirtualMeterRuntime runtime) {
        MeterSimState st = getOrCreateState(logicalAddr);
        ensureSeedEvents(st);
        MeterSimSnapshot snap = physicsEngine.compute(logicalAddr, st, runtime, VirtualClockService.currentNow(), getRecentReads(logicalAddr));
        if (runtime != null) {
            evaluateBusinessLinkage(logicalAddr, st, runtime, snap);
            snap.setPrepay(st.getPrepay() != null ? st.getPrepay().copy() : new PrepayState());
        }
        snap.setTemplateStatuses(buildTemplateStatuses(st));
        return snap;
    }

    public List<MeterSimSnapshot.ObisReadRecord> getRecentReads(String logicalAddr) {
        Deque<MeterSimSnapshot.ObisReadRecord> q = recentReadsMap.get(logicalAddr);
        return q == null ? List.of() : new ArrayList<>(q);
    }

    public synchronized MeterSimState setPersona(String logicalAddr, MeterPersona persona) {
        MeterSimState st = getOrCreateState(logicalAddr);
        st.setPersona(persona != null ? persona : MeterPersona.RESIDENTIAL);
        st.setEnergyOffsetKwh(0.0);
        st.setReverseEnergyOffsetKwh(0.0);
        if (st.getOverrides() != null) {
            st.getOverrides().remove("1.0.1.8.0.255");
            st.getOverrides().remove("1.0.2.8.0.255");
        }
        persist();
        return st;
    }

    public synchronized MeterSimState setCondition(String logicalAddr, WorkingCondition condition, VirtualMeterRuntime runtime) {
        MeterSimState st = getOrCreateState(logicalAddr);
        WorkingCondition target = condition != null ? condition : WorkingCondition.NORMAL;
        st.setCondition(target);
        if (target == WorkingCondition.PAUSED) {
            long offset = runtime != null ? runtime.getTimeOffsetSeconds() : 0L;
            st.setPausedAnchorEpochSec(VirtualClockService.currentNow().getEpochSecond() + offset);
        } else {
            st.setPausedAnchorEpochSec(null);
        }
        if (target != WorkingCondition.REVERSE) {
            st.setReverseStepCount(0);
        }
        if (runtime != null) {
            runtime.setSimulateTimeout(target == WorkingCondition.TIMEOUT);
        }
        autoLogConditionEvent(logicalAddr, target);
        persist();
        return st;
    }

    public synchronized MeterSimState setStringAsVisible(String logicalAddr, boolean stringAsVisible) {
        MeterSimState st = getOrCreateState(logicalAddr);
        st.setStringAsVisible(stringAsVisible);
        persist();
        return st;
    }

    public synchronized MeterSimState setRequireTemplateConfig(String logicalAddr, boolean requireTemplateConfig) {
        MeterSimState st = getOrCreateState(logicalAddr);
        st.setRequireTemplateConfig(requireTemplateConfig);
        persist();
        return st;
    }

    public synchronized MeterSimState setIcFaultMode(String logicalAddr, String mode) {
        MeterSimState st = getOrCreateState(logicalAddr);
        String norm = (mode == null || mode.isBlank()) ? "NORMAL" : mode.trim().toUpperCase();
        st.setIcFaultMode(norm);
        persist();
        return st;
    }

    // ==================== MODULE 1: IMAGE TRANSFER (CLASS 18) ====================

    public ImageTransferState getImageTransferState(String logicalAddr) {
        MeterSimState st = getOrCreateState(logicalAddr);
        if (st.getImageTransfer() == null) st.setImageTransfer(new ImageTransferState());
        return st.getImageTransfer();
    }

    public synchronized ImageTransferState configureImageTransfer(
            String logicalAddr, Boolean enabled, Integer blockSize,
            String missingBlocksCsv, Boolean simulateVerifyFail, Boolean simulateActivateFail) {
        ImageTransferState fw = getImageTransferState(logicalAddr);
        if (enabled != null) fw.setEnabled(enabled);
        if (blockSize != null && blockSize >= 32 && blockSize <= 4096) fw.setBlockSize(blockSize);
        if (missingBlocksCsv != null) {
            java.util.Set<Integer> parsed = new java.util.LinkedHashSet<>();
            for (String part : missingBlocksCsv.split("[,\\s;]+")) {
                if (part.isBlank()) continue;
                try {
                    int n = Integer.parseInt(part.trim());
                    if (n >= 0) parsed.add(n);
                } catch (NumberFormatException ignored) {
                }
            }
            fw.setSimulatedMissingBlocks(parsed);
            fw.setDroppedOnceBlocks(new java.util.LinkedHashSet<>());
        }
        if (simulateVerifyFail != null) fw.setSimulateVerifyFail(simulateVerifyFail);
        if (simulateActivateFail != null) fw.setSimulateActivateFail(simulateActivateFail);
        fw.setUpdatedAtMs(System.currentTimeMillis());
        persist();
        return fw;
    }

    public synchronized ImageTransferState resetImageTransfer(String logicalAddr) {
        ImageTransferState fw = getImageTransferState(logicalAddr);
        fw.setStatus(0);
        fw.setImageIdentifier("");
        fw.setImageSize(0L);
        fw.setTotalBlocks(0);
        fw.setReceivedBlocks(new java.util.LinkedHashSet<>());
        fw.setDroppedOnceBlocks(new java.util.LinkedHashSet<>());
        fw.setUpdatedAtMs(System.currentTimeMillis());
        persist();
        return fw;
    }

    public synchronized void initiateImageTransfer(String logicalAddr, String imageId, long imageSize) {
        ImageTransferState fw = getImageTransferState(logicalAddr);
        int blkSize = Math.max(32, fw.getBlockSize());
        int total = imageSize <= 0 ? 1 : (int) ((imageSize + blkSize - 1) / blkSize);
        fw.setImageIdentifier(imageId != null ? imageId : "FW-UNKNOWN");
        fw.setImageSize(Math.max(0L, imageSize));
        fw.setTotalBlocks(total);
        fw.setReceivedBlocks(new java.util.LinkedHashSet<>());
        fw.setDroppedOnceBlocks(new java.util.LinkedHashSet<>());
        fw.setStatus(1); // IMAGE_TRANSFER_INITIATED
        fw.setUpdatedAtMs(System.currentTimeMillis());
        persist();
    }

    /** Returns true if block was recorded; false if intentionally dropped once for resume testing. */
    public synchronized boolean receiveImageBlock(String logicalAddr, int blockNum) {
        ImageTransferState fw = getImageTransferState(logicalAddr);
        if (fw.getStatus() == 0) fw.setStatus(1);
        if (blockNum >= fw.getTotalBlocks()) {
            fw.setTotalBlocks(blockNum + 1);
        }
        if (fw.getSimulatedMissingBlocks() != null && fw.getSimulatedMissingBlocks().contains(blockNum)) {
            if (fw.getDroppedOnceBlocks() == null) fw.setDroppedOnceBlocks(new java.util.LinkedHashSet<>());
            if (!fw.getDroppedOnceBlocks().contains(blockNum)) {
                fw.getDroppedOnceBlocks().add(blockNum);
                fw.setUpdatedAtMs(System.currentTimeMillis());
                persist();
                return false;
            }
        }
        if (fw.getReceivedBlocks() == null) fw.setReceivedBlocks(new java.util.LinkedHashSet<>());
        fw.getReceivedBlocks().add(blockNum);
        fw.setUpdatedAtMs(System.currentTimeMillis());
        persist();
        return true;
    }

    public synchronized boolean verifyImageTransfer(String logicalAddr) {
        ImageTransferState fw = getImageTransferState(logicalAddr);
        if (fw.isSimulateVerifyFail() || !fw.allBlocksTransferred()) {
            fw.setStatus(4); // IMAGE_VERIFICATION_FAILED
            fw.setUpdatedAtMs(System.currentTimeMillis());
            persist();
            return false;
        }
        fw.setStatus(3); // IMAGE_VERIFICATION_SUCCESSFUL
        fw.setUpdatedAtMs(System.currentTimeMillis());
        persist();
        return true;
    }

    public synchronized boolean activateImageTransfer(String logicalAddr) {
        ImageTransferState fw = getImageTransferState(logicalAddr);
        if (fw.isSimulateActivateFail()) {
            fw.setStatus(7); // IMAGE_ACTIVATION_FAILED
            fw.setUpdatedAtMs(System.currentTimeMillis());
            persist();
            return false;
        }
        fw.setStatus(6); // IMAGE_ACTIVATION_SUCCESSFUL
        if (fw.getImageIdentifier() != null && !fw.getImageIdentifier().isBlank()) {
            fw.setActiveFirmwareVersion(fw.getImageIdentifier());
        }
        fw.setUpdatedAtMs(System.currentTimeMillis());
        appendEvent(logicalAddr, ProfileDataService.OBIS_LOG_STD, 10,
                "固件升级激活成功 (" + fw.getActiveFirmwareVersion() + ")", "AUTO_FW", 0L, false, null, Instant.now());
        persist();
        return true;
    }

    // ==================== MODULE 4: PREPAYMENT & LIMITER LINKAGE ====================

    public boolean isPrepayOrLimiterActive(String logicalAddr) {
        MeterSimState st = states.get(logicalAddr);
        if (st == null || st.getPrepay() == null) {
            return false;
        }
        return st.getPrepay().isPrepayEnabled() || st.getPrepay().isLimiterAutoTrip();
    }

    public PrepayState getPrepayState(String logicalAddr) {
        MeterSimState st = getOrCreateState(logicalAddr);
        if (st.getPrepay() == null) st.setPrepay(new PrepayState());
        return st.getPrepay();
    }

    public synchronized void syncRelayTransition(String logicalAddr, VirtualMeterRuntime runtime, boolean targetClosed) {
        MeterSimState st = getOrCreateState(logicalAddr);
        long nowSec = VirtualClockService.currentNow().getEpochSecond() + (runtime != null ? runtime.getTimeOffsetSeconds() : 0L);
        if (!targetClosed) {
            if (st.getRelayOpenAnchorEpochSec() == null) {
                st.setRelayOpenAnchorEpochSec(nowSec);
                persist();
            }
            if (runtime != null) {
                runtime.setRelayClosed(false);
                runtime.setControlState(0);
            }
        } else {
            if (st.getRelayOpenAnchorEpochSec() != null) {
                long openDelta = Math.max(0L, nowSec - st.getRelayOpenAnchorEpochSec());
                st.setAccumulatedRelayOpenSec(Math.max(0L, st.getAccumulatedRelayOpenSec()) + openDelta);
                st.setRelayOpenAnchorEpochSec(null);
                persist();
            }
            if (runtime != null) {
                runtime.setRelayClosed(true);
                runtime.setControlState(1);
            }
        }
    }

    public synchronized PrepayState configurePrepayAndLimiter(
            String logicalAddr, Boolean prepayEnabled, Double balanceCurrency, Double tariffPerKwh,
            Double lowBalanceThreshold, Boolean autoDisconnectOnZero,
            Boolean limiterAutoTrip, Double limiterThresholdKw) {
        PrepayState p = getPrepayState(logicalAddr);
        if (prepayEnabled != null) p.setPrepayEnabled(prepayEnabled);
        if (balanceCurrency != null) {
            p.setBalanceCurrency(Math.round(balanceCurrency * 100.0) / 100.0);
            if (p.getBalanceCurrency() > p.getLowBalanceThreshold()) {
                p.setLowBalanceAlertLatched(false);
            }
        }
        if (tariffPerKwh != null && tariffPerKwh > 0) p.setTariffPerKwh(tariffPerKwh);
        if (lowBalanceThreshold != null && lowBalanceThreshold >= 0) p.setLowBalanceThreshold(lowBalanceThreshold);
        if (autoDisconnectOnZero != null) p.setAutoDisconnectOnZero(autoDisconnectOnZero);
        if (limiterAutoTrip != null) {
            p.setLimiterAutoTrip(limiterAutoTrip);
            if (!limiterAutoTrip) p.setLimiterTripped(false);
        }
        if (limiterThresholdKw != null && limiterThresholdKw > 0) p.setLimiterThresholdKw(limiterThresholdKw);
        persist();
        return p;
    }

    public synchronized PrepayState configureStsCryptoProfile(
            String logicalAddr, String stsVerifyMode, String drn, String sgc,
            Integer tariffIndex, Integer keyRevision, Integer keyType, Integer baseDateYear, Boolean tamperLatched) {
        PrepayState p = getPrepayState(logicalAddr);
        if (stsVerifyMode != null && !stsVerifyMode.isBlank()) p.setStsVerifyMode(stsVerifyMode.trim().toUpperCase(Locale.ROOT));
        if (drn != null) p.setDrn(drn.trim());
        boolean keyParamChanged = false;
        if (sgc != null && !sgc.isBlank()) {
            String d = StsPanUtil.extractDigits(sgc);
            if (d.length() == 6) {
                p.setSgc(d);
                keyParamChanged = true;
            }
        }
        if (tariffIndex != null && tariffIndex >= 1 && tariffIndex <= 99) {
            p.setTariffIndex(tariffIndex);
            keyParamChanged = true;
        }
        if (keyRevision != null && keyRevision >= 1 && keyRevision <= 9) {
            p.setKeyRevision(keyRevision);
            keyParamChanged = true;
        }
        if (keyType != null && keyType >= 0 && keyType <= 3) {
            p.setKeyType(keyType);
            keyParamChanged = true;
        }
        if (keyParamChanged) {
            // Clear custom KCT override so new SGC/TI/KRN/KT derives cleanly from KMF
            p.setCustomDecoderKeyHex("");
            clearPendingKct(p);
        }
        if (baseDateYear != null && (baseDateYear == 1993 || baseDateYear == 2014)) {
            p.setBaseDateYear(baseDateYear);
        }
        if (tamperLatched != null) {
            p.setTamperLatched(tamperLatched);
        }
        persist();
        return p;
    }

    public synchronized PrepayState resetStsCryptoProfile(String logicalAddr, String mode) {
        PrepayState p = getPrepayState(logicalAddr);
        String m = mode == null ? "DEFAULT_DUTK" : mode.trim().toUpperCase(Locale.ROOT);
        if ("FACTORY_DDTK".equals(m)) {
            p.setKeyType(1);
            p.setKeyRevision(1);
            p.setTariffIndex(1);
        } else if (!"CLEAR_TID_ONLY".equals(m)) {
            p.setSgc("999999");
            p.setKeyType(2);
            p.setKeyRevision(1);
            p.setTariffIndex(1);
        }
        if (!"CLEAR_TID_ONLY".equals(m)) {
            p.setCustomDecoderKeyHex("");
        }
        p.setMinAcceptedTid(0L);
        p.setRecentAcceptedTids(new ArrayList<>());
        clearPendingKct(p);
        p.setLastTokenStatusCode(0);
        p.setLastTokenStatusDesc("RESET_" + m);
        persist();
        return p;
    }

    public synchronized String applyStsToken(String logicalAddr, String rawToken, Double creditAmountOpt, VirtualMeterRuntime runtime) {
        StsTokenApplyResult res = applyStsTokenDetailed(logicalAddr, rawToken, creditAmountOpt, "REMOTE", runtime);
        if (!res.accepted()) {
            throw new IllegalArgumentException(res.message());
        }
        return res.message();
    }

    public synchronized StsTokenApplyResult applyStsTokenDetailed(
            String logicalAddr,
            String rawToken,
            Double creditAmountOpt,
            String deliveryMethod,
            VirtualMeterRuntime runtime) {
        MeterSimState st = getOrCreateState(logicalAddr);
        PrepayState p = getPrepayState(logicalAddr);
        String digits = rawToken == null ? "" : rawToken.replaceAll("[^0-9]", "");
        if (digits.length() < 8) {
            p.setLastTokenStatusCode(4); // TOKEN_FORMAT_FAILURE
            p.setLastTokenStatusDesc("FORMAT_ERR: 少于8位数字");
            persist();
            return new StsTokenApplyResult(false, 4, "TOKEN_FORMAT_FAILURE", "INVALID",
                    "STS Token 格式无效（至少 8 位数字，标准为 20 位）", null);
        }

        String verifyMode = p.getStsVerifyMode() != null ? p.getStsVerifyMode() : "STRICT_OR_DEMO";
        boolean useDemoPath = "DEMO_ONLY".equals(verifyMode)
                || ("STRICT_OR_DEMO".equals(verifyMode) && (digits.length() != 20 || (creditAmountOpt != null && creditAmountOpt > 0)));

        long nowEpochMs = VirtualClockService.currentNow().toEpochMilli();
        Instant nowInst = VirtualClockService.currentNow();

        if (useDemoPath) {
            double credit;
            if (creditAmountOpt != null && creditAmountOpt > 0) {
                credit = creditAmountOpt;
            } else {
                int tail = Integer.parseInt(digits.substring(digits.length() - 4));
                credit = Math.round((20.0 + (tail % 200)) * 100.0) / 100.0;
            }
            p.setPrepayEnabled(true);
            p.setBalanceCurrency(Math.round((p.getBalanceCurrency() + credit) * 100.0) / 100.0);
            if (p.getBalanceCurrency() > p.getLowBalanceThreshold()) {
                p.setLowBalanceAlertLatched(false);
            }
            p.setLastToken(digits);
            p.setTokenCount(p.getTokenCount() + 1);
            p.setLastTokenStatusCode(3); // TOKEN_EXECUTION_OK
            p.setLastTokenStatusDesc("DEMO_CREDIT_OK (+" + credit + ")");
            p.setLastTokenTimeEpochMs(nowEpochMs);
            appendEvent(logicalAddr, ProfileDataService.OBIS_LOG_STD, 71,
                    String.format(Locale.ROOT, "STS Token 演示充值成功 (+%.2f, 余额 %.2f)", credit, p.getBalanceCurrency()),
                    "AUTO_PREPAY", 0L, false, null, nowInst);
            if (runtime != null && !runtime.isRelayClosed() && p.getBalanceCurrency() > 0 && !p.isLimiterTripped() && !p.isTamperLatched()) {
                syncRelayTransition(logicalAddr, runtime, true);
                appendEvent(logicalAddr, ProfileDataService.OBIS_LOG_RELAY, 63,
                        "预付费充值后自动合闸", "AUTO_PREPAY", 0L, false, null, nowInst);
            }
            persist();
            return new StsTokenApplyResult(true, 3, "TOKEN_EXECUTION_OK", "DEMO_CREDIT",
                    String.format(Locale.ROOT, "演示充值成功 +%.2f，当前余额 %.2f", credit, p.getBalanceCurrency()), null);
        }

        // Strict IEC 62055-41 20-digit STS Token decryption & verification
        if (digits.length() != 20) {
            p.setLastTokenStatusCode(4);
            p.setLastTokenStatusDesc("FORMAT_ERR: 标准 STS 模式要求 20 位数字");
            p.setLastTokenTimeEpochMs(nowEpochMs);
            persist();
            return new StsTokenApplyResult(false, 4, "TOKEN_FORMAT_FAILURE", "INVALID",
                    "标准 STS 验签模式要求完整的 20 位十进制 Token（当前 " + digits.length() + " 位）", null);
        }

        byte[] meterDk = resolveActiveMeterKey(logicalAddr, p);
        StsDecodedToken dec = StsTokenCodec.decodeToken(digits, meterDk, p.getBaseDateYear());
        p.setLastToken(digits);
        p.setLastTokenTimeEpochMs(nowEpochMs);

        if (!dec.isCrcValid()) {
            p.setLastTokenStatusCode(5); // AUTHENTICATION_FAILURE
            p.setLastTokenStatusDesc("AUTH_ERR: 密钥不匹配或 CRC-16 错误");
            appendEvent(logicalAddr, ProfileDataService.OBIS_LOG_STD, 78,
                    "STS Token 验签失败 (CRC/密钥不匹配): " + StsTokenCodec.formatToken20(digits),
                    "AUTO_PREPAY", 0L, false, null, nowInst);
            persist();
            return new StsTokenApplyResult(false, 5, "AUTHENTICATION_FAILURE", "AUTH_FAIL",
                    String.format(Locale.ROOT, "STS Token 验签失败：密钥不匹配或 CRC-16 错误 (电表当前 SGC=%s, TI=%02d, KRN=%d, KT=%d)",
                            p.getSgc(), p.getTariffIndex(), p.getKeyRevision(), p.getKeyType()), dec);
        }

        // Expire stale half-completed KCT after 5 minutes
        if (p.getPendingKctExpiresAtMs() != null && nowEpochMs > p.getPendingKctExpiresAtMs()) {
            clearPendingKct(p);
        }

        // Handle Two-Step Key Change (KCT1 & KCT2, supports in-order and out-of-order pairing)
        if ("KEY_CHANGE_1".equals(dec.getTokenType())) {
            if (Integer.valueOf(2).equals(p.getPendingKctPart()) && p.getPendingKeyHalfHex() != null) {
                String newDkHex = dec.getKeyHalfHex() + p.getPendingKeyHalfHex();
                int newTi = p.getPendingNewTi() != null ? p.getPendingNewTi() : p.getTariffIndex();
                return commitKeyChange(logicalAddr, p, dec, newDkHex, dec.getNewKrn(), dec.getNewKt(), newTi,
                        Boolean.TRUE.equals(dec.getRolloverTid()), nowInst);
            }
            p.setPendingKctPart(1);
            p.setPendingKeyHalfHex(dec.getKeyHalfHex());
            p.setPendingNewKrn(dec.getNewKrn());
            p.setPendingNewKt(dec.getNewKt());
            p.setPendingRolloverTid(dec.getRolloverTid());
            p.setPendingKctExpiresAtMs(nowEpochMs + 300_000L);
            p.setTokenCount(p.getTokenCount() + 1);
            p.setLastTokenStatusCode(3);
            p.setLastTokenStatusDesc("KCT1_OK_WAIT_KCT2");
            persist();
            return new StsTokenApplyResult(true, 3, "TOKEN_EXECUTION_OK", "KEY_CHANGE_1",
                    "KCT1 验签成功（高32位新密钥已暂存），请继续下发 KCT2 完成密钥重置", dec);
        }

        if ("KEY_CHANGE_2".equals(dec.getTokenType())) {
            if (Integer.valueOf(1).equals(p.getPendingKctPart()) && p.getPendingKeyHalfHex() != null) {
                String newDkHex = p.getPendingKeyHalfHex() + dec.getKeyHalfHex();
                int newKrn = p.getPendingNewKrn() != null ? p.getPendingNewKrn() : p.getKeyRevision();
                int newKt = p.getPendingNewKt() != null ? p.getPendingNewKt() : p.getKeyType();
                boolean ro = Boolean.TRUE.equals(p.getPendingRolloverTid());
                return commitKeyChange(logicalAddr, p, dec, newDkHex, newKrn, newKt, dec.getNewTi(), ro, nowInst);
            }
            p.setPendingKctPart(2);
            p.setPendingKeyHalfHex(dec.getKeyHalfHex());
            p.setPendingNewTi(dec.getNewTi());
            p.setPendingKctExpiresAtMs(nowEpochMs + 300_000L);
            p.setTokenCount(p.getTokenCount() + 1);
            p.setLastTokenStatusCode(3);
            p.setLastTokenStatusDesc("KCT2_OK_WAIT_KCT1");
            persist();
            return new StsTokenApplyResult(true, 3, "TOKEN_EXECUTION_OK", "KEY_CHANGE_2",
                    "KCT2 验签成功（低32位新密钥已暂存），请继续下发 KCT1 完成密钥重置", dec);
        }

        // TID Anti-Replay verification for TID-bearing tokens
        long tid = dec.getTid();
        if (tid > 0) {
            if (p.getRecentAcceptedTids() == null) {
                p.setRecentAcceptedTids(new ArrayList<>());
            }
            if (p.getRecentAcceptedTids().contains(tid)) {
                p.setLastTokenStatusCode(6); // VALIDATION_RESULT_FAILURE
                p.setLastTokenStatusDesc("DUPLICATE_TID (" + tid + ")");
                appendEvent(logicalAddr, ProfileDataService.OBIS_LOG_STD, 79,
                        "STS Token 重放拦截 (重复 TID=" + tid + ")", "AUTO_PREPAY", 0L, false, null, nowInst);
                persist();
                return new StsTokenApplyResult(false, 6, "VALIDATION_RESULT_FAILURE", dec.getTokenType(),
                        "STS Token 防重放拦截：该 Token (TID=" + tid + ") 已使用过，禁止重复消费", dec);
            }
            if (tid < p.getMinAcceptedTid()) {
                p.setLastTokenStatusCode(6);
                p.setLastTokenStatusDesc("EXPIRED_TID (" + tid + " < " + p.getMinAcceptedTid() + ")");
                persist();
                return new StsTokenApplyResult(false, 6, "VALIDATION_RESULT_FAILURE", dec.getTokenType(),
                        "STS Token 防重放拦截：历史过期 Token (TID=" + tid + " < 水位 " + p.getMinAcceptedTid() + ")", dec);
            }
            recordAcceptedTid(p, tid);
        }

        p.setTokenCount(p.getTokenCount() + 1);
        p.setLastTokenStatusCode(3); // TOKEN_EXECUTION_OK

        switch (dec.getTokenType()) {
            case "CREDIT" -> {
                double units = dec.getTransferUnits();
                double creditCurrency = (dec.getSubClass() == 3)
                        ? units
                        : Math.round(units * Math.max(0.01, p.getTariffPerKwh()) * 100.0) / 100.0;
                p.setPrepayEnabled(true);
                p.setBalanceCurrency(Math.round((p.getBalanceCurrency() + creditCurrency) * 100.0) / 100.0);
                if (p.getBalanceCurrency() > p.getLowBalanceThreshold()) {
                    p.setLowBalanceAlertLatched(false);
                }
                p.setLastTokenStatusDesc(String.format(Locale.ROOT, "CREDIT_OK (+%.1fkWh / +%.2f)", units, creditCurrency));
                appendEvent(logicalAddr, ProfileDataService.OBIS_LOG_STD, 71,
                        String.format(Locale.ROOT, "STS Token 充值验签通过 (+%.1f 度 / +%.2f 元, 余额 %.2f, TID=%d)",
                                units, creditCurrency, p.getBalanceCurrency(), tid),
                        "AUTO_PREPAY", 0L, false, null, nowInst);
                String relayNote = "";
                if (runtime != null && !runtime.isRelayClosed() && p.getBalanceCurrency() > 0 && !p.isLimiterTripped()) {
                    if (p.isTamperLatched()) {
                        relayNote = "（注意：电表处于窃电锁存态，需下发 Clear Tamper Token 解锁合闸）";
                    } else {
                        syncRelayTransition(logicalAddr, runtime, true);
                        appendEvent(logicalAddr, ProfileDataService.OBIS_LOG_RELAY, 63,
                                "预付费充值后自动合闸", "AUTO_PREPAY", 0L, false, null, nowInst);
                        relayNote = "，已自动合闸复电";
                    }
                }
                persist();
                return new StsTokenApplyResult(true, 3, "TOKEN_EXECUTION_OK", "CREDIT",
                        String.format(Locale.ROOT, "STS 充值成功 +%.1f 度 (+%.2f 元)，当前余额 %.2f%s",
                                units, creditCurrency, p.getBalanceCurrency(), relayNote), dec);
            }
            case "CLEAR_CREDIT" -> {
                double prev = p.getBalanceCurrency();
                p.setPrepayEnabled(true);
                p.setBalanceCurrency(0.0);
                p.setLastTokenStatusDesc("CLEAR_CREDIT_OK");
                appendEvent(logicalAddr, ProfileDataService.OBIS_LOG_STD, 73,
                        String.format(Locale.ROOT, "STS 余额清零重置 Token 执行 (原余额 %.2f -> 0.00, TID=%d)", prev, tid),
                        "AUTO_PREPAY", 0L, false, null, nowInst);
                if (p.isAutoDisconnectOnZero() && runtime != null && runtime.isRelayClosed()) {
                    syncRelayTransition(logicalAddr, runtime, false);
                    emitAutoAlarmAndEvent(logicalAddr, ProfileDataService.OBIS_LOG_RELAY, 72, 0x00000800L,
                            "STS 清零重置后余额归零自动拉闸", nowInst);
                }
                persist();
                return new StsTokenApplyResult(true, 3, "TOKEN_EXECUTION_OK", "CLEAR_CREDIT",
                        String.format(Locale.ROOT, "STS 清零重置成功（原余额 %.2f -> 0.00）%s",
                                prev, (runtime != null && !runtime.isRelayClosed()) ? "，继电器已断开" : ""), dec);
            }
            case "CLEAR_TAMPER" -> {
                p.setTamperLatched(false);
                st.setManualAlarmMask(st.getManualAlarmMask() & ~0x00000700L);
                if (st.getCondition() != WorkingCondition.NORMAL) {
                    st.setCondition(WorkingCondition.NORMAL);
                }
                p.setLastTokenStatusDesc("CLEAR_TAMPER_OK");
                appendEvent(logicalAddr, ProfileDataService.OBIS_LOG_STD, 74,
                        "STS 清窃电重置 Token 执行 -> 窃电锁存与告警位已清除 (TID=" + tid + ")",
                        "AUTO_PREPAY", 0L, false, null, nowInst);
                boolean reclosed = false;
                if (runtime != null && !runtime.isRelayClosed() && (!p.isPrepayEnabled() || p.getBalanceCurrency() > 0) && !p.isLimiterTripped()) {
                    syncRelayTransition(logicalAddr, runtime, true);
                    appendEvent(logicalAddr, ProfileDataService.OBIS_LOG_RELAY, 63,
                            "清窃电重置解锁后自动恢复合闸", "AUTO_PREPAY", 0L, false, null, nowInst);
                    reclosed = true;
                }
                persist();
                return new StsTokenApplyResult(true, 3, "TOKEN_EXECUTION_OK", "CLEAR_TAMPER",
                        "STS 清窃电重置成功：窃电锁存已解除" + (reclosed ? "，继电器已恢复合闸" : ""), dec);
            }
            case "SET_MAX_POWER" -> {
                double kw = Math.max(0.1, dec.getTransferUnits());
                p.setLimiterThresholdKw(kw);
                p.setLimiterAutoTrip(true);
                p.setLimiterTripped(false);
                p.setLastTokenStatusDesc(String.format(Locale.ROOT, "MAX_POWER_OK (%.2fkW)", kw));
                appendEvent(logicalAddr, ProfileDataService.OBIS_LOG_STD, 76,
                        String.format(Locale.ROOT, "STS 最大功率限流 Token 执行 -> 阈值更新为 %.2f kW (TID=%d)", kw, tid),
                        "AUTO_PREPAY", 0L, false, null, nowInst);
                persist();
                return new StsTokenApplyResult(true, 3, "TOKEN_EXECUTION_OK", "SET_MAX_POWER",
                        String.format(Locale.ROOT, "STS 限流设置成功：最大负荷阈值设为 %.2f kW", kw), dec);
            }
            case "METER_TEST" -> {
                p.setLastTokenStatusDesc("METER_TEST_OK");
                appendEvent(logicalAddr, ProfileDataService.OBIS_LOG_STD, 77,
                        "STS 电表自检测试 Token 执行通过", "AUTO_PREPAY", 0L, false, null, nowInst);
                persist();
                return new StsTokenApplyResult(true, 3, "TOKEN_EXECUTION_OK", "METER_TEST",
                        "STS 电表自检测试码执行成功", dec);
            }
            default -> {
                p.setLastTokenStatusCode(7); // TOKEN_EXECUTION_RESULT_FAILURE
                p.setLastTokenStatusDesc("UNSUPPORTED_SUBCLASS");
                persist();
                return new StsTokenApplyResult(false, 7, "TOKEN_EXECUTION_RESULT_FAILURE", dec.getTokenType(),
                        "不支持的 STS Token 子类型: " + dec.getTypeLabel(), dec);
            }
        }
    }

    private StsTokenApplyResult commitKeyChange(
            String logicalAddr, PrepayState p, StsDecodedToken lastDec,
            String newDkHex, int newKrn, int newKt, int newTi, boolean rolloverTid, Instant nowInst) {
        String drn = (p.getDrn() != null && !p.getDrn().isBlank())
                ? StsPanUtil.normalizeDrn(p.getDrn()) : StsPanUtil.normalizeDrn(logicalAddr);
        String oldSummary = String.format(Locale.ROOT, "SGC=%s/TI=%02d/KRN=%d/KT=%d",
                p.getSgc(), p.getTariffIndex(), p.getKeyRevision(), p.getKeyType());

        p.setCustomDecoderKeyHex(newDkHex.toUpperCase(Locale.ROOT));
        p.setKeyRevision(newKrn);
        p.setKeyType(newKt);
        p.setTariffIndex(newTi);
        if (virtualHsmService != null) {
            virtualHsmService.matchSgcForDecoderKey(drn, newTi, newKrn, newKt, newDkHex)
                    .ifPresent(matchedSgc -> {
                        p.setSgc(matchedSgc);
                        // Clear custom override since it matches KMF derived key cleanly
                        p.setCustomDecoderKeyHex("");
                    });
        }
        if (rolloverTid) {
            p.setMinAcceptedTid(0L);
            p.setRecentAcceptedTids(new ArrayList<>());
        }
        clearPendingKct(p);
        p.setTokenCount(p.getTokenCount() + 1);
        p.setLastTokenStatusCode(3);
        p.setLastTokenStatusDesc(String.format(Locale.ROOT, "KEY_CHANGE_OK (SGC=%s,TI=%02d,KRN=%d,KT=%d,RO=%s)",
                p.getSgc(), p.getTariffIndex(), p.getKeyRevision(), p.getKeyType(), rolloverTid));

        String newSummary = String.format(Locale.ROOT, "SGC=%s/TI=%02d/KRN=%d/KT=%d",
                p.getSgc(), p.getTariffIndex(), p.getKeyRevision(), p.getKeyType());
        appendEvent(logicalAddr, ProfileDataService.OBIS_LOG_STD, 75,
                "STS 密钥重置双码 (KCT1+KCT2) 执行成功: " + oldSummary + " -> " + newSummary
                        + (rolloverTid ? " [已清空历史 TID]" : ""),
                "AUTO_PREPAY", 0L, false, null, nowInst);
        persist();
        return new StsTokenApplyResult(true, 3, "TOKEN_EXECUTION_OK", "KEY_CHANGE_COMPLETE",
                "STS 密钥重置完成 (" + oldSummary + " -> " + newSummary + (rolloverTid ? "，TID 防重放记录已归零" : "") + ")", lastDec);
    }

    private byte[] resolveActiveMeterKey(String logicalAddr, PrepayState p) {
        if (virtualHsmService != null) {
            return virtualHsmService.resolveMeterDecoderKey(logicalAddr, p);
        }
        if (p.getCustomDecoderKeyHex() != null && p.getCustomDecoderKeyHex().length() == 16) {
            return StsKeyDeriver.parseHex8(p.getCustomDecoderKeyHex());
        }
        String drn = (p.getDrn() != null && !p.getDrn().isBlank()) ? p.getDrn() : logicalAddr;
        return StsKeyDeriver.deriveDecoderKey(drn, "600727", p.getSgc(), p.getTariffIndex(),
                p.getKeyRevision(), p.getKeyType(), "A73B92C4E516D807", StsKeyDeriver.DEFAULT_DDTK_HEX);
    }

    private static void clearPendingKct(PrepayState p) {
        p.setPendingKctPart(null);
        p.setPendingKeyHalfHex(null);
        p.setPendingNewKrn(null);
        p.setPendingNewKt(null);
        p.setPendingNewTi(null);
        p.setPendingRolloverTid(null);
        p.setPendingKctExpiresAtMs(null);
    }

    private static void recordAcceptedTid(PrepayState p, long tid) {
        List<Long> list = p.getRecentAcceptedTids();
        list.add(tid);
        if (list.size() > 50) {
            long minVal = Long.MAX_VALUE;
            int minIdx = 0;
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i) < minVal) {
                    minVal = list.get(i);
                    minIdx = i;
                }
            }
            list.remove(minIdx);
            p.setMinAcceptedTid(Math.max(p.getMinAcceptedTid(), minVal));
        }
    }

    /**
     * Background tick hook invoked every 2s by MeterManager so prepaid meters drain balance, trip on zero,
     * and actively push alarms to HES even when unattended.
     */
    public boolean tickPrepayAndLimiter(String logicalAddr, VirtualMeterRuntime runtime) {
        if (!isPrepayOrLimiterActive(logicalAddr) || runtime == null) {
            return false;
        }
        MeterSimState st = getOrCreateState(logicalAddr);
        double prevBal = st.getPrepay() != null ? st.getPrepay().getBalanceCurrency() : 0.0;
        boolean prevRelay = runtime.isRelayClosed();
        MeterSimSnapshot snap = physicsEngine.compute(logicalAddr, st, runtime, VirtualClockService.currentNow(), List.of());
        evaluateBusinessLinkage(logicalAddr, st, runtime, snap);
        double curBal = st.getPrepay() != null ? st.getPrepay().getBalanceCurrency() : 0.0;
        return prevRelay != runtime.isRelayClosed() || Math.abs(curBal - prevBal) >= 0.01;
    }

    private synchronized void evaluateBusinessLinkage(String logicalAddr, MeterSimState st,
                                                      VirtualMeterRuntime runtime, MeterSimSnapshot snap) {
        // Keep relay freeze anchor synchronized if relay state changed externally
        if (!runtime.isRelayClosed() && st.getRelayOpenAnchorEpochSec() == null) {
            long nowSec = VirtualClockService.currentNow().getEpochSecond() + runtime.getTimeOffsetSeconds();
            st.setRelayOpenAnchorEpochSec(nowSec);
        } else if (runtime.isRelayClosed() && st.getRelayOpenAnchorEpochSec() != null) {
            long nowSec = VirtualClockService.currentNow().getEpochSecond() + runtime.getTimeOffsetSeconds();
            st.setAccumulatedRelayOpenSec(Math.max(0L, st.getAccumulatedRelayOpenSec()) + Math.max(0L, nowSec - st.getRelayOpenAnchorEpochSec()));
            st.setRelayOpenAnchorEpochSec(null);
        }

        PrepayState p = st.getPrepay();
        if (p == null) return;
        boolean changed = false;
        Instant nowInst = VirtualClockService.currentNow();

        // 1. Limiter auto-trip on overload
        if (p.isLimiterAutoTrip() && p.getLimiterThresholdKw() > 0) {
            if (snap.getActivePowerTotal() > p.getLimiterThresholdKw() && runtime.isRelayClosed()) {
                syncRelayTransition(logicalAddr, runtime, false);
                p.setLimiterTripped(true);
                emitAutoAlarmAndEvent(logicalAddr, ProfileDataService.OBIS_LOG_RELAY, 64, 0x00000400L,
                        String.format(Locale.ROOT, "超负荷限流自动跳闸 (%.2fkW > %.2fkW)",
                                snap.getActivePowerTotal(), p.getLimiterThresholdKw()), nowInst);
                changed = true;
            } else if (p.isLimiterTripped() && snap.getActivePowerTotal() <= p.getLimiterThresholdKw() * 0.85) {
                p.setLimiterTripped(false);
                changed = true;
            }
        }

        // 2. Prepay balance deduction, low-balance warning push, and zero-balance auto-disconnect + push alarm
        if (p.isPrepayEnabled()) {
            double curKwh = snap.getImpActiveTotal();
            if (p.getLastDeductEnergyKwh() < 0) {
                p.setLastDeductEnergyKwh(curKwh);
            } else if (curKwh > p.getLastDeductEnergyKwh()) {
                double delta = curKwh - p.getLastDeductEnergyKwh();
                double cost = delta * Math.max(0.01, p.getTariffPerKwh());
                p.setBalanceCurrency(Math.round((p.getBalanceCurrency() - cost) * 100.0) / 100.0);
                p.setLastDeductEnergyKwh(curKwh);
                changed = true;
            }

            if (p.getLowBalanceThreshold() > 0
                    && p.getBalanceCurrency() > 0.0
                    && p.getBalanceCurrency() <= p.getLowBalanceThreshold()
                    && !p.isLowBalanceAlertLatched()) {
                p.setLowBalanceAlertLatched(true);
                emitAutoAlarmAndEvent(logicalAddr, ProfileDataService.OBIS_LOG_STD, 70, 0x00000400L,
                        String.format(Locale.ROOT, "预付费低余额预警 (当前 %.2f <= 阈值 %.2f)",
                                p.getBalanceCurrency(), p.getLowBalanceThreshold()), nowInst);
                changed = true;
            }

            if (p.isAutoDisconnectOnZero() && p.getBalanceCurrency() <= 0.0) {
                if (p.getBalanceCurrency() < 0.0) {
                    p.setBalanceCurrency(0.0);
                    changed = true;
                }
                if (runtime.isRelayClosed()) {
                    syncRelayTransition(logicalAddr, runtime, false);
                    emitAutoAlarmAndEvent(logicalAddr, ProfileDataService.OBIS_LOG_RELAY, 72, 0x00000800L,
                            "预付费余额耗尽自动拉闸断电", nowInst);
                    changed = true;
                }
            }
        }

        if (changed) {
            persist();
        }
    }

    private void emitAutoAlarmAndEvent(String logicalAddr, String logbookObis, int code, long alarmBit, String summary, Instant ts) {
        boolean pushed = false;
        AutoAlarmPushCallback cb = this.autoAlarmPushCallback;
        if (cb != null) {
            try {
                pushed = cb.onAutoAlarm(logicalAddr, logbookObis, code, alarmBit, summary);
            } catch (Exception e) {
                log.debug("Auto alarm push skipped for {}: {}", logicalAddr, e.getMessage());
            }
        }
        appendEvent(logicalAddr, logbookObis, code, summary, "AUTO_PREPAY", alarmBit, pushed,
                pushed ? "DATA_NOTIFICATION" : null, ts);
    }

    public synchronized MeterSimState setLpGap(String logicalAddr, boolean enabled, Integer startHour, Integer endHour) {
        MeterSimState st = getOrCreateState(logicalAddr);
        st.setLpGapEnabled(enabled);
        if (startHour != null && startHour >= 0 && startHour <= 23) st.setLpGapStartHour(startHour);
        if (endHour != null && endHour >= 1 && endHour <= 24) st.setLpGapEndHour(endHour);
        persist();
        return st;
    }

    public synchronized void setProfileCapturePeriod(String logicalAddr, String obis, long periodSec) {
        MeterSimState st = getOrCreateState(logicalAddr);
        if (st.getProfilePeriods() == null) st.setProfilePeriods(new LinkedHashMap<>());
        long clamped = Math.max(60L, periodSec);
        st.getProfilePeriods().put(obis, clamped);
        if (st.getConfiguredPeriodProfiles() == null) st.setConfiguredPeriodProfiles(new java.util.LinkedHashSet<>());
        st.getConfiguredPeriodProfiles().add(obis);
        String key = periodTemplateKey(obis);
        if (key != null) {
            putTemplateStatus(st, key, periodTemplateLabel(obis), obis, true, isPeriodRequired(obis), clamped + "s");
        }
        persist();
    }

    public synchronized void setProfileCaptureObjects(String logicalAddr, String obis, List<CaptureObjectDef> objects) {
        MeterSimState st = getOrCreateState(logicalAddr);
        if (st.getProfileCaptureObjects() == null) st.setProfileCaptureObjects(new LinkedHashMap<>());
        List<CaptureObjectDef> copy = new ArrayList<>();
        if (objects != null) {
            for (CaptureObjectDef d : objects) {
                if (d != null && d.getObis() != null && !d.getObis().isBlank()) {
                    copy.add(CaptureObjectDef.builder()
                            .classId(d.getClassId())
                            .obis(d.getObis())
                            .attrIndex(d.getAttrIndex())
                            .dataIndex(d.getDataIndex())
                            .build());
                }
            }
        }
        st.getProfileCaptureObjects().put(obis, copy);
        if (st.getConfiguredCaptureProfiles() == null) st.setConfiguredCaptureProfiles(new java.util.LinkedHashSet<>());
        st.getConfiguredCaptureProfiles().add(obis);
        String key = captureTemplateKey(obis);
        String detail = copy.size() + " 项";
        putTemplateStatus(st, key, captureTemplateLabel(obis), obis, true, isCaptureRequired(obis), detail);
        persist();
    }

    public synchronized void markTemplateConfigured(String logicalAddr, String key, String label, String obis, String detail) {
        MeterSimState st = getOrCreateState(logicalAddr);
        putTemplateStatus(st, key, label, obis, true, false, detail);
        persist();
    }

    public synchronized MeterSimState resetTemplateConfigs(String logicalAddr) {
        MeterSimState st = getOrCreateState(logicalAddr);
        if (st.getProfileCaptureObjects() != null) st.getProfileCaptureObjects().clear();
        if (st.getConfiguredCaptureProfiles() != null) st.getConfiguredCaptureProfiles().clear();
        if (st.getConfiguredPeriodProfiles() != null) st.getConfiguredPeriodProfiles().clear();
        if (st.getTemplateStatuses() != null) st.getTemplateStatuses().clear();
        persist();
        return st;
    }

    public synchronized MeterSimState markAllTemplatesReady(String logicalAddr) {
        MeterSimState st = getOrCreateState(logicalAddr);
        if (st.getConfiguredCaptureProfiles() == null) st.setConfiguredCaptureProfiles(new java.util.LinkedHashSet<>());
        if (st.getConfiguredPeriodProfiles() == null) st.setConfiguredPeriodProfiles(new java.util.LinkedHashSet<>());
        for (String obis : List.of(
                "1.0.99.1.0.255", "1.0.99.2.0.255", "0.0.98.2.0.255", "0.0.98.1.0.255",
                "0.0.99.98.0.255", "0.0.99.98.1.255", "0.0.99.98.2.255", "0.0.99.98.4.255",
                "0.0.21.0.1.255", "0.0.21.0.2.255")) {
            st.getConfiguredCaptureProfiles().add(obis);
        }
        st.getConfiguredPeriodProfiles().add("1.0.99.1.0.255");
        st.getConfiguredPeriodProfiles().add("1.0.99.2.0.255");
        putTemplateStatus(st, "lp1_capture", "负荷曲线 1 捕获对象", "1.0.99.1.0.255", true, true, "手动一键就绪");
        putTemplateStatus(st, "lp1_period", "负荷曲线 1 捕获周期", "1.0.99.1.0.255", true, true, "900s (就绪)");
        putTemplateStatus(st, "lp2_capture", "负荷曲线 2 捕获对象", "1.0.99.2.0.255", true, true, "手动一键就绪");
        putTemplateStatus(st, "lp2_period", "负荷曲线 2 捕获周期", "1.0.99.2.0.255", true, true, "1800s (就绪)");
        putTemplateStatus(st, "daily_capture", "日冻结捕获对象", "0.0.98.2.0.255", true, true, "手动一键就绪");
        putTemplateStatus(st, "monthly_capture", "月冻结捕获对象", "0.0.98.1.0.255", true, true, "手动一键就绪");
        putTemplateStatus(st, "logbook_capture", "事件日志捕获对象", "0.0.99.98.0.255", true, true, "手动一键就绪");
        putTemplateStatus(st, "tou_config", "TOU 分时费率", "0.0.13.0.0.255", true, false, "手动一键就绪");
        putTemplateStatus(st, "limiter_config", "负荷限流 (Limiter)", "0.0.17.0.0.255", true, false, "手动一键就绪");
        putTemplateStatus(st, "alarm_filter", "告警过滤器", "0.0.97.98.11.255", true, false, "手动一键就绪");
        putTemplateStatus(st, "display_config", "轮显配置 (Display)", "0.0.21.0.1.255", true, false, "手动一键就绪");
        persist();
        return st;
    }

    public List<CaptureObjectDef> getConfiguredCaptureObjects(String logicalAddr, String obis) {
        MeterSimState st = getOrCreateState(logicalAddr);
        if (st.getProfileCaptureObjects() == null) return null;
        return st.getProfileCaptureObjects().get(obis);
    }

    public boolean isCaptureConfigured(String logicalAddr, String obis) {
        MeterSimState st = getOrCreateState(logicalAddr);
        if (!st.isRequireTemplateConfig()) return true;
        return st.getConfiguredCaptureProfiles() != null && st.getConfiguredCaptureProfiles().contains(obis);
    }

    public boolean isPeriodRequired(String obis) {
        return "1.0.99.1.0.255".equals(obis) || "1.0.99.2.0.255".equals(obis);
    }

    private boolean isCaptureRequired(String obis) {
        return "1.0.99.1.0.255".equals(obis)
                || "1.0.99.2.0.255".equals(obis)
                || "0.0.98.2.0.255".equals(obis)
                || "0.0.98.1.0.255".equals(obis)
                || (obis != null && obis.startsWith("0.0.99.98."));
    }

    public boolean isProfileReadyForRead(String logicalAddr, String obis) {
        MeterSimState st = getOrCreateState(logicalAddr);
        if (!st.isRequireTemplateConfig()) return true;
        boolean hasCap = st.getConfiguredCaptureProfiles() != null && st.getConfiguredCaptureProfiles().contains(obis);
        if (!hasCap) return false;
        if (isPeriodRequired(obis)) {
            return st.getConfiguredPeriodProfiles() != null && st.getConfiguredPeriodProfiles().contains(obis);
        }
        return true;
    }

    public List<TemplateStatusEntry> buildTemplateStatuses(MeterSimState st) {
        Map<String, TemplateStatusEntry> saved = st.getTemplateStatuses() != null ? st.getTemplateStatuses() : Map.of();
        List<TemplateStatusEntry> list = new ArrayList<>();
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        addStatusRow(list, seen, saved, "lp1_capture", "负荷曲线 1 捕获对象", "1.0.99.1.0.255", true,
                st.getConfiguredCaptureProfiles() != null && st.getConfiguredCaptureProfiles().contains("1.0.99.1.0.255"));
        addStatusRow(list, seen, saved, "lp1_period", "负荷曲线 1 捕获周期", "1.0.99.1.0.255", true,
                st.getConfiguredPeriodProfiles() != null && st.getConfiguredPeriodProfiles().contains("1.0.99.1.0.255"));
        addStatusRow(list, seen, saved, "lp2_capture", "负荷曲线 2 捕获对象", "1.0.99.2.0.255", true,
                st.getConfiguredCaptureProfiles() != null && st.getConfiguredCaptureProfiles().contains("1.0.99.2.0.255"));
        addStatusRow(list, seen, saved, "lp2_period", "负荷曲线 2 捕获周期", "1.0.99.2.0.255", true,
                st.getConfiguredPeriodProfiles() != null && st.getConfiguredPeriodProfiles().contains("1.0.99.2.0.255"));
        addStatusRow(list, seen, saved, "daily_capture", "日冻结捕获对象", "0.0.98.2.0.255", true,
                st.getConfiguredCaptureProfiles() != null && st.getConfiguredCaptureProfiles().contains("0.0.98.2.0.255"));
        addStatusRow(list, seen, saved, "monthly_capture", "月冻结捕获对象", "0.0.98.1.0.255", true,
                st.getConfiguredCaptureProfiles() != null && st.getConfiguredCaptureProfiles().contains("0.0.98.1.0.255"));
        boolean anyLogCap = st.getConfiguredCaptureProfiles() != null && st.getConfiguredCaptureProfiles().stream()
                .anyMatch(o -> o != null && o.startsWith("0.0.99.98."));
        addStatusRow(list, seen, saved, "logbook_capture", "事件日志捕获对象", "0.0.99.98.0.255", true, anyLogCap);
        addStatusRow(list, seen, saved, "tou_config", "TOU 分时费率", "0.0.13.0.0.255", false, false);
        addStatusRow(list, seen, saved, "limiter_config", "负荷限流 (Limiter)", "0.0.17.0.0.255", false, false);
        addStatusRow(list, seen, saved, "alarm_filter", "告警过滤器", "0.0.97.98.11.255", false, false);
        boolean anyDisplay = st.getConfiguredCaptureProfiles() != null && (
                st.getConfiguredCaptureProfiles().contains("0.0.21.0.1.255")
                        || st.getConfiguredCaptureProfiles().contains("0.0.21.0.2.255"));
        addStatusRow(list, seen, saved, "display_config", "轮显配置 (Display)", "0.0.21.0.1.255", false, anyDisplay);
        for (Map.Entry<String, TemplateStatusEntry> e : saved.entrySet()) {
            if (!seen.contains(e.getKey()) && e.getValue() != null) {
                list.add(e.getValue());
            }
        }
        return list;
    }

    private void addStatusRow(List<TemplateStatusEntry> out, java.util.Set<String> seen,
                              Map<String, TemplateStatusEntry> saved,
                              String key, String label, String obis, boolean requiredInStrict, boolean fallbackConfigured) {
        seen.add(key);
        TemplateStatusEntry existing = saved.get(key);
        if (existing != null) {
            out.add(TemplateStatusEntry.builder()
                    .key(key)
                    .label(existing.getLabel() != null ? existing.getLabel() : label)
                    .obis(existing.getObis() != null ? existing.getObis() : obis)
                    .configured(existing.isConfigured() || fallbackConfigured)
                    .requiredInStrict(requiredInStrict)
                    .updatedAtMs(existing.getUpdatedAtMs())
                    .detail(existing.getDetail())
                    .build());
        } else {
            out.add(TemplateStatusEntry.builder()
                    .key(key)
                    .label(label)
                    .obis(obis)
                    .configured(fallbackConfigured)
                    .requiredInStrict(requiredInStrict)
                    .updatedAtMs(0L)
                    .detail(fallbackConfigured ? "已下发" : "未下发")
                    .build());
        }
    }

    private void putTemplateStatus(MeterSimState st, String key, String label, String obis,
                                   boolean configured, boolean requiredInStrict, String detail) {
        if (st.getTemplateStatuses() == null) st.setTemplateStatuses(new LinkedHashMap<>());
        st.getTemplateStatuses().put(key, TemplateStatusEntry.builder()
                .key(key)
                .label(label)
                .obis(obis)
                .configured(configured)
                .requiredInStrict(requiredInStrict)
                .updatedAtMs(System.currentTimeMillis())
                .detail(detail)
                .build());
    }

    private String captureTemplateKey(String obis) {
        if ("1.0.99.1.0.255".equals(obis)) return "lp1_capture";
        if ("1.0.99.2.0.255".equals(obis)) return "lp2_capture";
        if ("0.0.98.2.0.255".equals(obis)) return "daily_capture";
        if ("0.0.98.1.0.255".equals(obis)) return "monthly_capture";
        if (obis != null && obis.startsWith("0.0.99.98.")) return "logbook_capture";
        if ("0.0.21.0.1.255".equals(obis) || "0.0.21.0.2.255".equals(obis)) return "display_config";
        return "capture_" + obis;
    }

    private String captureTemplateLabel(String obis) {
        if ("1.0.99.1.0.255".equals(obis)) return "负荷曲线 1 捕获对象";
        if ("1.0.99.2.0.255".equals(obis)) return "负荷曲线 2 捕获对象";
        if ("0.0.98.2.0.255".equals(obis)) return "日冻结捕获对象";
        if ("0.0.98.1.0.255".equals(obis)) return "月冻结捕获对象";
        if (obis != null && obis.startsWith("0.0.99.98.")) return "事件日志捕获对象";
        if ("0.0.21.0.1.255".equals(obis) || "0.0.21.0.2.255".equals(obis)) return "轮显配置 (Display)";
        return "捕获对象 " + obis;
    }

    private String periodTemplateKey(String obis) {
        if ("1.0.99.1.0.255".equals(obis)) return "lp1_period";
        if ("1.0.99.2.0.255".equals(obis)) return "lp2_period";
        return null;
    }

    private String periodTemplateLabel(String obis) {
        if ("1.0.99.1.0.255".equals(obis)) return "负荷曲线 1 捕获周期";
        if ("1.0.99.2.0.255".equals(obis)) return "负荷曲线 2 捕获周期";
        return "捕获周期 " + obis;
    }

    public synchronized void recordWrite(String logicalAddr, ObjectType objectType, String obis, int attrIndex, Object rawValue) {
        MeterSimState st = getOrCreateState(logicalAddr);
        if (st.getWrittenValues() == null) st.setWrittenValues(new LinkedHashMap<>());
        String text = decodeWrittenValue(rawValue);
        String key = obis + "#" + attrIndex;
        st.getWrittenValues().put(key, text);
        ObisCatalogService.CatalogEntry cat = catalogService.findByObis(obis);
        String name = cat != null ? cat.name() : obis;
        recordRead(logicalAddr, obis, objectType, attrIndex, name, text + " [SET 写入]", true, false);
        persist();
    }

    private void autoLogConditionEvent(String logicalAddr, WorkingCondition cond) {
        if (cond == WorkingCondition.OVERVOLT) {
            appendEvent(logicalAddr, EventPreset.OVER_VOLTAGE_L1.getLogbookObis(), 79,
                    EventPreset.OVER_VOLTAGE_L1.getLabel(), "AUTO_COND", 0L, false, null, Instant.now());
        } else if (cond == WorkingCondition.UNDERVOLT) {
            appendEvent(logicalAddr, EventPreset.UNDER_VOLTAGE_L1.getLogbookObis(), 76,
                    EventPreset.UNDER_VOLTAGE_L1.getLabel(), "AUTO_COND", 0L, false, null, Instant.now());
        } else if (cond == WorkingCondition.LOSS_VOLTAGE) {
            appendEvent(logicalAddr, EventPreset.MISSING_VOLTAGE_L1.getLogbookObis(), 82,
                    EventPreset.MISSING_VOLTAGE_L1.getLabel(), "AUTO_COND", 0L, false, null, Instant.now());
        } else if (cond == WorkingCondition.IMBALANCE) {
            appendEvent(logicalAddr, "0.0.99.98.4.255", 90, "三相电流不平衡", "AUTO_COND", 0L, false, null, Instant.now());
        } else if (cond == WorkingCondition.REVERSE) {
            appendEvent(logicalAddr, EventPreset.CURRENT_REVERSAL.getLogbookObis(), 91,
                    EventPreset.CURRENT_REVERSAL.getLabel(), "AUTO_COND", 0L, false, null, Instant.now());
        }
    }

    private void ensureSeedEvents(MeterSimState st) {
        if (st.getEvents() == null) st.setEvents(new ArrayList<>());
        if (st.isEventsSeeded() || !st.getEvents().isEmpty()) {
            st.setEventsSeeded(true);
            return;
        }
        long now = System.currentTimeMillis();
        st.getEvents().add(EventLogEntry.builder()
                .id(eventSeq.incrementAndGet()).timestampMs(now - 3600_000L)
                .logbookObis("0.0.99.98.0.255").eventCode(2).name("电表复电 / 上电")
                .source("SEED").pushed(false).build());
        st.getEvents().add(EventLogEntry.builder()
                .id(eventSeq.incrementAndGet()).timestampMs(now - 1800_000L)
                .logbookObis("0.0.99.98.0.255").eventCode(5).name("时钟校时记录")
                .source("SEED").pushed(false).build());
        st.setEventsSeeded(true);
    }

    public synchronized EventLogEntry appendEvent(String logicalAddr, String logbookObis, int eventCode, String name,
                                                  String source, long alarmBit, boolean pushed, String pushFormat, Instant when) {
        MeterSimState st = getOrCreateState(logicalAddr);
        ensureSeedEvents(st);
        long ts = (when != null ? when : VirtualClockService.currentNow()).toEpochMilli();
        EventLogEntry entry = EventLogEntry.builder()
                .id(eventSeq.incrementAndGet())
                .timestampMs(ts)
                .logbookObis(logbookObis != null && !logbookObis.isBlank() ? logbookObis : "0.0.99.98.0.255")
                .eventCode(eventCode)
                .name(name != null && !name.isBlank() ? name : ("事件 #" + eventCode))
                .source(source != null ? source : "MANUAL")
                .pushed(pushed)
                .pushFormat(pushFormat)
                .build();
        st.getEvents().add(0, entry);
        while (st.getEvents().size() > MAX_EVENTS_PER_METER) {
            st.getEvents().remove(st.getEvents().size() - 1);
        }
        if (alarmBit != 0L) {
            st.setManualAlarmMask(st.getManualAlarmMask() | alarmBit);
        }
        persist();
        return entry;
    }

    public synchronized EventLogEntry triggerPresetEvent(String logicalAddr, VirtualMeterRuntime runtime, EventPreset preset,
                                                         Integer customCode, String customLogbook, String customName,
                                                         boolean linkCondition, boolean pushed, String pushFormat) {
        if (linkCondition && preset != null && preset.getLinkedCondition() != null) {
            setCondition(logicalAddr, preset.getLinkedCondition(), runtime);
        }
        if (preset != null && "FRAUD".equals(preset.getCategory())) {
            PrepayState prepay = getPrepayState(logicalAddr);
            if (prepay.isPrepayEnabled() || linkCondition) {
                prepay.setTamperLatched(true);
                if (linkCondition && runtime != null && runtime.isRelayClosed()) {
                    syncRelayTransition(logicalAddr, runtime, false);
                }
            }
        }
        String lb = customLogbook != null && !customLogbook.isBlank()
                ? customLogbook
                : (preset != null ? preset.getLogbookObis() : "0.0.99.98.0.255");
        int code = customCode != null ? customCode : (preset != null ? preset.getEventCode() : 1);
        String name = customName != null && !customName.isBlank()
                ? customName
                : (preset != null ? preset.getLabel() : ("事件 #" + code));
        long bit = preset != null ? preset.getAlarmBit() : 0L;
        return appendEvent(logicalAddr, lb, code, name, "MANUAL", bit, pushed, pushFormat, Instant.now());
    }

    public synchronized List<EventLogEntry> listEvents(String logicalAddr, String logbookObis) {
        MeterSimState st = getOrCreateState(logicalAddr);
        ensureSeedEvents(st);
        List<EventLogEntry> all = st.getEvents();
        if (logbookObis == null || logbookObis.isBlank()) {
            return all.stream().map(EventLogEntry::copy).toList();
        }
        return all.stream()
                .filter(e -> logbookObis.equals(e.getLogbookObis()))
                .map(EventLogEntry::copy)
                .toList();
    }

    public synchronized void clearEvents(String logicalAddr) {
        MeterSimState st = getOrCreateState(logicalAddr);
        st.setEvents(new ArrayList<>());
        st.setEventsSeeded(true);
        st.setManualAlarmMask(0L);
        persist();
    }

    public synchronized MeterSimState setBaseEnergy(String logicalAddr, double targetKwh, boolean lock, VirtualMeterRuntime runtime) {
        MeterSimState st = getOrCreateState(logicalAddr);
        double clamped = Math.max(0.0, targetKwh);
        if (lock) {
            CustomObisOverride existing = st.getOverrides().getOrDefault("1.0.1.8.0.255",
                    CustomObisOverride.builder().obis("1.0.1.8.0.255").name("正向有功总电能").classId(3).attrIndex(2).build());
            existing.setValue(String.format(Locale.ROOT, "%.2f", clamped));
            existing.setLockValue(true);
            st.getOverrides().put("1.0.1.8.0.255", existing);
        } else {
            double natural = physicsEngine.computeNaturalImpActiveTotal(logicalAddr, st, runtime, VirtualClockService.currentNow());
            st.setEnergyOffsetKwh(Math.round((clamped - natural) * 100.0) / 100.0);
            CustomObisOverride existing = st.getOverrides().get("1.0.1.8.0.255");
            if (existing != null) {
                existing.setLockValue(false);
                existing.setValue(null);
                if (existing.getFaultMode() == null || existing.getFaultMode() == ItemFaultMode.NONE) {
                    st.getOverrides().remove("1.0.1.8.0.255");
                }
            }
        }
        persist();
        return st;
    }

    public synchronized MeterSimState setAutoMockUnknown(String logicalAddr, boolean autoMock) {
        MeterSimState st = getOrCreateState(logicalAddr);
        st.setAutoMockUnknown(autoMock);
        persist();
        return st;
    }

    public synchronized MeterSimState upsertOverride(String logicalAddr, CustomObisOverride ov) {
        if (ov == null || ov.getObis() == null || ov.getObis().isBlank()) {
            throw new IllegalArgumentException("OBIS 不能为空");
        }
        String obis = ov.getObis().trim();
        ov.setObis(obis);
        if (ov.getAttrIndex() <= 0) ov.setAttrIndex(2);
        if (ov.getFaultMode() == null) ov.setFaultMode(ItemFaultMode.NONE);
        if (ov.getDelayMs() <= 0) ov.setDelayMs(2500L);

        MeterSimState st = getOrCreateState(logicalAddr);
        boolean noValue = !ov.isLockValue() || ov.getValue() == null || ov.getValue().isBlank();
        boolean noFault = ov.getFaultMode() == ItemFaultMode.NONE;
        if (noValue && noFault) {
            st.getOverrides().remove(obis);
        } else {
            if (ov.getName() == null || ov.getName().isBlank()) {
                ObisCatalogService.CatalogEntry cat = catalogService.findByObis(obis);
                ov.setName(cat != null ? cat.name() : obis);
            }
            st.getOverrides().put(obis, ov);
        }
        persist();
        return st;
    }

    public synchronized MeterSimState removeOverride(String logicalAddr, String obis) {
        MeterSimState st = getOrCreateState(logicalAddr);
        if (obis != null) {
            st.getOverrides().remove(obis.trim());
        }
        persist();
        return st;
    }

    public synchronized void shufflePersonas(List<String> logicalAddrs) {
        MeterPersona[] all = MeterPersona.values();
        for (int i = 0; i < logicalAddrs.size(); i++) {
            setPersona(logicalAddrs.get(i), all[i % all.length]);
        }
    }

    public synchronized void resetAllConditions(List<String> logicalAddrs) {
        for (String addr : logicalAddrs) {
            MeterSimState st = getOrCreateState(addr);
            st.setCondition(WorkingCondition.NORMAL);
            st.setPausedAnchorEpochSec(null);
            st.setReverseStepCount(0);
            st.getOverrides().values().forEach(ov -> ov.setFaultMode(ItemFaultMode.NONE));
            st.getOverrides().entrySet().removeIf(e -> !e.getValue().isLockValue());
        }
        persist();
    }

    /**
     * Checks whether VirtualDlmsServer.onFindObject should materialize a dynamic COSEM object for (objectType, ln).
     */
    public boolean shouldAcceptDynamicObject(String logicalAddr, ObjectType objectType, String ln) {
        if (ln == null || ln.isBlank() || objectType == null || objectType == ObjectType.NONE) {
            return false;
        }
        MeterSimState st = getOrCreateState(logicalAddr);
        if (st.getOverrides() != null && st.getOverrides().containsKey(ln)) {
            return true;
        }
        if (catalogService.findByObis(ln) != null) {
            return true;
        }
        return st.isAutoMockUnknown();
    }

    /**
     * Resolves a DLMS GET request against:
     * 1. Single-item override (fault / delay / locked value)
     * 2. Whole-meter working condition (TIMEOUT / HARDWARE_FAULT / SLOW_RESPONSE)
     * 3. Persona physics engine (5 domains)
     * 4. Built-in OBIS catalog / generic auto-mock fallback
     */
    public SimResolution resolveRead(String logicalAddr, VirtualMeterRuntime runtime,
                                     ObjectType objectType, String obis, int attrIndex,
                                     boolean isBuiltInCore) {
        MeterSimState st = getOrCreateState(logicalAddr);
        ObisCatalogService.CatalogEntry cat = catalogService.findByObis(obis);
        String name = cat != null ? cat.name() : obis;
        CustomObisOverride ov = st.getOverrides() != null ? st.getOverrides().get(obis) : null;
        if (ov != null && ov.getName() != null && !ov.getName().isBlank()) {
            name = ov.getName();
        }

        // Fault check only (shared by scalar GET, Profile Generic GET, and SET)
        SimResolution fault = checkFaultOnly(logicalAddr, st, objectType, obis, attrIndex, name, ov);
        if (fault != null) {
            return fault;
        }
        long delayMs = condDelayMs(st, ov);

        // If it's a built-in core object (Clock, DisconnectControl, StatusMapping) and has no custom value lock,
        // let VirtualDlmsServer's built-in handler run (only carrying forward any slow-response delay!).
        if (isBuiltInCore && (ov == null || !ov.isLockValue())) {
            if (delayMs > 0) {
                return new SimResolution(false, false, delayMs, null, null, DataType.NONE, 0, Unit.NONE, null,
                        name, null, false);
            }
            return SimResolution.notHandled();
        }

        // Increment reverse step counter when reading total active energy under REVERSE condition
        WorkingCondition cond = st.getCondition() != null ? st.getCondition() : WorkingCondition.NORMAL;
        if (cond == WorkingCondition.REVERSE && "1.0.1.8.0.255".equals(obis) && attrIndex == 2) {
            st.setReverseStepCount(st.getReverseStepCount() + 1);
        }

        MeterSimSnapshot snap = physicsEngine.compute(logicalAddr, st, runtime, VirtualClockService.currentNow(), List.of());

        // Resolve Register scaler/unit metadata (used for Attr 2 scaling and Attr 3 scaler_unit)
        int scaler = ov != null && ov.getScaler() != null ? ov.getScaler()
                : (cat != null && cat.scaler() != null ? cat.scaler() : 0);
        int unitCode = ov != null && ov.getUnit() != null ? ov.getUnit()
                : (cat != null && cat.unit() != null ? cat.unit() : 0);
        Unit gxUnit = Unit.forValue(unitCode);

        // Register Attr 3 (scaler_unit) or ExtendedRegister Attr 5 (capture_time)
        if ((objectType == ObjectType.REGISTER || objectType == ObjectType.EXTENDED_REGISTER) && attrIndex == 3) {
            String desc = "scaler=" + scaler + ", unit=" + gxUnit;
            recordRead(logicalAddr, obis, objectType, attrIndex, name + " (scaler_unit)", desc, true, false);
            return new SimResolution(true, false, delayMs, null, null, DataType.STRUCTURE, scaler, gxUnit, null,
                    name, desc, false);
        }
        if (objectType == ObjectType.EXTENDED_REGISTER && attrIndex == 5) {
            Date captureDate = Date.from(VirtualClockService.currentNow().plusSeconds(runtime != null ? runtime.getTimeOffsetSeconds() : 0L));
            return new SimResolution(true, false, delayMs, null, new GXDateTime(captureDate), DataType.DATETIME,
                    scaler, gxUnit, captureDate, name, snap.getMaxDemandActiveTime(), false);
        }

        // Explicit locked custom value
        if (ov != null && ov.isLockValue() && ov.getValue() != null && !ov.getValue().isBlank()) {
            String dtName = ov.getDataType() != null && !ov.getDataType().isBlank()
                    ? ov.getDataType()
                    : (cat != null ? cat.dlmsDataType() : inferDefaultDataType(objectType));
            TypedEncoded enc = encodeValue(dtName, ov.getValue().trim(), scaler,
                    objectType == ObjectType.REGISTER || objectType == ObjectType.EXTENDED_REGISTER,
                    ov.getDataType() == null || ov.getDataType().isBlank() ? st.isStringAsVisible() : false);
            recordRead(logicalAddr, obis, objectType, attrIndex, name, enc.display(), true, false);
            return new SimResolution(true, false, delayMs, null, enc.value(), enc.dataType(), scaler, gxUnit,
                    new Date(), name, enc.display(), false);
        }

        // Parameter write-back (SET) value lookup
        String writtenKey = obis + "#" + attrIndex;
        if (st.getWrittenValues() != null && st.getWrittenValues().containsKey(writtenKey)) {
            String wVal = st.getWrittenValues().get(writtenKey);
            String dtName = cat != null ? cat.dlmsDataType() : inferDefaultDataType(objectType);
            TypedEncoded enc = encodeValue(dtName, wVal, scaler,
                    objectType == ObjectType.REGISTER || objectType == ObjectType.EXTENDED_REGISTER, st.isStringAsVisible());
            recordRead(logicalAddr, obis, objectType, attrIndex, name, enc.display() + " [已下发值]", true, false);
            return new SimResolution(true, false, delayMs, null, enc.value(), enc.dataType(), scaler, gxUnit,
                    new Date(), name, enc.display(), false);
        }

        // Standard Physics Engine value lookup
        SimResolution physicsRes = resolveFromPhysics(st, obis, snap, cat, objectType, scaler, gxUnit, delayMs);
        if (physicsRes != null) {
            recordRead(logicalAddr, obis, objectType, attrIndex, name, physicsRes.displayValue(), true, false);
            return physicsRes;
        }

        // Catalog known item or generic Auto-Mock fallback
        if (cat != null) {
            String mock = cat.defaultMockValue() != null ? cat.defaultMockValue() : "0";
            if ("0.0.96.1.0.255".equals(obis) || "0.0.42.0.0.255".equals(obis)) {
                mock = logicalAddr;
            }
            TypedEncoded enc = encodeRawOrLiteral(cat.dlmsDataType(), mock, st.isStringAsVisible());
            recordRead(logicalAddr, obis, objectType, attrIndex, name, enc.display() + " [字典全通]", true, true);
            return new SimResolution(true, false, delayMs, null, enc.value(), enc.dataType(), scaler, gxUnit,
                    new Date(), name, enc.display(), true);
        }

        if (st.isAutoMockUnknown()) {
            String dtName = st.isStringAsVisible() && "octet_string".equals(inferDefaultDataType(objectType))
                    ? "visible_string" : inferDefaultDataType(objectType);
            String defaultVal = ("octet_string".equals(dtName) || "visible_string".equals(dtName)) ? "VM-MOCK" : "100";
            TypedEncoded enc = encodeRawOrLiteral(dtName, defaultVal, st.isStringAsVisible());
            recordRead(logicalAddr, obis, objectType, attrIndex, name, enc.display() + " [智能兜底]", true, true);
            return new SimResolution(true, false, delayMs, null, enc.value(), enc.dataType(), scaler, gxUnit,
                    new Date(), name, enc.display(), true);
        }

        recordRead(logicalAddr, obis, objectType, attrIndex, name, "UndefinedObject", false, false);
        return SimResolution.error(ErrorCode.UNDEFINED_OBJECT, name, "未配置 OBIS 且已关闭兜底，返回 UndefinedObject");
    }

    /** Fault & delay evaluation for Class 7 Profile Generic reads or SET writes. */
    public SimResolution resolveAccessCheck(String logicalAddr, ObjectType objectType, String obis, int attrIndex) {
        MeterSimState st = getOrCreateState(logicalAddr);
        ObisCatalogService.CatalogEntry cat = catalogService.findByObis(obis);
        String name = cat != null ? cat.name() : obis;
        CustomObisOverride ov = st.getOverrides() != null ? st.getOverrides().get(obis) : null;
        if (ov != null && ov.getName() != null && !ov.getName().isBlank()) name = ov.getName();
        SimResolution fault = checkFaultOnly(logicalAddr, st, objectType, obis, attrIndex, name, ov);
        if (fault != null) return fault;
        long delayMs = condDelayMs(st, ov);
        return new SimResolution(false, false, delayMs, null, null, DataType.NONE, 0, Unit.NONE, null, name, null, false);
    }

    private SimResolution checkFaultOnly(String logicalAddr, MeterSimState st, ObjectType objectType,
                                         String obis, int attrIndex, String name, CustomObisOverride ov) {
        WorkingCondition cond = st.getCondition() != null ? st.getCondition() : WorkingCondition.NORMAL;
        if (cond == WorkingCondition.TIMEOUT) {
            recordRead(logicalAddr, obis, objectType, attrIndex, name, "整表超时不回", false, false);
            return SimResolution.drop(name, "整表工况【业务抄读超时】，丢弃下行指令");
        }
        if (cond == WorkingCondition.HARDWARE_FAULT) {
            recordRead(logicalAddr, obis, objectType, attrIndex, name, "HARDWARE_FAULT", false, false);
            return SimResolution.error(ErrorCode.HARDWARE_FAULT, name, "整表工况【硬件故障】返回 HARDWARE_FAULT");
        }
        long delayMs = cond == WorkingCondition.SLOW_RESPONSE ? 2500L : 0L;
        if (ov != null && ov.getFaultMode() != null && ov.getFaultMode() != ItemFaultMode.NONE) {
            ItemFaultMode fm = ov.getFaultMode();
            if (fm == ItemFaultMode.TIMEOUT) {
                recordRead(logicalAddr, obis, objectType, attrIndex, name, "单项超时不回", false, false);
                return SimResolution.drop(name, "单项异常【仅此项超时】，丢弃下行指令");
            }
            if (fm.getDlmsError() != null) {
                recordRead(logicalAddr, obis, objectType, attrIndex, name, fm.getLabel(), false, false);
                return SimResolution.error(fm.getDlmsError(), name, "单项异常返回 " + fm.getLabel());
            }
            if (fm == ItemFaultMode.WRONG_TYPE) {
                recordRead(logicalAddr, obis, objectType, attrIndex, name, "类型错配 (NULL_DATA)", false, false);
                return new SimResolution(true, false, delayMs, null, null, DataType.NONE, 0, Unit.NONE, null,
                        name, "类型错配 (NULL_DATA)", false);
            }
        }
        return null;
    }

    private long condDelayMs(MeterSimState st, CustomObisOverride ov) {
        WorkingCondition cond = st.getCondition() != null ? st.getCondition() : WorkingCondition.NORMAL;
        long delayMs = cond == WorkingCondition.SLOW_RESPONSE ? 2500L : 0L;
        if (ov != null && ov.getFaultMode() == ItemFaultMode.DELAY) {
            delayMs = Math.max(delayMs, ov.getDelayMs() > 0 ? ov.getDelayMs() : 2500L);
        }
        return delayMs;
    }

    private SimResolution resolveFromPhysics(MeterSimState st, String obis, MeterSimSnapshot s, ObisCatalogService.CatalogEntry cat,
                                             ObjectType objectType, int scaler, Unit unit, long delayMs) {
        String name = cat != null ? cat.name() : obis;
        boolean vis = st.isStringAsVisible();
        return switch (obis) {
            // Energy (stored in kWh -> Wh = *1000, with scaler=-2 means 10^-2 Wh? Wait: standard DLMS Wh with scaler=-2 means 0.01 Wh or kWh with scaler=0.
            // To keep engineering display intuitive with Wh (unit 30) & scaler 0 or -2: 1 kWh = 1000 Wh. With scaler=-2 & unit=Wh: raw = kWh * 1000 / 10^-2 would overflow quickly for industrial meters!
            // Better: Use scaler=1 (10 Wh = 0.01 kWh) with Unit.ACTIVE_ENERGY (Wh)! Then raw = round(kWh * 100), raw * 10^1 Wh = kWh * 1000 Wh = exact kWh with 0.01 kWh resolution and never overflows UInt32!
            case "1.0.1.8.0.255" -> regUInt32(s.getImpActiveTotal(), 100.0, 1, Unit.ACTIVE_ENERGY, delayMs, name, s.getImpActiveTotal() + " kWh");
            case "1.0.1.8.1.255" -> regUInt32(s.getImpActiveT1(), 100.0, 1, Unit.ACTIVE_ENERGY, delayMs, name, s.getImpActiveT1() + " kWh");
            case "1.0.1.8.2.255" -> regUInt32(s.getImpActiveT2(), 100.0, 1, Unit.ACTIVE_ENERGY, delayMs, name, s.getImpActiveT2() + " kWh");
            case "1.0.1.8.3.255" -> regUInt32(s.getImpActiveT3(), 100.0, 1, Unit.ACTIVE_ENERGY, delayMs, name, s.getImpActiveT3() + " kWh");
            case "1.0.1.8.4.255" -> regUInt32(s.getImpActiveT4(), 100.0, 1, Unit.ACTIVE_ENERGY, delayMs, name, s.getImpActiveT4() + " kWh");
            case "1.0.2.8.0.255" -> regUInt32(s.getExpActiveTotal(), 100.0, 1, Unit.ACTIVE_ENERGY, delayMs, name, s.getExpActiveTotal() + " kWh");
            case "1.0.15.8.0.255" -> regUInt32(s.getImpActiveTotal() + s.getExpActiveTotal(), 100.0, 1, Unit.ACTIVE_ENERGY, delayMs, name, String.format(Locale.ROOT, "%.2f kWh", s.getImpActiveTotal() + s.getExpActiveTotal()));
            case "1.0.16.8.0.255" -> regInt32(s.getImpActiveTotal() - s.getExpActiveTotal(), 100.0, 1, Unit.ACTIVE_ENERGY, delayMs, name, String.format(Locale.ROOT, "%.2f kWh", s.getImpActiveTotal() - s.getExpActiveTotal()));
            case "1.0.3.8.0.255" -> regUInt32(s.getImpReactiveTotal(), 100.0, 1, Unit.REACTIVE_ENERGY, delayMs, name, s.getImpReactiveTotal() + " kvarh");
            case "1.0.4.8.0.255" -> regUInt32(s.getExpReactiveTotal(), 100.0, 1, Unit.REACTIVE_ENERGY, delayMs, name, s.getExpReactiveTotal() + " kvarh");
            case "1.0.9.8.0.255" -> regUInt32(s.getApparentTotal(), 100.0, 1, Unit.APPARENT_ENERGY, delayMs, name, s.getApparentTotal() + " kVAh");

            // Voltages (0.1 V, scaler=-1, Unit.VOLTAGE)
            case "1.0.32.7.0.255" -> regUInt16(s.getVoltageL1(), 10.0, -1, Unit.VOLTAGE, delayMs, name, s.getVoltageL1() + " V");
            case "1.0.52.7.0.255" -> regUInt16(s.getVoltageL2(), 10.0, -1, Unit.VOLTAGE, delayMs, name, s.getVoltageL2() + " V");
            case "1.0.72.7.0.255" -> regUInt16(s.getVoltageL3(), 10.0, -1, Unit.VOLTAGE, delayMs, name, s.getVoltageL3() + " V");

            // Currents (0.01 A, scaler=-2, Unit.CURRENT)
            case "1.0.31.7.0.255" -> regUInt16(s.getCurrentL1(), 100.0, -2, Unit.CURRENT, delayMs, name, s.getCurrentL1() + " A");
            case "1.0.51.7.0.255" -> regUInt16(s.getCurrentL2(), 100.0, -2, Unit.CURRENT, delayMs, name, s.getCurrentL2() + " A");
            case "1.0.71.7.0.255" -> regUInt16(s.getCurrentL3(), 100.0, -2, Unit.CURRENT, delayMs, name, s.getCurrentL3() + " A");
            case "1.0.91.7.0.255" -> regUInt16(s.getNeutralCurrent(), 100.0, -2, Unit.CURRENT, delayMs, name, s.getNeutralCurrent() + " A");

            // Powers (W, scaler=0, Unit.ACTIVE_POWER / REACTIVE_POWER / APPARENT_POWER)
            case "1.0.1.7.0.255" -> regUInt32(Math.max(0.0, s.getActivePowerTotal()), 1000.0, 0, Unit.ACTIVE_POWER, delayMs, name, s.getActivePowerTotal() + " kW");
            case "1.0.2.7.0.255" -> regUInt32(Math.max(0.0, -s.getActivePowerTotal()), 1000.0, 0, Unit.ACTIVE_POWER, delayMs, name, Math.max(0.0, -s.getActivePowerTotal()) + " kW");
            case "1.0.21.7.0.255" -> regUInt32(Math.max(0.0, s.getActivePowerL1()), 1000.0, 0, Unit.ACTIVE_POWER, delayMs, name, s.getActivePowerL1() + " kW");
            case "1.0.41.7.0.255" -> regUInt32(Math.max(0.0, s.getActivePowerL2()), 1000.0, 0, Unit.ACTIVE_POWER, delayMs, name, s.getActivePowerL2() + " kW");
            case "1.0.61.7.0.255" -> regUInt32(Math.max(0.0, s.getActivePowerL3()), 1000.0, 0, Unit.ACTIVE_POWER, delayMs, name, s.getActivePowerL3() + " kW");
            case "1.0.3.7.0.255" -> regUInt32(s.getReactivePowerTotal(), 1000.0, 0, Unit.REACTIVE_POWER, delayMs, name, s.getReactivePowerTotal() + " kvar");
            case "1.0.9.7.0.255" -> regUInt32(s.getApparentPowerTotal(), 1000.0, 0, Unit.APPARENT_POWER, delayMs, name, s.getApparentPowerTotal() + " kVA");

            // Power factor & frequency
            case "1.0.13.7.0.255", "1.0.33.7.0.255", "1.0.53.7.0.255", "1.0.73.7.0.255" ->
                    regUInt16(s.getPowerFactor(), 1000.0, -3, Unit.NONE, delayMs, name, String.valueOf(s.getPowerFactor()));
            case "1.0.14.7.0.255" -> regUInt16(s.getFrequency(), 100.0, -2, Unit.FREQUENCY, delayMs, name, s.getFrequency() + " Hz");

            // Max Demand (W)
            case "1.0.1.6.0.255" -> regUInt32(s.getMaxDemandActive(), 1000.0, 0, Unit.ACTIVE_POWER, delayMs, name, s.getMaxDemandActive() + " kW");
            case "1.0.3.6.0.255" -> regUInt32(s.getMaxDemandReactive(), 1000.0, 0, Unit.REACTIVE_POWER, delayMs, name, s.getMaxDemandReactive() + " kvar");

            // Firmware & Status
            case "1.6.0.2.0.255" -> new SimResolution(true, false, delayMs, null,
                    vis ? s.getBootFirmware() : s.getBootFirmware().getBytes(StandardCharsets.UTF_8),
                    vis ? DataType.STRING : DataType.OCTET_STRING, 0, Unit.NONE, null,
                    name, s.getBootFirmware(), false);
            case "1.0.0.2.0.255" -> new SimResolution(true, false, delayMs, null,
                    vis ? s.getActiveFirmware() : s.getActiveFirmware().getBytes(StandardCharsets.UTF_8),
                    vis ? DataType.STRING : DataType.OCTET_STRING, 0, Unit.NONE, null,
                    name, s.getActiveFirmware(), false);
            case "0.0.96.6.3.255" -> regUInt16(s.getBatteryVoltage(), 100.0, -2, Unit.VOLTAGE, delayMs, name, s.getBatteryVoltage() + " V");
            case "0.0.96.12.5.255" -> new SimResolution(true, false, delayMs, null,
                    new GXUInt8((short) s.getSignalStrength()), DataType.UINT8, 0, Unit.NONE, null,
                    name, "CSQ " + s.getSignalStrength(), false);
            case "0.0.97.97.0.255" -> new SimResolution(true, false, delayMs, null,
                    new GXUInt32(s.getErrorRegister()), DataType.UINT32, 0, Unit.NONE, null,
                    name, String.format("0x%08X", s.getErrorRegister()), false);
            case "0.0.97.98.0.255" -> new SimResolution(true, false, delayMs, null,
                    new GXUInt32(s.getAlarmRegister()), DataType.UINT32, 0, Unit.NONE, null,
                    name, String.format("0x%08X", s.getAlarmRegister()), false);
            default -> null;
        };
    }

    private static SimResolution regUInt32(double val, double mul, int scaler, Unit unit, long delayMs, String name, String disp) {
        long raw = Math.max(0L, Math.min(0xFFFFFFFFL, Math.round(val * mul)));
        return new SimResolution(true, false, delayMs, null, new GXUInt32(raw), DataType.UINT32,
                scaler, unit, new Date(), name, disp, false);
    }

    private static SimResolution regInt32(double val, double mul, int scaler, Unit unit, long delayMs, String name, String disp) {
        int raw = (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, Math.round(val * mul)));
        return new SimResolution(true, false, delayMs, null, Integer.valueOf(raw), DataType.INT32,
                scaler, unit, new Date(), name, disp, false);
    }

    private static SimResolution regUInt16(double val, double mul, int scaler, Unit unit, long delayMs, String name, String disp) {
        int raw = (int) Math.max(0, Math.min(65535, Math.round(val * mul)));
        return new SimResolution(true, false, delayMs, null, new GXUInt16(raw), DataType.UINT16,
                scaler, unit, new Date(), name, disp, false);
    }

    private record TypedEncoded(Object value, DataType dataType, String display) {}

    private static TypedEncoded encodeValue(String dtName, String rawText, int scaler, boolean isRegister, boolean stringAsVisible) {
        String dt = dtName == null ? "octet_string" : dtName.trim().toLowerCase(Locale.ROOT);
        if (isRegister && ("double_long_unsigned".equals(dt) || "uint32".equals(dt)
                || "long_unsigned".equals(dt) || "uint16".equals(dt) || "double_long".equals(dt) || "int32".equals(dt))) {
            try {
                double eng = Double.parseDouble(rawText);
                double mul = Math.pow(10, -scaler);
                long scaled = Math.round(eng * mul);
                return switch (dt) {
                    case "long_unsigned", "uint16" -> new TypedEncoded(new GXUInt16((int) Math.max(0, Math.min(65535, scaled))), DataType.UINT16, rawText);
                    case "double_long", "int32" -> new TypedEncoded(Integer.valueOf((int) scaled), DataType.INT32, rawText);
                    default -> new TypedEncoded(new GXUInt32(Math.max(0L, scaled)), DataType.UINT32, rawText);
                };
            } catch (NumberFormatException ignored) {
            }
        }
        return encodeRawOrLiteral(dt, rawText, stringAsVisible);
    }

    private static TypedEncoded encodeRawOrLiteral(String dtName, String text, boolean stringAsVisible) {
        String dt = dtName == null ? "octet_string" : dtName.trim().toLowerCase(Locale.ROOT);
        try {
            return switch (dt) {
                case "double_long_unsigned", "uint32" -> new TypedEncoded(new GXUInt32(Long.parseLong(text)), DataType.UINT32, text);
                case "double_long", "int32" -> new TypedEncoded(Integer.valueOf(Integer.parseInt(text)), DataType.INT32, text);
                case "long_unsigned", "uint16" -> new TypedEncoded(new GXUInt16(Integer.parseInt(text)), DataType.UINT16, text);
                case "long", "int16" -> new TypedEncoded(Short.valueOf(Short.parseShort(text)), DataType.INT16, text);
                case "unsigned", "uint8" -> new TypedEncoded(new GXUInt8(Short.parseShort(text)), DataType.UINT8, text);
                case "integer", "int8" -> new TypedEncoded(Byte.valueOf(Byte.parseByte(text)), DataType.INT8, text);
                case "enum" -> new TypedEncoded(new gurux.dlms.GXEnum(Integer.parseInt(text)), DataType.ENUM, text);
                case "boolean" -> new TypedEncoded(Boolean.parseBoolean(text), DataType.BOOLEAN, text);
                case "float32" -> new TypedEncoded(Float.parseFloat(text), DataType.FLOAT32, text);
                case "bit_string" -> new TypedEncoded(new GXBitString(text), DataType.BITSTRING, text);
                case "visible_string", "string" -> new TypedEncoded(text, DataType.STRING, text);
                case "octet_string" -> stringAsVisible
                        ? new TypedEncoded(text, DataType.STRING, text)
                        : new TypedEncoded(text.getBytes(StandardCharsets.UTF_8), DataType.OCTET_STRING, text);
                case "date_time", "datetime" -> new TypedEncoded(new GXDateTime(new Date()), DataType.DATETIME, "当前时间");
                case "raw_hex" -> {
                    byte[] b = TransportDialectCodec.parseHex(text);
                    yield new TypedEncoded(b, DataType.OCTET_STRING, "HEX:" + TransportDialectCodec.toSpacedHex(b));
                }
                default -> stringAsVisible
                        ? new TypedEncoded(text, DataType.STRING, text)
                        : new TypedEncoded(text.getBytes(StandardCharsets.UTF_8), DataType.OCTET_STRING, text);
            };
        } catch (Exception e) {
            return stringAsVisible
                    ? new TypedEncoded(text, DataType.STRING, text)
                    : new TypedEncoded(text.getBytes(StandardCharsets.UTF_8), DataType.OCTET_STRING, text);
        }
    }

    private static String decodeWrittenValue(Object raw) {
        if (raw == null) return "";
        if (raw instanceof byte[] bytes) {
            boolean ascii = bytes.length > 0;
            for (byte b : bytes) {
                if (b < 32 || b > 126) {
                    ascii = false;
                    break;
                }
            }
            return ascii ? new String(bytes, StandardCharsets.UTF_8) : TransportDialectCodec.toSpacedHex(bytes);
        }
        return String.valueOf(raw);
    }

    private static String inferDefaultDataType(ObjectType type) {
        if (type == ObjectType.REGISTER || type == ObjectType.EXTENDED_REGISTER || type == ObjectType.DEMAND_REGISTER) {
            return "double_long_unsigned";
        }
        if (type == ObjectType.CLOCK) return "date_time";
        return "octet_string";
    }

    public void recordRead(String logicalAddr, String obis, ObjectType type, int attr,
                           String name, String resultText, boolean ok, boolean autoMocked) {
        long now = System.currentTimeMillis();
        Deque<MeterSimSnapshot.ObisReadRecord> q = recentReadsMap.computeIfAbsent(logicalAddr, k -> new ConcurrentLinkedDeque<>());
        q.addFirst(new MeterSimSnapshot.ObisReadRecord(
                now, SHORT_TIME.format(Instant.ofEpochMilli(now)),
                obis, type != null ? type.getValue() : 0, attr, name, resultText, ok, autoMocked));
        while (q.size() > MAX_RECENT_READS) {
            q.pollLast();
        }
    }

    public void markRuntimeDirty(String logicalAddr, VirtualMeterRuntime runtime) {
        if (storageService != null && logicalAddr != null) {
            MeterSimState st = states.get(logicalAddr);
            if (st != null) {
                storageService.markDirty(logicalAddr, st, runtime);
            }
        }
    }

    public java.util.Map<String, MeterTwinStateRepository.MeterTwinStateRow> loadAllPersistedRows() {
        if (storageService == null) {
            return java.util.Map.of();
        }
        return storageService.loadAll();
    }

    private void persist() {
        if (storageService != null) {
            Map<String, MeterSimState> snapshot = new LinkedHashMap<>();
            states.forEach((k, v) -> snapshot.put(k, v.copy()));
            storageService.saveSimStates(snapshot);
        }
    }
}
