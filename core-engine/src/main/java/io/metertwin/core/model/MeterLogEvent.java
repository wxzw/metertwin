package io.metertwin.core.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MeterLogEvent {
    private String id;
    private long timestamp;
    private String timeStr;
    private String meterId;
    private String logicalAddr;
    /** UP (meter -> HES), DOWN (HES -> meter), SYS */
    private String direction;
    /** INFO, SUCCESS, WARN, ERROR */
    private String level;
    private String icon;
    private String summary;
    private String hex;
}
