package io.metertwin.core.hsm.service;

import io.metertwin.core.hsm.crypto.StsKeyDeriver;
import io.metertwin.core.hsm.crypto.StsPanUtil;
import io.metertwin.core.hsm.crypto.StsTokenCodec;
import io.metertwin.core.hsm.model.HsmAuditEntry;
import io.metertwin.core.hsm.model.HsmConfig;
import io.metertwin.core.hsm.model.HsmSupplyKey;
import io.metertwin.core.hsm.model.StsDecodedToken;
import io.metertwin.core.hsm.protocol.HsmProtocolCodec;
import io.metertwin.core.hsm.protocol.HsmProtocolCodec.HsmCommandRequest;
import io.metertwin.core.hsm.protocol.HsmProtocolCodec.HsmCommandResponse;
import io.metertwin.core.hsm.protocol.PrismSts600Codec;
import io.metertwin.core.hsm.protocol.VirtualHsmTcpServer;
import io.metertwin.core.hsm.storage.HsmRepository;
import io.metertwin.core.model.PrepayState;
import io.metertwin.core.service.EventBroadcaster;
import io.metertwin.core.sim.VirtualClockService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

@Slf4j
@Service
public class VirtualHsmService {

    public static final String ERR_OK = "00";
    public static final String ERR_INVALID_PAN = "01";
    public static final String ERR_UNKNOWN_SGC_KEY = "02";
    public static final String ERR_KEY_EXPIRED = "03";
    public static final String ERR_AMOUNT_RANGE = "04";
    public static final String ERR_HSM_FAULT = "99";

    public static class HsmException extends RuntimeException {
        private final String code;

        public HsmException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String getCode() {
            return code;
        }
    }

    public record CreditResult(
            String code,
            String drn,
            String token,
            String tokenFormatted,
            int tokenClass,
            int subClass,
            long tid,
            String tidUtcTime,
            double encodedUnits,
            String appliedMeterMessage
    ) {
    }

    public record ManagementResult(
            String code,
            String drn,
            String action,
            String token,
            String tokenFormatted,
            long tid,
            String tidUtcTime,
            double paramValue,
            String appliedMeterMessage
    ) {
    }

    public record KeyChangeResult(
            String code,
            String drn,
            String kct1,
            String kct1Formatted,
            String kct2,
            String kct2Formatted,
            boolean rolloverTid,
            String newDecoderKeyHex,
            String appliedMeterMessage
    ) {
    }

    private final HsmRepository repository;
    private final EventBroadcaster broadcaster;
    private final HsmProtocolCodec wireCodec = new PrismSts600Codec();
    private final VirtualHsmTcpServer tcpServer;
    private final Map<String, Long> lastIssuedTidByDrn = new ConcurrentHashMap<>();
    private final SecureRandom secureRandom = new SecureRandom();

    private volatile HsmConfig cachedConfig;

    @Autowired
    public VirtualHsmService(HsmRepository repository, @Autowired(required = false) EventBroadcaster broadcaster) {
        this.repository = repository;
        this.broadcaster = broadcaster;
        this.tcpServer = new VirtualHsmTcpServer(this::handleTcpWireCommand);
    }

    @PostConstruct
    public void init() {
        this.cachedConfig = repository.loadOrCreateConfig();
        seedDefaultSupplyKeysIfEmpty();
        if (cachedConfig.isTcpEnabled()) {
            tcpServer.start(cachedConfig.getTcpHost(), cachedConfig.getTcpPort(), cachedConfig.getFramingMode());
        }
    }

    @PreDestroy
    public void shutdown() {
        tcpServer.shutdown();
    }

