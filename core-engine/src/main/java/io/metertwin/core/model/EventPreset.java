package io.metertwin.core.model;

import lombok.Getter;

/**
 * Standard DLMS event presets aligned with DLMS/COSEM event categories & logbooks.
 */
@Getter
public enum EventPreset {
    METER_COVER_OPEN(44, "开表盖告警", "0.0.99.98.1.255", 0x00000100L, 0x00002000L, 0x00000000L, "FRAUD", null),
    TERMINAL_COVER_OPEN(40, "开端钮盖告警", "0.0.99.98.1.255", 0x00000200L, 0x00002000L, 0x00000000L, "FRAUD", null),
    MAGNETIC_FIELD(42, "强磁场干扰", "0.0.99.98.1.255", 0x00000400L, 0x00002000L, 0x00000000L, "FRAUD", null),
    POWER_DOWN(1, "电表失电 / 掉电", "0.0.99.98.0.255", 0x00000001L, 0x00000000L, 0x00000001L, "POWER", null),
    POWER_UP(2, "电表复电 / 上电", "0.0.99.98.0.255", 0x00000000L, 0x00000000L, 0x00000002L, "POWER", null),
    BATTERY_LOW(8, "电池欠压", "0.0.99.98.0.255", 0x00000008L, 0x00000002L, 0x00000000L, "POWER", null),
    OVER_VOLTAGE_L1(79, "A相过压", "0.0.99.98.4.255", 0x00000010L, 0x00000000L, 0x00004000L, "PQ", WorkingCondition.OVERVOLT),
    UNDER_VOLTAGE_L1(76, "A相欠压", "0.0.99.98.4.255", 0x00000020L, 0x00000000L, 0x00004000L, "PQ", WorkingCondition.UNDERVOLT),
    MISSING_VOLTAGE_L1(82, "A相失压", "0.0.99.98.4.255", 0x00000040L, 0x00000000L, 0x00000004L, "PQ", WorkingCondition.LOSS_VOLTAGE),
    CURRENT_REVERSAL(91, "电流反向", "0.0.99.98.4.255", 0x00000080L, 0x00000000L, 0x00000400L, "PQ", WorkingCondition.REVERSE);

    private final int eventCode;
    private final String label;
    private final String logbookObis;
    private final long alarmBit;
    private final long alarmDesc1;
    private final long alarmDesc2;
    private final String category;
    private final WorkingCondition linkedCondition;

    EventPreset(int eventCode, String label, String logbookObis, long alarmBit,
                long alarmDesc1, long alarmDesc2,
                String category, WorkingCondition linkedCondition) {
        this.eventCode = eventCode;
        this.label = label;
        this.logbookObis = logbookObis;
        this.alarmBit = alarmBit;
        this.alarmDesc1 = alarmDesc1;
        this.alarmDesc2 = alarmDesc2;
        this.category = category;
        this.linkedCondition = linkedCondition;
    }
}
