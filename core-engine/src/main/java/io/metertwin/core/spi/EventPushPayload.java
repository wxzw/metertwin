package io.metertwin.core.spi;

import java.util.Date;

public record EventPushPayload(
        String logicalAddr,
        String format,
        String logbookObis,
        int eventCode,
        long alarmDesc1,
        long alarmDesc2,
        long alarmDesc3,
        Date eventDate,
        long invocationCounter
) {}