    private void seedDefaultSupplyKeysIfEmpty() {
        if (!repository.findAllKeys().isEmpty()) {
            return;
        }
        repository.upsertKey(HsmSupplyKey.builder()
                .id(UUID.randomUUID().toString())
                .sgc("999999")
                .krn(1)
                .eaCode(7)
                .vendingKeyHex("A73B92C4E516D807")
                .baseDateYear(2014)
                .status("ACTIVE")
                .remark("默认测试供电组主密钥 (与新建虚拟表默认 SGC 对齐)")
                .build());
        repository.upsertKey(HsmSupplyKey.builder()
                .id(UUID.randomUUID().toString())
                .sgc("999999")
                .krn(2)
                .eaCode(7)
                .vendingKeyHex("C8514FD029B36AE1")
                .baseDateYear(2014)
                .status("ACTIVE")
                .remark("测试密钥轮换版本 KRN=2 (用于测试换密钥重置)")
                .build());
        repository.upsertKey(HsmSupplyKey.builder()
                .id(UUID.randomUUID().toString())
                .sgc("600727")
                .krn(1)
                .eaCode(7)
                .vendingKeyHex("3E94B6207AC815DF")
                .baseDateYear(2014)
                .status("ACTIVE")
                .remark("标准 STS IIN 供电组密钥 (用于测试供电组过户 SGC 切换)")
                .build());
    }

    public HsmConfig getConfig() {
        if (cachedConfig == null) {
            cachedConfig = repository.loadOrCreateConfig();
        }
        return cachedConfig;
    }

    public Map<String, Object> getStatusSnapshot() {
        HsmConfig cfg = getConfig();
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("config", cfg);
        map.put("tcpRunning", tcpServer.isRunning());
        map.put("boundPort", tcpServer.getBoundPort());
        map.put("lastBindError", tcpServer.getLastBindError());
        map.put("activeConnections", tcpServer.getActiveConnections());
        map.put("totalTcpRequests", tcpServer.getTotalRequests());
        map.put("dialect", wireCodec.dialectId());
        map.put("supplyKeyCount", repository.findAllKeys().size());
        return map;
    }

    public synchronized Map<String, Object> updateConfig(HsmConfig patch) {
        HsmConfig cur = getConfig();
        boolean restartTcp = false;
        if (patch.getTcpHost() != null && !patch.getTcpHost().equals(cur.getTcpHost())) {
            cur.setTcpHost(patch.getTcpHost().trim());
            restartTcp = true;
        }
        if (patch.getTcpPort() >= 0 && patch.getTcpPort() != cur.getTcpPort()) {
            cur.setTcpPort(patch.getTcpPort());
            restartTcp = true;
        }
        if (patch.isTcpEnabled() != cur.isTcpEnabled()) {
            cur.setTcpEnabled(patch.isTcpEnabled());
            restartTcp = true;
        }
        if (patch.getFramingMode() != null && !patch.getFramingMode().isBlank()) {
            String fm = patch.getFramingMode().trim().toUpperCase(Locale.ROOT);
            if (!fm.equals(cur.getFramingMode())) {
                cur.setFramingMode(fm);
                restartTcp = true;
            }
        }
        if (patch.getDefaultIin() != null && !patch.getDefaultIin().isBlank()) {
            cur.setDefaultIin(patch.getDefaultIin().trim());
        }
        if (patch.getDefaultBaseYear() == 1993 || patch.getDefaultBaseYear() == 2014) {
            cur.setDefaultBaseYear(patch.getDefaultBaseYear());
        }
        if (patch.getDdtkHex() != null && !patch.getDdtkHex().isBlank()) {
            cur.setDdtkHex(StsKeyDeriver.toHex(StsKeyDeriver.applyOddParity(StsKeyDeriver.parseHex8(patch.getDdtkHex()))));
        }
        if (patch.getFaultMode() != null && !patch.getFaultMode().isBlank()) {
            cur.setFaultMode(patch.getFaultMode().trim().toUpperCase(Locale.ROOT));
        }
        repository.saveConfig(cur);
        this.cachedConfig = cur;

        if (restartTcp) {
            if (cur.isTcpEnabled()) {
                tcpServer.start(cur.getTcpHost(), cur.getTcpPort(), cur.getFramingMode());
            } else {
                tcpServer.stopChannelOnly();
            }
        }
        Map<String, Object> snap = getStatusSnapshot();
        if (broadcaster != null) {
            broadcaster.broadcastHsmStatus(snap);
        }
        return snap;
    }

