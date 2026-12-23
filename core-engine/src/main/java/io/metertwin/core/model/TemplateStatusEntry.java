package io.metertwin.core.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TemplateStatusEntry {
    private String key;
    private String label;
    private String obis;
    private boolean configured;
    private boolean requiredInStrict;
    private long updatedAtMs;
    private String detail;

    public TemplateStatusEntry copy() {
        return new TemplateStatusEntry(key, label, obis, configured, requiredInStrict, updatedAtMs, detail);
    }
}
