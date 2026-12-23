package io.metertwin.core.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MeterSimState {
    @Builder.Default
    private MeterPersona persona = MeterPersona.RESIDENTIAL;

    @Builder.Default
    private WorkingCondition condition = WorkingCondition.NORMAL;

    @Builder.Default
    private double energyOffsetKwh = 0.0;

    @Builder.Default
    private double reverseEnergyOffsetKwh = 0.0;

    @Builder.Default
    private int reverseStepCount = 0;

    private Long pausedAnchorEpochSec;

    /** Epoch second when relay transitioned to open (disconnected), freezing energy walking while powerless. */
    private Long relayOpenAnchorEpochSec;

    /** Cumulative duration (seconds) spent in disconnected relay-open state. */
    @Builder.Default
    private long accumulatedRelayOpenSec = 0L;

    @Builder.Default
    private boolean autoMockUnknown = true;

    @Builder.Default
    private boolean stringAsVisible = true;

    @Builder.Default
    private boolean lpGapEnabled = false;

    @Builder.Default
    private boolean requireTemplateConfig = false;

    @Builder.Default
    private int lpGapStartHour = 2;

    @Builder.Default
    private int lpGapEndHour = 4;

    @Builder.Default
    private long manualAlarmMask = 0L;

    @Builder.Default
    private boolean eventsSeeded = false;

    @Builder.Default
    private Map<String, Long> profilePeriods = new LinkedHashMap<>();

    @Builder.Default
    private Map<String, List<CaptureObjectDef>> profileCaptureObjects = new LinkedHashMap<>();

    @Builder.Default
    private Set<String> configuredCaptureProfiles = new LinkedHashSet<>();

    @Builder.Default
    private Set<String> configuredPeriodProfiles = new LinkedHashSet<>();

    @Builder.Default
    private Map<String, TemplateStatusEntry> templateStatuses = new LinkedHashMap<>();

    @Builder.Default
    private Map<String, String> writtenValues = new LinkedHashMap<>();

    @Builder.Default
    private List<EventLogEntry> events = new ArrayList<>();

    @Builder.Default
    private Map<String, CustomObisOverride> overrides = new LinkedHashMap<>();

    /** IC fault simulation mode: NORMAL, FREEZE_IC, JUMP_BACK, CORRUPT_AUTH */
    @Builder.Default
    private String icFaultMode = "NORMAL";

    @Builder.Default
    private ImageTransferState imageTransfer = new ImageTransferState();

    @Builder.Default
    private PrepayState prepay = new PrepayState();

    public MeterSimState copy() {
        Map<String, CustomObisOverride> cloned = new LinkedHashMap<>();
        if (overrides != null) {
            overrides.forEach((k, v) -> {
                if (v != null) {
                    cloned.put(k, CustomObisOverride.builder()
                            .obis(v.getObis()).name(v.getName()).classId(v.getClassId())
                            .attrIndex(v.getAttrIndex()).dataType(v.getDataType())
                            .value(v.getValue()).lockValue(v.isLockValue())
                            .scaler(v.getScaler()).unit(v.getUnit())
                            .faultMode(v.getFaultMode()).delayMs(v.getDelayMs())
                            .build());
                }
            });
        }
        Map<String, Long> clonedPeriods = new LinkedHashMap<>();
        if (profilePeriods != null) {
            clonedPeriods.putAll(profilePeriods);
        }
        Map<String, List<CaptureObjectDef>> clonedCaptures = new LinkedHashMap<>();
        if (profileCaptureObjects != null) {
            profileCaptureObjects.forEach((k, list) -> {
                if (list != null) {
                    clonedCaptures.put(k, list.stream().map(CaptureObjectDef::copy).toList());
                }
            });
        }
        Set<String> clonedCapProf = new LinkedHashSet<>();
        if (configuredCaptureProfiles != null) clonedCapProf.addAll(configuredCaptureProfiles);
        Set<String> clonedPrdProf = new LinkedHashSet<>();
        if (configuredPeriodProfiles != null) clonedPrdProf.addAll(configuredPeriodProfiles);
        Map<String, TemplateStatusEntry> clonedTplStatuses = new LinkedHashMap<>();
        if (templateStatuses != null) {
            templateStatuses.forEach((k, v) -> {
                if (v != null) clonedTplStatuses.put(k, v.copy());
            });
        }
        Map<String, String> clonedWrites = new LinkedHashMap<>();
        if (writtenValues != null) {
            clonedWrites.putAll(writtenValues);
        }
        List<EventLogEntry> clonedEvents = new ArrayList<>();
        if (events != null) {
            for (EventLogEntry e : events) {
                if (e != null) clonedEvents.add(e.copy());
            }
        }
        return MeterSimState.builder()
                .persona(persona != null ? persona : MeterPersona.RESIDENTIAL)
                .condition(condition != null ? condition : WorkingCondition.NORMAL)
                .energyOffsetKwh(energyOffsetKwh)
                .reverseEnergyOffsetKwh(reverseEnergyOffsetKwh)
                .reverseStepCount(reverseStepCount)
                .pausedAnchorEpochSec(pausedAnchorEpochSec)
                .relayOpenAnchorEpochSec(relayOpenAnchorEpochSec)
                .accumulatedRelayOpenSec(accumulatedRelayOpenSec)
                .autoMockUnknown(autoMockUnknown)
                .stringAsVisible(stringAsVisible)
                .lpGapEnabled(lpGapEnabled)
                .requireTemplateConfig(requireTemplateConfig)
                .lpGapStartHour(lpGapStartHour)
                .lpGapEndHour(lpGapEndHour)
                .manualAlarmMask(manualAlarmMask)
                .eventsSeeded(eventsSeeded)
                .profilePeriods(clonedPeriods)
                .profileCaptureObjects(clonedCaptures)
                .configuredCaptureProfiles(clonedCapProf)
                .configuredPeriodProfiles(clonedPrdProf)
                .templateStatuses(clonedTplStatuses)
                .writtenValues(clonedWrites)
                .events(clonedEvents)
                .overrides(cloned)
                .icFaultMode(icFaultMode != null ? icFaultMode : "NORMAL")
                .imageTransfer(imageTransfer != null ? imageTransfer.copy() : new ImageTransferState())
                .prepay(prepay != null ? prepay.copy() : new PrepayState())
                .build();
    }
}