    public List<HsmSupplyKey> listKeys() {
        return repository.findAllKeys();
    }

    public HsmSupplyKey upsertKey(HsmSupplyKey key) {
        String sgc = StsPanUtil.extractDigits(key.getSgc());
        if (sgc.length() != 6) {
            throw new IllegalArgumentException("SGC 必须为 6 位数字（如 999999）");
        }
        int krn = Math.max(1, Math.min(9, key.getKrn()));
        String vkHex = key.getVendingKeyHex();
        if (vkHex == null || vkHex.isBlank()) {
            vkHex = generateRandomDesKeyHex();
        } else {
            vkHex = StsKeyDeriver.toHex(StsKeyDeriver.applyOddParity(StsKeyDeriver.parseHex8(vkHex)));
        }
        key.setSgc(sgc);
        key.setKrn(krn);
        key.setVendingKeyHex(vkHex);
        if (key.getBaseDateYear() != 1993 && key.getBaseDateYear() != 2014) {
            key.setBaseDateYear(2014);
        }
        if (key.getEaCode() <= 0) {
            key.setEaCode(7);
        }
        HsmSupplyKey saved = repository.upsertKey(key);
        if (broadcaster != null) {
            broadcaster.broadcastHsmStatus(getStatusSnapshot());
        }
        return saved;
    }

    public void deleteKey(String id) {
        repository.deleteKey(id);
        if (broadcaster != null) {
            broadcaster.broadcastHsmStatus(getStatusSnapshot());
        }
    }

    public String generateRandomDesKeyHex() {
        byte[] raw = new byte[8];
        secureRandom.nextBytes(raw);
        return StsKeyDeriver.toHex(StsKeyDeriver.applyOddParity(raw));
    }

    public List<HsmAuditEntry> listAudits(String drn, int limit) {
        return repository.listAudits(drn, limit);
    }

    public void clearAudits() {
        repository.clearAudits();
    }

    public CreditResult generateCredit(
            String source,
            String remoteAddr,
            String rawDrn,
            String sgc,
            int ti,
            int krn,
            int kt,
            int subClass,
            double amountUnits,
            Long overrideTid,
            String rawRequestOpt) {
        long t0 = System.currentTimeMillis();
        String drn = StsPanUtil.normalizeDrn(rawDrn);
        String effSgc = normalizeSgc(sgc);
        String summary = String.format(Locale.ROOT, "购电充值 Credit · DRN=%s SGC=%s TI=%02d KRN=%d KT=%d Units=%.1f",
                drn, effSgc, ti, krn, kt, amountUnits);
        try {
            checkInjectedFaultBeforeCrypto();
            if (amountUnits < 0 || amountUnits > 1_820_000.0) {
                throw new HsmException(ERR_AMOUNT_RANGE, "充值数量超出 STS 16-bit 量程: " + amountUnits);
            }
            HsmConfig cfg = getConfig();
            ResolvedKey rk = resolveKeyFromKmf(drn, effSgc, ti, krn, kt, cfg);
            long tid = allocateTid(drn, rk.baseYear(), overrideTid, cfg.getFaultMode());
            boolean corruptCrc = "CORRUPT_CRC".equals(cfg.getFaultMode());
            int rnd = ThreadLocalRandom.current().nextInt(16);

            String token = StsTokenCodec.generateCreditToken(rk.dk(), subClass, amountUnits, tid, rnd, corruptCrc);
            StsDecodedToken verify = StsTokenCodec.decodeToken(token, rk.dk(), rk.baseYear());
            recordAudit(source, remoteAddr, "CREDIT", drn, summary, rawRequestOpt, ERR_OK, token, System.currentTimeMillis() - t0);
            return new CreditResult(ERR_OK, drn, token, StsTokenCodec.formatToken20(token),
                    0, subClass, tid, StsTokenCodec.tidToUtcString(tid, rk.baseYear()), verify.getTransferUnits(), null);
        } catch (HsmException ex) {
            recordAudit(source, remoteAddr, "CREDIT", drn, summary + " -> " + ex.getMessage(), rawRequestOpt, ex.getCode(), null, System.currentTimeMillis() - t0);
            throw ex;
        }
    }

