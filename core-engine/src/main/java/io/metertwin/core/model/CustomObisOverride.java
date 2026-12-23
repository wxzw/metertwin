package io.metertwin.core.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CustomObisOverride {
    private String obis;
    private String name;

    @Builder.Default
    private int classId = 0;

    @Builder.Default
    private int attrIndex = 2;

    /** DLMS data type name, e.g. double_long_unsigned, long_unsigned, octet_string, raw_hex */
    private String dataType;

    /** Engineering value (for standard metrics) or literal string / hex */
    private String value;

    @Builder.Default
    private boolean lockValue = false;

    private Integer scaler;
    private Integer unit;

    @Builder.Default
    private ItemFaultMode faultMode = ItemFaultMode.NONE;

    @Builder.Default
    private long delayMs = 2500L;
}
