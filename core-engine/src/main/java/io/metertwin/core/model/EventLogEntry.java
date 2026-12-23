package io.metertwin.core.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EventLogEntry {
    private long id;
    private long timestampMs;
    private String logbookObis;
    private int eventCode;
    private String name;
    private String source;
    private boolean pushed;
    private String pushFormat;

    public EventLogEntry copy() {
        return EventLogEntry.builder()
                .id(id)
                .timestampMs(timestampMs)
                .logbookObis(logbookObis)
                .eventCode(eventCode)
                .name(name)
                .source(source)
                .pushed(pushed)
                .pushFormat(pushFormat)
                .build();
    }
}
