package io.metertwin.core.hsm.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class HsmConfig {
    @Builder.Default
    private String id = "default";
    @Builder.Default
    private boolean tcpEnabled = true;
    @Builder.Default
    private String tcpHost = "0.0.0.0";
    @Builder.Default
    private int tcpPort = 9060;
    /** AUTO | CRLF | STX_ETX_LRC | LEN_PREFIX_2B */
    @Builder.Default
    private String framingMode = "AUTO";
    @Builder.Default
    private String defaultIin = "600727";
    @Builder.Default
    private int defaultBaseYear = 2014;
    @Builder.Default
    private String ddtkHex = "5A5A5A5A5A5A5A5A";
    /** NORMAL | TIMEOUT | UNKNOWN_SGC | KRN_EXPIRED | CORRUPT_CRC | DUPLICATE_TID */
    @Builder.Default
    private String faultMode = "NORMAL";
    @Builder.Default
    private long updatedAt = System.currentTimeMillis();
}