    public ManagementResult generateManagement(
            String source,
            String remoteAddr,
            String rawDrn,
            String sgc,
            int ti,
            int krn,
            int kt,
            String action,
            double paramValue,
            Long overrideTid,
            String rawRequestOpt) {
        long t0 = System.currentTimeMillis();
        String drn = StsPanUtil.normalizeDrn(rawDrn);
        String effSgc = normalizeSgc(sgc);
        String normAction = normalizeActionName(action);
        String summary = String.format(Locale.ROOT, "管理重置 %s · DRN=%s SGC=%s TI=%02d KRN=%d KT=%d",
                normAction, drn, effSgc, ti, krn, kt);
        try {
            checkInjectedFaultBeforeCrypto();
            HsmConfig cfg = getConfig();
            ResolvedKey rk = resolveKeyFromKmf(drn, effSgc, ti, krn, kt, cfg);
            long tid = "METER_TEST".equals(normAction) ? 0L : allocateTid(drn, rk.baseYear(), overrideTid, cfg.getFaultMode());
            boolean corruptCrc = "CORRUPT_CRC".equals(cfg.getFaultMode());
            int rnd = ThreadLocalRandom.current().nextInt(16);

            String token = StsTokenCodec.generateManagementToken(rk.dk(), normAction, paramValue, tid, rnd, corruptCrc);
            recordAudit(source, remoteAddr, normAction, drn, summary, rawRequestOpt, ERR_OK, token, System.currentTimeMillis() - t0);
            return new ManagementResult(ERR_OK, drn, normAction, token, StsTokenCodec.formatToken20(token),
                    tid, StsTokenCodec.tidToUtcString(tid, rk.baseYear()), paramValue, null);
        } catch (HsmException ex) {
            recordAudit(source, remoteAddr, normAction, drn, summary + " -> " + ex.getMessage(), rawRequestOpt, ex.getCode(), null, System.currentTimeMillis() - t0);
            throw ex;
        }
    }

    public KeyChangeResult generateKeyChange(
            String source,
            String remoteAddr,
            String rawDrn,
            String oldSgc, int oldTi, int oldKrn, int oldKt,
            String newSgc, int newTi, int newKrn, int newKt,
            boolean rolloverTid,
            String rawRequestOpt) {
        long t0 = System.currentTimeMillis();
        String drn = StsPanUtil.normalizeDrn(rawDrn);
        String oSgc = normalizeSgc(oldSgc);
        String nSgc = normalizeSgc(newSgc);
        String summary = String.format(Locale.ROOT,
                "密钥重置 KC · DRN=%s Old[%s/TI%02d/KRN%d/KT%d] -> New[%s/TI%02d/KRN%d/KT%d] RO=%s",
                drn, oSgc, oldTi, oldKrn, oldKt, nSgc, newTi, newKrn, newKt, rolloverTid);
        try {
            checkInjectedFaultBeforeCrypto();
            HsmConfig cfg = getConfig();
            ResolvedKey oldRk = resolveKeyFromKmf(drn, oSgc, oldTi, oldKrn, oldKt, cfg);
            ResolvedKey newRk = resolveKeyFromKmf(drn, nSgc, newTi, newKrn, newKt, cfg);
            boolean corruptCrc = "CORRUPT_CRC".equals(cfg.getFaultMode());

            String[] pair = StsTokenCodec.generateKeyChangeTokens(
                    oldRk.dk(), newRk.dk(), newKrn, newKt, newTi, rolloverTid, corruptCrc);
            if (rolloverTid) {
                lastIssuedTidByDrn.remove(drn);
            }
            String newDkHex = StsKeyDeriver.toHex(newRk.dk());
            recordAudit(source, remoteAddr, "KEY_CHANGE", drn, summary, rawRequestOpt,
                    ERR_OK, pair[0] + "," + pair[1], System.currentTimeMillis() - t0);
            return new KeyChangeResult(ERR_OK, drn, pair[0], StsTokenCodec.formatToken20(pair[0]),
                    pair[1], StsTokenCodec.formatToken20(pair[1]), rolloverTid, newDkHex, null);
        } catch (HsmException ex) {
            recordAudit(source, remoteAddr, "KEY_CHANGE", drn, summary + " -> " + ex.getMessage(),
                    rawRequestOpt, ex.getCode(), null, System.currentTimeMillis() - t0);
            throw ex;
        }
    }

