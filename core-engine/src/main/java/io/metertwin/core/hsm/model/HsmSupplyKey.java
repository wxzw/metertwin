package io.metertwin.core.hsm.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class HsmSupplyKey {
    private String id;
    private String sgc;
    private int krn;
    @Builder.Default
    private int eaCode = 7;
    private String vendingKeyHex;
    @Builder.Default
    private int baseDateYear = 2014;
    /** ACTIVE | EXPIRED */
    @Builder.Default
    private String status = "ACTIVE";
    private String remark;
    private long updatedAt;
}
