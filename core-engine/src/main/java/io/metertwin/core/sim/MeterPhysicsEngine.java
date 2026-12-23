package io.metertwin.core.sim;

import io.metertwin.core.model.CustomObisOverride;
import io.metertwin.core.model.MeterPersona;
import io.metertwin.core.model.MeterSimSnapshot;
import io.metertwin.core.model.MeterSimState;
import io.metertwin.core.model.VirtualMeterRuntime;
import io.metertwin.core.model.WorkingCondition;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;

/**
 * Deterministic persona-based electrical physics engine.
 * Guarantees distinct realistic readings across meters, physical consistency (P = U*I*cosφ, T1+T2+T3+T4 = Total),
 * and continuous time-slot walking.
 */
@Component
public class MeterPhysicsEngine {

    private static final long EPOCH_ANCHOR_SEC = Instant.parse("2026-01-01T00:00:00Z").getEpochSecond();
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    public MeterSimSnapshot compute(String logicalAddr, MeterSimState state, VirtualMeterRuntime runtime,
                                    Instant wallNow, List<MeterSimSnapshot.ObisReadRecord> recentReads) {
        MeterPersona persona = state.getPersona() != null ? state.getPersona() : MeterPersona.RESIDENTIAL;
        WorkingCondition cond = state.getCondition() != null ? state.getCondition() : WorkingCondition.NORMAL;
        long timeOffset = runtime != null ? runtime.getTimeOffsetSeconds() : 0L;
        boolean relayClosed = runtime == null || runtime.isRelayClosed();

        long meterEpochSec = wallNow.getEpochSecond() + timeOffset;
        long effectiveEpochSec = (cond == WorkingCondition.PAUSED && state.getPausedAnchorEpochSec() != null)
                ? state.getPausedAnchorEpochSec()
                : meterEpochSec;

        long seed = stableSeed(logicalAddr);
        double unitRand = (seed % 10000L) / 10000.0; // [0, 1)
        double meterLoadScale = 0.80 + ((seed / 10000L) % 41L) * 0.01; // 0.80 .. 1.20
        double voltJitter = (((seed / 13L) % 41L) - 20) * 0.1; // -2.0 .. +2.0 V

        ZonedDateTime zdt = Instant.ofEpochSecond(effectiveEpochSec).atZone(ZoneId.systemDefault());
        int hour = zdt.getHour();
        int minute = zdt.getMinute();
        double[] weights = persona.getHourlyWeightsCopy();
        double nextWeight = weights[(hour + 1) % 24];
        double smoothWeight = weights[hour] + (nextWeight - weights[hour]) * (minute / 60.0);

        // Micro-variation every 15s for lifelike telemetry without jumping wildly
        long tick = effectiveEpochSec / 15L;
        double microWave = 1.0 + Math.sin((tick + (seed % 97L)) * 0.7) * 0.025;
        double pf = clamp(persona.getPowerFactor() + Math.cos((tick + seed) * 0.3) * 0.01, 0.72, 1.0);

        // 1. Voltages (V)
        double u1 = round1(persona.getBaseVoltage() + voltJitter);
        double u2 = persona.getPhases() == 3 ? round1(persona.getBaseVoltage() + voltJitter - 0.7) : 0.0;
        double u3 = persona.getPhases() == 3 ? round1(persona.getBaseVoltage() + voltJitter + 0.8) : 0.0;
        if (cond == WorkingCondition.OVERVOLT) u1 = 262.4;
        else if (cond == WorkingCondition.UNDERVOLT) u1 = 148.2;
        else if (cond == WorkingCondition.LOSS_VOLTAGE) u1 = 0.0;

        // 2. Currents (A)
        double baseI = Math.abs(persona.getBaseCurrent() * smoothWeight * meterLoadScale * microWave);
        double i1 = round2(baseI);
        double i2 = persona.getPhases() == 3 ? round2(baseI * 0.97) : 0.0;
        double i3 = persona.getPhases() == 3 ? round2(baseI * 1.03) : 0.0;

        if (cond == WorkingCondition.IMBALANCE) {
            i1 = round2(Math.max(5.0, baseI * 2.2));
            if (persona.getPhases() == 3) {
                i2 = round2(baseI * 0.25);
                i3 = round2(baseI * 0.30);
            }
        }
        if (cond == WorkingCondition.LOSS_VOLTAGE) {
            i1 = 0.0;
        }
        if (!relayClosed || cond == WorkingCondition.PAUSED) {
            i1 = 0.0;
            i2 = 0.0;
            i3 = 0.0;
        }
        double inCurr = persona.getPhases() == 3
                ? round2(Math.sqrt(Math.max(0.0, i1 * i1 + i2 * i2 + i3 * i3 - i1 * i2 - i2 * i3 - i3 * i1)))
                : i1;

        // 3. Powers (kW / kvar / kVA) — strictly P = U * I * cosφ / 1000
        double sign = smoothWeight < 0 ? -1.0 : 1.0;
        double p1 = round3(u1 * i1 * pf / 1000.0 * sign);
        double p2 = round3(u2 * i2 * pf / 1000.0 * sign);
        double p3 = round3(u3 * i3 * pf / 1000.0 * sign);
        double pTotal = round3(p1 + p2 + p3);
        double tanPhi = Math.tan(Math.acos(pf));
        double qTotal = round3(Math.abs(pTotal) * tanPhi);
        double sTotal = round3(Math.hypot(pTotal, qTotal));

        // 4. Deterministic Cumulative Energy (kWh) — Persona 24h hourly curve + Relay-open freeze
        double baseInitKwh = persona.getMinInitKwh() + unitRand * (persona.getMaxInitKwh() - persona.getMinInitKwh());
        double avgPosWeight = 0.0;
        double avgNegWeight = 0.0;
        for (double w : weights) {
            if (w > 0) avgPosWeight += w / 24.0;
            else avgNegWeight += (-w) / 24.0;
        }
        double ratedKw = persona.getBaseVoltage() * persona.getBaseCurrent() * persona.getPhases()
                * persona.getPowerFactor() / 1000.0 * meterLoadScale;
        long ongoingOpenSec = (!relayClosed && state.getRelayOpenAnchorEpochSec() != null)
                ? Math.max(0L, effectiveEpochSec - state.getRelayOpenAnchorEpochSec())
                : 0L;
        long totalOpenDeductSec = Math.max(0L, state.getAccumulatedRelayOpenSec()) + ongoingOpenSec;
        long billableElapsedSec = Math.max(0L, effectiveEpochSec - EPOCH_ANCHOR_SEC - totalOpenDeductSec);

        long fullDays = billableElapsedSec / 86400L;
        double remHours = (billableElapsedSec % 86400L) / 3600.0;
        double weightedPosHours = fullDays * 24.0 * avgPosWeight;
        int wholeRemHours = (int) Math.floor(remHours);
        for (int h = 0; h < wholeRemHours && h < 24; h++) {
            weightedPosHours += Math.max(0.0, weights[h]);
        }
        if (wholeRemHours < 24) {
            weightedPosHours += Math.max(0.0, weights[wholeRemHours]) * (remHours - wholeRemHours);
        }

        double walkedImpKwh = weightedPosHours * ratedKw * 0.05;
        double elapsedHoursForExp = billableElapsedSec / 3600.0;
        double walkedExpKwh = persona.isPvExport() ? (300.0 + unitRand * 900.0 + elapsedHoursForExp * ratedKw * avgNegWeight * 0.05) : 0.0;

        double impTotal = baseInitKwh + walkedImpKwh + state.getEnergyOffsetKwh();
        if (cond == WorkingCondition.REVERSE) {
            impTotal = Math.max(0.0, impTotal - state.getReverseStepCount() * 2.5);
        } else if (cond == WorkingCondition.JUMP_UP) {
            impTotal += 50000.0;
        }
        impTotal = round2(Math.max(0.0, impTotal));

        // Apply explicit locked value on total active energy if set
        Map<String, CustomObisOverride> overrides = state.getOverrides() != null ? state.getOverrides() : Map.of();
        impTotal = applyLockedDouble(overrides, "1.0.1.8.0.255", impTotal);

        double expTotal = round2(Math.max(0.0, walkedExpKwh + state.getReverseEnergyOffsetKwh()));
        expTotal = applyLockedDouble(overrides, "1.0.2.8.0.255", expTotal);

        // TOU exact sum conservation: T1 + T2 + T3 + T4 == impTotal
        double t1 = round2(impTotal * 0.18);
        double t2 = round2(impTotal * 0.34);
        double t3 = round2(impTotal * 0.30);
        double t4 = round2(Math.max(0.0, impTotal - t1 - t2 - t3));

        double impReactive = round2(impTotal * tanPhi * (persona.getPhases() == 3 ? 0.95 : 0.45));
        double expReactive = round2(expTotal * 0.15);
        double apparentTotal = round2(Math.hypot(impTotal, impReactive));

        // Apply locked instantaneous values if explicitly locked
        u1 = applyLockedDouble(overrides, "1.0.32.7.0.255", u1);
        u2 = applyLockedDouble(overrides, "1.0.52.7.0.255", u2);
        u3 = applyLockedDouble(overrides, "1.0.72.7.0.255", u3);
        i1 = applyLockedDouble(overrides, "1.0.31.7.0.255", i1);
        i2 = applyLockedDouble(overrides, "1.0.51.7.0.255", i2);
        i3 = applyLockedDouble(overrides, "1.0.71.7.0.255", i3);
        pTotal = applyLockedDouble(overrides, "1.0.1.7.0.255", pTotal);

        double maxDemandActive = round3(applyLockedDouble(overrides, "1.0.1.6.0.255", ratedKw * 1.06));
        double maxDemandReactive = round3(maxDemandActive * tanPhi);
        String maxDemandTime = TIME_FMT.format(Instant.ofEpochSecond(effectiveEpochSec - (seed % 86400L)));

        // Firmware & status
        String bootFw = applyLockedString(overrides, "1.6.0.2.0.255", "BOOT-V2.01");
        String defaultFw = (state.getImageTransfer() != null && state.getImageTransfer().getActiveFirmwareVersion() != null
                && !state.getImageTransfer().getActiveFirmwareVersion().isBlank())
                ? state.getImageTransfer().getActiveFirmwareVersion()
                : "MTWN-FW-2.4.1";
        String activeFw = applyLockedString(overrides, "1.0.0.2.0.255", defaultFw);
        long alarmReg = state.getManualAlarmMask();
        long errorReg = 0L;
        if (cond == WorkingCondition.OVERVOLT) alarmReg |= 0x00000010L;
        if (cond == WorkingCondition.UNDERVOLT) alarmReg |= 0x00000020L;
        if (cond == WorkingCondition.LOSS_VOLTAGE) alarmReg |= 0x00000040L;
        if (cond == WorkingCondition.IMBALANCE) alarmReg |= 0x00000100L;
        if (cond == WorkingCondition.HARDWARE_FAULT) errorReg |= 0x00000001L;

        double[] hourlyKw = new double[24];
        for (int h = 0; h < 24; h++) {
            hourlyKw[h] = round2(ratedKw * weights[h]);
        }

        int itemFaultCount = 0;
        for (CustomObisOverride ov : overrides.values()) {
            if (ov != null && ov.getFaultMode() != null && ov.getFaultMode() != io.metertwin.core.model.ItemFaultMode.NONE) {
                itemFaultCount++;
            }
        }
        Map<String, String> written = state.getWrittenValues() != null ? new LinkedHashMap<>(state.getWrittenValues()) : Map.of();
        int evCount = state.getEvents() != null ? state.getEvents().size() : 0;

        return MeterSimSnapshot.builder()
                .logicalAddr(logicalAddr)
                .persona(persona)
                .personaLabel(persona.getLabel())
                .personaSummary(persona.getSummary())
                .phases(persona.getPhases())
                .condition(cond)
                .conditionLabel(cond.getLabel())
                .autoMockUnknown(state.isAutoMockUnknown())
                .stringAsVisible(state.isStringAsVisible())
                .requireTemplateConfig(state.isRequireTemplateConfig())
                .lpGapEnabled(state.isLpGapEnabled())
                .lpGapStartHour(state.getLpGapStartHour())
                .lpGapEndHour(state.getLpGapEndHour())
                .eventCount(evCount)
                .writtenValues(written)
                .icFaultMode(state.getIcFaultMode() != null ? state.getIcFaultMode() : "NORMAL")
                .imageTransfer(state.getImageTransfer() != null ? state.getImageTransfer().copy() : new io.metertwin.core.model.ImageTransferState())
                .prepay(state.getPrepay() != null ? state.getPrepay().copy() : new io.metertwin.core.model.PrepayState())
                .impActiveTotal(impTotal)
                .impActiveT1(t1).impActiveT2(t2).impActiveT3(t3).impActiveT4(t4)
                .expActiveTotal(expTotal)
                .impReactiveTotal(impReactive)
                .expReactiveTotal(expReactive)
                .apparentTotal(apparentTotal)
                .voltageL1(u1).voltageL2(u2).voltageL3(u3)
                .currentL1(i1).currentL2(i2).currentL3(i3)
                .neutralCurrent(inCurr)
                .activePowerTotal(pTotal).activePowerL1(p1).activePowerL2(p2).activePowerL3(p3)
                .reactivePowerTotal(qTotal)
                .apparentPowerTotal(sTotal)
                .powerFactor(round3(pf))
                .frequency(round2(50.0 + Math.sin(tick * 0.5) * 0.03))
                .maxDemandActive(maxDemandActive)
                .maxDemandActiveTime(maxDemandTime)
                .maxDemandReactive(maxDemandReactive)
                .bootFirmware(bootFw)
                .activeFirmware(activeFw)
                .batteryVoltage(3.64)
                .signalStrength(21 + (int) (seed % 9))
                .errorRegister(errorReg)
                .alarmRegister(alarmReg)
                .hourlyCurve(hourlyKw)
                .activeItemFaultCount(itemFaultCount)
                .overrides(overrides)
                .recentReads(recentReads != null ? recentReads : List.of())
                .build();
    }

