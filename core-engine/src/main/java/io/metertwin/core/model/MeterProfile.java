package io.metertwin.core.model;

import io.metertwin.core.spi.ProtocolFamily;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MeterProfile {
    private String templateId;
    private String name;
    private String description;

    @Builder.Default
    private ProtocolFamily protocolFamily = ProtocolFamily.DLMS_COSEM;

    @Builder.Default
    private LoginMode loginMode = LoginMode.DLMS_STANDARD;

    @Builder.Default
    private AuthLevel authLevel = AuthLevel.LLS;

    @Builder.Default
    private int clientSap = 1;

    @Builder.Default
    private int serverSap = 1;

    @Builder.Default
    private int publicClientSap = 16;

    @Builder.Default
    private String llsPassword = "12345678";

    @Builder.Default
    private boolean permissiveAuth = true;

    @Builder.Default
    private boolean permissiveSap = true;

    @Builder.Default
    private String serverSystemTitle = "4D54574E30303031";

    @Builder.Default
    private String blockCipherKey = "000102030405060708090A0B0C0D0E0F";

    @Builder.Default
    private String authenticationKey = "D0D1D2D3D4D5D6D7D8D9DADBDCDDDEDF";

    @Builder.Default
    private int maxPduSize = 1024;

    @Builder.Default
    private int heartbeatIntervalSec = 30;

    @Builder.Default
    private boolean autoReconnect = true;

    private String customLoginHex;
    private String customHeartbeatHex;

    public MeterProfile copy() {
        return MeterProfile.builder()
                .templateId(templateId)
                .name(name)
                .description(description)
                .protocolFamily(protocolFamily != null ? protocolFamily : ProtocolFamily.DLMS_COSEM)
                .loginMode(loginMode)
                .authLevel(authLevel)
                .clientSap(clientSap)
                .serverSap(serverSap)
                .publicClientSap(publicClientSap)
                .llsPassword(llsPassword)
                .permissiveAuth(permissiveAuth)
                .permissiveSap(permissiveSap)
                .serverSystemTitle(serverSystemTitle)
                .blockCipherKey(blockCipherKey)
                .authenticationKey(authenticationKey)
                .maxPduSize(maxPduSize)
                .heartbeatIntervalSec(heartbeatIntervalSec)
                .autoReconnect(autoReconnect)
                .customLoginHex(customLoginHex)
                .customHeartbeatHex(customHeartbeatHex)
                .build();
    }
}
