package io.metertwin.core.hsm.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class HsmAuditEntry {
    private long id;
    private long tsMs;
    private String timeStr;
    /** TCP_HSM | HTTP_API | WEB_UI */
    private String source;
    private String remoteAddr;
    private String cmdType;
    private String drn;
    private String reqSummary;
    private String rawRequest;
    private String resultCode;
    private String tokensOut;
    private long latencyMs;
}