    /** Computes the raw base Active Energy (kWh) BEFORE manual energyOffsetKwh, used to solve new offset cleanly. */
    public double computeNaturalImpActiveTotal(String logicalAddr, MeterSimState state, VirtualMeterRuntime runtime, Instant wallNow) {
        MeterSimState zeroOffset = state.copy();
        zeroOffset.setEnergyOffsetKwh(0.0);
        zeroOffset.getOverrides().remove("1.0.1.8.0.255");
        return compute(logicalAddr, zeroOffset, runtime, wallNow, List.of()).getImpActiveTotal();
    }

    /**
     * Computes physically consistent historical point (energy + instantaneous V/I) for Class 7 Load & Freeze Profiles
     * by stepping backwards/forwards from the live snapshot using the persona's 24h load weight curve.
     */
    public HistoricalPoint computeHistoricalPoint(String logicalAddr, MeterSimState state, MeterSimSnapshot liveSnap,
                                                  Instant liveNow, long timeOffsetSec, Instant targetInstant) {
        MeterPersona persona = state.getPersona() != null ? state.getPersona() : MeterPersona.RESIDENTIAL;
        WorkingCondition cond = state.getCondition() != null ? state.getCondition() : WorkingCondition.NORMAL;
        long seed = stableSeed(logicalAddr);
        double meterLoadScale = 0.80 + ((seed / 10000L) % 41L) * 0.01;
        double voltJitter = (((seed / 13L) % 41L) - 20) * 0.1;
        double[] weights = persona.getHourlyWeightsCopy();
        double ratedKw = persona.getBaseVoltage() * persona.getBaseCurrent() * persona.getPhases()
                * persona.getPowerFactor() / 1000.0 * meterLoadScale;

        double avgPosWeight = 0.0;
        for (double w : weights) {
            if (w > 0) avgPosWeight += w / 24.0;
        }
        double meanKwPerHour = Math.max(0.02, ratedKw * avgPosWeight * 0.05);
        double deltaHours = (targetInstant.getEpochSecond() - liveNow.getEpochSecond()) / 3600.0;

        ZonedDateTime targetZdt = targetInstant.plusSeconds(timeOffsetSec).atZone(ZoneId.systemDefault());
        int hour = targetZdt.getHour();
        int minute = targetZdt.getMinute();
        double smoothWeight = weights[hour] + (weights[(hour + 1) % 24] - weights[hour]) * (minute / 60.0);

        double impTotal = round2(Math.max(0.0, liveSnap.getImpActiveTotal() + deltaHours * meanKwPerHour * (0.7 + 0.5 * Math.max(0.0, smoothWeight))));
        double expTotal = round2(Math.max(0.0, liveSnap.getExpActiveTotal()
                + (persona.isPvExport() ? deltaHours * meanKwPerHour * 0.25 : 0.0)));
        double t1 = round2(impTotal * 0.18);
        double t2 = round2(impTotal * 0.34);
        double t3 = round2(impTotal * 0.30);
        double t4 = round2(Math.max(0.0, impTotal - t1 - t2 - t3));

        double tanPhi = Math.tan(Math.acos(persona.getPowerFactor()));
        double impReactive = round2(impTotal * tanPhi * (persona.getPhases() == 3 ? 0.95 : 0.45));

        double tickWave = 1.0 + Math.sin((targetInstant.getEpochSecond() / 900L + (seed % 97L)) * 0.7) * 0.03;
        double u1 = round1(persona.getBaseVoltage() + voltJitter + Math.cos(hour * 0.5) * 0.6);
        if (cond == WorkingCondition.OVERVOLT && Math.abs(deltaHours) < 2.0) u1 = 262.4;
        else if (cond == WorkingCondition.UNDERVOLT && Math.abs(deltaHours) < 2.0) u1 = 148.2;
        double i1 = cond == WorkingCondition.PAUSED ? 0.0 : round2(Math.abs(persona.getBaseCurrent() * smoothWeight * meterLoadScale * tickWave));

        return new HistoricalPoint(impTotal, t1, t2, t3, t4, expTotal, impReactive, u1, i1, liveSnap.getMaxDemandActive());
    }

