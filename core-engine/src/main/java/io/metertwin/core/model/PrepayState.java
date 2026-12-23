package io.metertwin.core.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Prepayment (STS Token / IEC 62055-41 Crypto / Credit / Account) and Limiter Auto-Trip linkage state.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PrepayState {
    @Builder.Default
    private boolean prepayEnabled = false;

    @Builder.Default
    private double balanceCurrency = 100.0;

    @Builder.Default
    private double tariffPerKwh = 0.65;

    @Builder.Default
    private double lowBalanceThreshold = 10.0;

    @Builder.Default
    private boolean autoDisconnectOnZero = true;

    @Builder.Default
    private String lastToken = "";

    @Builder.Default
    private int tokenCount = 0;

    @Builder.Default
    private double lastDeductEnergyKwh = -1.0;

    @Builder.Default
    private boolean limiterAutoTrip = false;

    @Builder.Default
    private double limiterThresholdKw = 10.0;

    @Builder.Default
    private boolean limiterTripped = false;

    // ==================== IEC 62055-41 STS Crypto & Closed-Loop State ====================

    /** STRICT_OR_DEMO | STRICT | DEMO_ONLY */
    @Builder.Default
    private String stsVerifyMode = "STRICT_OR_DEMO";

    @Builder.Default
    private String drn = "";

    @Builder.Default
    private String sgc = "999999";

    @Builder.Default
    private int tariffIndex = 1;

    @Builder.Default
    private int keyRevision = 1;

    /** 1 = DDTK (Factory Default), 2 = DUTK (Unique Meter Key via DKGA02) */
    @Builder.Default
    private int keyType = 2;

    @Builder.Default
    private int baseDateYear = 2014;

    @Builder.Default
    private String customDecoderKeyHex = "";

    @Builder.Default
    private long minAcceptedTid = 0L;

    @Builder.Default
    private List<Long> recentAcceptedTids = new ArrayList<>();

    // Two-step Key Change (KCT1 + KCT2) pairing buffer
    private Integer pendingKctPart;
    private String pendingKeyHalfHex;
    private Integer pendingNewKrn;
    private Integer pendingNewKt;
    private Integer pendingNewTi;
    private Boolean pendingRolloverTid;
    private Long pendingKctExpiresAtMs;

    @Builder.Default
    private boolean tamperLatched = false;

    @Builder.Default
    private boolean lowBalanceAlertLatched = false;

    @Builder.Default
    private int lastTokenStatusCode = 0;

    @Builder.Default
    private String lastTokenStatusDesc = "IDLE";

    @Builder.Default
    private long lastTokenTimeEpochMs = 0L;

    public PrepayState copy() {
        List<Long> tidsCopy = recentAcceptedTids != null ? new ArrayList<>(recentAcceptedTids) : new ArrayList<>();
        return PrepayState.builder()
                .prepayEnabled(prepayEnabled)
                .balanceCurrency(balanceCurrency)
                .tariffPerKwh(tariffPerKwh)
                .lowBalanceThreshold(lowBalanceThreshold)
                .autoDisconnectOnZero(autoDisconnectOnZero)
                .lastToken(lastToken)
                .tokenCount(tokenCount)
                .lastDeductEnergyKwh(lastDeductEnergyKwh)
                .limiterAutoTrip(limiterAutoTrip)
                .limiterThresholdKw(limiterThresholdKw)
                .limiterTripped(limiterTripped)
                .stsVerifyMode(stsVerifyMode != null ? stsVerifyMode : "STRICT_OR_DEMO")
                .drn(drn != null ? drn : "")
                .sgc(sgc != null ? sgc : "999999")
                .tariffIndex(tariffIndex > 0 ? tariffIndex : 1)
                .keyRevision(keyRevision > 0 ? keyRevision : 1)
                .keyType(keyType >= 0 ? keyType : 2)
                .baseDateYear(baseDateYear == 1993 ? 1993 : 2014)
                .customDecoderKeyHex(customDecoderKeyHex != null ? customDecoderKeyHex : "")
                .minAcceptedTid(minAcceptedTid)
                .recentAcceptedTids(tidsCopy)
                .pendingKctPart(pendingKctPart)
                .pendingKeyHalfHex(pendingKeyHalfHex)
                .pendingNewKrn(pendingNewKrn)
                .pendingNewKt(pendingNewKt)
                .pendingNewTi(pendingNewTi)
                .pendingRolloverTid(pendingRolloverTid)
                .pendingKctExpiresAtMs(pendingKctExpiresAtMs)
                .tamperLatched(tamperLatched)
                .lowBalanceAlertLatched(lowBalanceAlertLatched)
                .lastTokenStatusCode(lastTokenStatusCode)
                .lastTokenStatusDesc(lastTokenStatusDesc != null ? lastTokenStatusDesc : "IDLE")
                .lastTokenTimeEpochMs(lastTokenTimeEpochMs)
                .build();
    }
}