    /**
     * Resolves active 64-bit Decoder Key for a Virtual Meter given its PrepayState.
     */
    public byte[] resolveMeterDecoderKey(String meterLogicalAddr, PrepayState prepay) {
        if (prepay != null && prepay.getCustomDecoderKeyHex() != null && prepay.getCustomDecoderKeyHex().length() == 16) {
            return StsKeyDeriver.parseHex8(prepay.getCustomDecoderKeyHex());
        }
        HsmConfig cfg = getConfig();
        String drn = (prepay != null && prepay.getDrn() != null && !prepay.getDrn().isBlank())
                ? StsPanUtil.normalizeDrn(prepay.getDrn())
                : StsPanUtil.normalizeDrn(meterLogicalAddr);
        int kt = prepay != null ? prepay.getKeyType() : 2;
        if (kt == 1) {
            return StsKeyDeriver.deriveDecoderKey(drn, cfg.getDefaultIin(), "999999", 1, 1, 1, null, cfg.getDdtkHex());
        }
        String sgc = prepay != null ? normalizeSgc(prepay.getSgc()) : "999999";
        int ti = prepay != null ? prepay.getTariffIndex() : 1;
        int krn = prepay != null ? prepay.getKeyRevision() : 1;
        Optional<HsmSupplyKey> sk = repository.findKey(sgc, krn);
        String vkHex = sk.map(HsmSupplyKey::getVendingKeyHex).orElse("A73B92C4E516D807");
        return StsKeyDeriver.deriveDecoderKey(drn, cfg.getDefaultIin(), sgc, ti, krn, kt, vkHex, cfg.getDdtkHex());
    }