    public record HistoricalPoint(
            double impActiveTotal,
            double impActiveT1,
            double impActiveT2,
            double impActiveT3,
            double impActiveT4,
            double expActiveTotal,
            double impReactiveTotal,
            double voltageL1,
            double currentL1,
            double maxDemandActive
    ) {}

    private static double applyLockedDouble(Map<String, CustomObisOverride> overrides, String obis, double fallback) {
        CustomObisOverride ov = overrides.get(obis);
        if (ov != null && ov.isLockValue() && ov.getValue() != null && !ov.getValue().isBlank()) {
            try {
                return Double.parseDouble(ov.getValue().trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    private static String applyLockedString(Map<String, CustomObisOverride> overrides, String obis, String fallback) {
        CustomObisOverride ov = overrides.get(obis);
        if (ov != null && ov.isLockValue() && ov.getValue() != null && !ov.getValue().isBlank()) {
            return ov.getValue().trim();
        }
        return fallback;
    }

    public static long stableSeed(String logicalAddr) {
        CRC32 crc = new CRC32();
        crc.update((logicalAddr == null ? "0" : logicalAddr).getBytes(StandardCharsets.UTF_8));
        return crc.getValue();
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static double round1(double v) { return Math.round(v * 10.0) / 10.0; }
    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
    private static double round3(double v) { return Math.round(v * 1000.0) / 1000.0; }
}
