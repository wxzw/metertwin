package io.metertwin.core.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MeterSimSnapshot {
    private String logicalAddr;
    private MeterPersona persona;
    private String personaLabel;
    private String personaSummary;
    private int phases;
    private WorkingCondition condition;
    private String conditionLabel;
    private boolean autoMockUnknown;
    private boolean stringAsVisible;
    private boolean lpGapEnabled;
    private boolean requireTemplateConfig;
    private int lpGapStartHour;
    private int lpGapEndHour;
    private int eventCount;
    private Map<String, String> writtenValues;
    private List<TemplateStatusEntry> templateStatuses;
    private String icFaultMode;
    private ImageTransferState imageTransfer;
    private PrepayState prepay;

    // 1. Energy (kWh / kvarh / kVAh)
    private double impActiveTotal;
    private double impActiveT1;
    private double impActiveT2;
    private double impActiveT3;
    private double impActiveT4;
    private double expActiveTotal;
    private double impReactiveTotal;
    private double expReactiveTotal;
    private double apparentTotal;

    // 2. Instantaneous (V / A / kW / kvar / kVA / Hz)
    private double voltageL1;
    private double voltageL2;
    private double voltageL3;
    private double currentL1;
    private double currentL2;
    private double currentL3;
    private double neutralCurrent;
    private double activePowerTotal;
    private double activePowerL1;
    private double activePowerL2;
    private double activePowerL3;
    private double reactivePowerTotal;
    private double apparentPowerTotal;
    private double powerFactor;
    private double frequency;

    // 3. Max Demand (kW / kvar)
    private double maxDemandActive;
    private String maxDemandActiveTime;
    private double maxDemandReactive;

    // 4. Device / Firmware / Status
    private String bootFirmware;
    private String activeFirmware;
    private double batteryVoltage;
    private int signalStrength;
    private long errorRegister;
    private long alarmRegister;

    // 5. Visual & Overrides
    private double[] hourlyCurve;
    private int activeItemFaultCount;
    private Map<String, CustomObisOverride> overrides;
    private List<ObisReadRecord> recentReads;

    public record ObisReadRecord(
            long timestamp,
            String timeStr,
            String obis,
            int classId,
            int attrIndex,
            String name,
            String resultText,
            boolean ok,
            boolean autoMocked
    ) {}
}
