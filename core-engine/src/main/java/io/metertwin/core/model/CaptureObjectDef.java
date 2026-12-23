package io.metertwin.core.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Serializable DLMS Class 7 capture_objects entry: (classId, logicalName, attributeIndex, dataIndex).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CaptureObjectDef {
    private int classId;
    private String obis;
    @Builder.Default
    private int attrIndex = 2;
    @Builder.Default
    private int dataIndex = 0;

    public CaptureObjectDef copy() {
        return new CaptureObjectDef(classId, obis, attrIndex, dataIndex);
    }
}