    /**
     * Attempts to match a newly applied 64-bit Decoder Key back to a known SGC in KMF so UI displays updated SGC.
     */
    public Optional<String> matchSgcForDecoderKey(String drn, int ti, int krn, int kt, String targetDkHex) {
        if (kt == 1 || targetDkHex == null) {
            return Optional.empty();
        }
        HsmConfig cfg = getConfig();
        for (HsmSupplyKey key : repository.findAllKeys()) {
            if (key.getKrn() == krn) {
                String candidate = StsKeyDeriver.deriveDecoderKeyHex(
                        drn, cfg.getDefaultIin(), key.getSgc(), ti, krn, kt, key.getVendingKeyHex(), cfg.getDdtkHex());
                if (candidate.equalsIgnoreCase(targetDkHex)) {
                    return Optional.of(key.getSgc());
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Reverse-decodes and diagnoses any 20-digit STS Token against all keys in KMF + optional virtual meter state.
     */
    public Map<String, Object> decodeAndDiagnose(String rawDrn, String rawToken, PrepayState meterPrepayOpt) {
        String drn = StsPanUtil.normalizeDrn(rawDrn);
        String digits = StsPanUtil.extractDigits(rawToken);
        if (digits.length() != 20) {
            throw new IllegalArgumentException("请输入完整的 20 位数字 STS Token（当前提取到 " + digits.length() + " 位）");
        }
        HsmConfig cfg = getConfig();
        StsDecodedToken matched = null;

        // 1. Try meter's exact active decoder key first
        if (meterPrepayOpt != null) {
            byte[] meterDk = resolveMeterDecoderKey(drn, meterPrepayOpt);
            StsDecodedToken candidate = StsTokenCodec.decodeToken(digits, meterDk, meterPrepayOpt.getBaseDateYear());
            if (candidate.isCrcValid()) {
                candidate.setMatchedSgc(meterPrepayOpt.getSgc());
                candidate.setMatchedTi(meterPrepayOpt.getTariffIndex());
                candidate.setMatchedKrn(meterPrepayOpt.getKeyRevision());
                candidate.setMatchedKt(meterPrepayOpt.getKeyType());
                candidate.setMatchedDecoderKeyHex(StsKeyDeriver.toHex(meterDk));
                matched = candidate;
            }
        }

        // 2. Try DDTK factory default key (KT=1)
        if (matched == null) {
            byte[] ddtk = StsKeyDeriver.deriveDecoderKey(drn, cfg.getDefaultIin(), "000000", 1, 1, 1, null, cfg.getDdtkHex());
            StsDecodedToken candidate = StsTokenCodec.decodeToken(digits, ddtk, cfg.getDefaultBaseYear());
            if (candidate.isCrcValid()) {
                candidate.setMatchedSgc("DDTK (出厂默认)");
                candidate.setMatchedTi(1);
                candidate.setMatchedKrn(1);
                candidate.setMatchedKt(1);
                candidate.setMatchedDecoderKeyHex(StsKeyDeriver.toHex(ddtk));
                matched = candidate;
            }
        }

        // 3. Search all KMF supply keys across TI 1..20
        if (matched == null) {
            List<HsmSupplyKey> allKeys = repository.findAllKeys();
            outer:
            for (HsmSupplyKey sk : allKeys) {
                for (int ti = 1; ti <= 20; ti++) {
                    byte[] dk = StsKeyDeriver.deriveDecoderKey(
                            drn, cfg.getDefaultIin(), sk.getSgc(), ti, sk.getKrn(), 2, sk.getVendingKeyHex(), cfg.getDdtkHex());
                    StsDecodedToken candidate = StsTokenCodec.decodeToken(digits, dk, sk.getBaseDateYear());
                    if (candidate.isCrcValid()) {
                        candidate.setMatchedSgc(sk.getSgc());
                        candidate.setMatchedTi(ti);
                        candidate.setMatchedKrn(sk.getKrn());
                        candidate.setMatchedKt(2);
                        candidate.setMatchedDecoderKeyHex(StsKeyDeriver.toHex(dk));
                        matched = candidate;
                        break outer;
                    }
                }
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("drn", drn);
        out.put("tokenFormatted", StsTokenCodec.formatToken20(digits));
        if (matched == null) {
            // Return raw unverified parse under default key so caller still sees CRC mismatch details
            byte[] fallbackDk = resolveMeterDecoderKey(drn, meterPrepayOpt);
            StsDecodedToken failed = StsTokenCodec.decodeToken(digits, fallbackDk, cfg.getDefaultBaseYear());
            out.put("valid", false);
            out.put("decoded", failed);
            out.put("diagnosis", "CRC-16 校验未通过：可能是表号 (DRN) 不匹配、KMF 缺少对应 SGC 根密钥，或该 Token 已被篡改。");
            return out;
        }

        out.put("valid", true);
        out.put("decoded", matched);
        if (meterPrepayOpt != null) {
            String meterDkHex = StsKeyDeriver.toHex(resolveMeterDecoderKey(drn, meterPrepayOpt));
            boolean keyMatchesMeter = meterDkHex.equalsIgnoreCase(matched.getMatchedDecoderKeyHex());
            String replayStatus = "N/A (无 TID 类指令)";
            if (matched.getTid() > 0) {
                if (meterPrepayOpt.getRecentAcceptedTids() != null && meterPrepayOpt.getRecentAcceptedTids().contains(matched.getTid())) {
                    replayStatus = "REJECT_DUPLICATE (该 TID=" + matched.getTid() + " 已在电表消费记录中，重放将被拒收)";
                } else if (matched.getTid() < meterPrepayOpt.getMinAcceptedTid()) {
                    replayStatus = "REJECT_EXPIRED (TID=" + matched.getTid() + " 小于表内历史水位 " + meterPrepayOpt.getMinAcceptedTid() + ")";
                } else {
                    replayStatus = "PASS (大于等于水位 " + meterPrepayOpt.getMinAcceptedTid() + " 且未重复)";
                }
            }
            out.put("virtualMeterCheck", Map.of(
                    "keyMatchesMeter", keyMatchesMeter,
                    "meterActiveSgc", meterPrepayOpt.getSgc(),
                    "meterActiveTi", meterPrepayOpt.getTariffIndex(),
                    "meterActiveKrn", meterPrepayOpt.getKeyRevision(),
                    "meterActiveKt", meterPrepayOpt.getKeyType(),
                    "tidReplayCheck", replayStatus
            ));
        }
        out.put("diagnosis", "解密验签通过 · 匹配 SGC=" + matched.getMatchedSgc()
                + ", TI=" + matched.getMatchedTi() + ", KRN=" + matched.getMatchedKrn() + ", KT=" + matched.getMatchedKt());
        return out;
    }

    private String handleTcpWireCommand(String remoteAddr, String rawPayload) {
        long t0 = System.currentTimeMillis();
        HsmConfig cfg = getConfig();
        if ("TIMEOUT".equals(cfg.getFaultMode())) {
            recordAudit("TCP_HSM", remoteAddr, "TIMEOUT_SIM", "-",
                    "故障注入 [TIMEOUT] -> 静默挂起不回包", rawPayload, "TIMEOUT", null, System.currentTimeMillis() - t0);
            return null;
        }
        try {
            HsmCommandRequest req = wireCodec.parseRequest(rawPayload);
            return switch (req.type()) {
                case HEALTH -> {
                    recordAudit("TCP_HSM", remoteAddr, "HEALTH", "-", "加密机状态心跳自检 SM?", rawPayload, ERR_OK, "READY", System.currentTimeMillis() - t0);
                    yield wireCodec.encodeResponse(new HsmCommandResponse("SM", ERR_OK, "OK", null, null, 0L));
                }
                case CREDIT -> {
                    CreditResult res = generateCredit("TCP_HSM", remoteAddr, req.drn(), req.sgc(), req.ti(),
                            req.krn(), req.kt(), req.subClass(), req.amountOrParam(), req.overrideTid(), rawPayload);
                    yield wireCodec.encodeResponse(new HsmCommandResponse(req.cmdPrefix(), ERR_OK, "OK", res.token(), null, res.tid()));
                }
                case MANAGEMENT -> {
                    ManagementResult res = generateManagement("TCP_HSM", remoteAddr, req.drn(), req.sgc(), req.ti(),
                            req.krn(), req.kt(), req.managementAction(), req.amountOrParam(), req.overrideTid(), rawPayload);
                    yield wireCodec.encodeResponse(new HsmCommandResponse(req.cmdPrefix(), ERR_OK, "OK", res.token(), null, res.tid()));
                }
                case KEY_CHANGE -> {
                    KeyChangeResult res = generateKeyChange("TCP_HSM", remoteAddr, req.drn(),
                            req.sgc(), req.ti(), req.krn(), req.kt(),
                            req.newSgc(), req.newTi(), req.newKrn(), req.newKt(), req.rolloverTid(), rawPayload);
                    yield wireCodec.encodeResponse(new HsmCommandResponse(req.cmdPrefix(), ERR_OK, "OK", res.kct1(), res.kct2(), 0L));
                }
            };
        } catch (HsmException he) {
            return wireCodec.encodeResponse(new HsmCommandResponse("ERR", he.getCode(), he.getMessage(), null, null, 0L));
        } catch (Exception ex) {
            recordAudit("TCP_HSM", remoteAddr, "PARSE_ERR", "-", "指令解析失败: " + ex.getMessage(), rawPayload, ERR_INVALID_PAN, null, System.currentTimeMillis() - t0);
            return wireCodec.encodeResponse(new HsmCommandResponse("ERR", ERR_INVALID_PAN, ex.getMessage(), null, null, 0L));
        }
    }

    private record ResolvedKey(byte[] dk, int baseYear) {
    }

    private ResolvedKey resolveKeyFromKmf(String drn, String sgc, int ti, int krn, int kt, HsmConfig cfg) {
        if (kt == 1) {
            byte[] dk = StsKeyDeriver.deriveDecoderKey(drn, cfg.getDefaultIin(), sgc, ti, krn, 1, null, cfg.getDdtkHex());
            return new ResolvedKey(dk, cfg.getDefaultBaseYear());
        }
        Optional<HsmSupplyKey> opt = repository.findKey(sgc, krn);
        if (opt.isEmpty()) {
            throw new HsmException(ERR_UNKNOWN_SGC_KEY, "未找到 SGC=" + sgc + ", KRN=" + krn + " 的供电组密钥");
        }
        HsmSupplyKey sk = opt.get();
        if ("EXPIRED".equalsIgnoreCase(sk.getStatus())) {
            throw new HsmException(ERR_KEY_EXPIRED, "供电组密钥 SGC=" + sgc + ", KRN=" + krn + " 已标记为过期禁用");
        }
        byte[] dk = StsKeyDeriver.deriveDecoderKey(
                drn, cfg.getDefaultIin(), sgc, ti, krn, kt, sk.getVendingKeyHex(), cfg.getDdtkHex());
        return new ResolvedKey(dk, sk.getBaseDateYear());
    }

    private void checkInjectedFaultBeforeCrypto() {
        String fm = getConfig().getFaultMode();
        if ("UNKNOWN_SGC".equals(fm)) {
            throw new HsmException(ERR_UNKNOWN_SGC_KEY, "故障注入 [UNKNOWN_SGC]: 供电组未授权");
        }
        if ("KRN_EXPIRED".equals(fm)) {
            throw new HsmException(ERR_KEY_EXPIRED, "故障注入 [KRN_EXPIRED]: 密钥版本已过期");
        }
        if ("TIMEOUT".equals(fm)) {
            throw new HsmException(ERR_HSM_FAULT, "故障注入 [TIMEOUT]: 虚拟加密机响应超时模拟");
        }
    }

    private long allocateTid(String drn, int baseYear, Long overrideTid, String faultMode) {
        if (overrideTid != null && overrideTid > 0) {
            lastIssuedTidByDrn.put(drn, overrideTid);
            return overrideTid;
        }
        long clockTid = StsTokenCodec.computeTid(VirtualClockService.currentNow(), baseYear);
        if ("DUPLICATE_TID".equals(faultMode)) {
            Long prev = lastIssuedTidByDrn.get(drn);
            if (prev != null && prev > 0) {
                return prev;
            }
        }
        return lastIssuedTidByDrn.compute(drn, (k, prev) -> (prev == null || clockTid > prev) ? clockTid : (prev + 1L));
    }

    private void recordAudit(String source, String remoteAddr, String cmdType, String drn,
                             String summary, String rawReq, String code, String tokensOut, long latencyMs) {
        HsmAuditEntry saved = repository.insertAudit(HsmAuditEntry.builder()
                .tsMs(System.currentTimeMillis())
                .source(source)
                .remoteAddr(remoteAddr)
                .cmdType(cmdType)
                .drn(drn)
                .reqSummary(summary)
                .rawRequest(rawReq)
                .resultCode(code)
                .tokensOut(tokensOut)
                .latencyMs(latencyMs)
                .build());
        if (broadcaster != null) {
            broadcaster.broadcastHsmAudit(saved);
        }
    }

    private static String normalizeSgc(String sgc) {
        String d = StsPanUtil.extractDigits(sgc);
        if (d.isEmpty()) {
            return "999999";
        }
        if (d.length() < 6) {
            return "0".repeat(6 - d.length()) + d;
        }
        return d.substring(0, 6);
    }

    private static String normalizeActionName(String action) {
        if (action == null || action.isBlank()) {
            return "CLEAR_CREDIT";
        }
        return switch (action.trim().toUpperCase(Locale.ROOT)) {
            case "1", "CLEAR_CREDIT" -> "CLEAR_CREDIT";
            case "5", "CLEAR_TAMPER" -> "CLEAR_TAMPER";
            case "0", "MAX_POWER", "SET_MAX_POWER" -> "SET_MAX_POWER";
            case "TEST", "METER_TEST" -> "METER_TEST";
            default -> action.trim().toUpperCase(Locale.ROOT);
        };
    }
}
