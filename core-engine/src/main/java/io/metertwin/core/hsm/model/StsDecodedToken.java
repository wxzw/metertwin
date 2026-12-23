package io.metertwin.core.hsm.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StsDecodedToken {
    private String rawDigits;
    private String formattedToken;
    private int tokenClass;
    private int subClass;
    /** CREDIT | CLEAR_CREDIT | CLEAR_TAMPER | SET_MAX_POWER | KEY_CHANGE_1 | KEY_CHANGE_2 | METER_TEST | UNKNOWN */
    private String tokenType;
    private String typeLabel;
    private boolean crcValid;
    private String expectedCrcHex;
    private String actualCrcHex;
    private int rnd;
    private long tid;
    private String tidUtcTime;
    private double transferUnits;

    // Key change specific fields
    private Boolean rolloverTid;
    private Integer newKt;
    private Integer newKrn;
    private Integer newTi;
    private String keyHalfHex;

    // Diagnostic matched key metadata
    private String matchedSgc;
    private Integer matchedTi;
    private Integer matchedKrn;
    private Integer matchedKt;
    private String matchedDecoderKeyHex;
}
