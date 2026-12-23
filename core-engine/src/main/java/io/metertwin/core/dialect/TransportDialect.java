package io.metertwin.core.dialect;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TransportDialect {
    @Builder.Default
    private FramingType framing = FramingType.DLMS_WRAPPER;

    @Builder.Default
    private DialectType loginType = DialectType.NONE;

    @Builder.Default
    private DialectType heartbeatType = DialectType.NONE;

    private String loginTemplate;
    private String heartbeatTemplate;

    public TransportDialect copy() {
        return TransportDialect.builder()
                .framing(framing != null ? framing : FramingType.DLMS_WRAPPER)
                .loginType(loginType != null ? loginType : DialectType.NONE)
                .heartbeatType(heartbeatType != null ? heartbeatType : DialectType.NONE)
                .loginTemplate(loginTemplate)
                .heartbeatTemplate(heartbeatTemplate)
                .build();
    }
}
