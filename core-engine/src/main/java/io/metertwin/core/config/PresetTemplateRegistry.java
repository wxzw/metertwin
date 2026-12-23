package io.metertwin.core.config;

import io.metertwin.core.model.AuthLevel;
import io.metertwin.core.model.LoginMode;
import io.metertwin.core.model.MeterProfile;
import io.metertwin.core.spi.ProtocolFamily;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

@Component
public class PresetTemplateRegistry {

    private final Map<String, MeterProfile> templates = new LinkedHashMap<>();

    public PresetTemplateRegistry() {
        register(MeterProfile.builder()
                .templateId("STD_NONE")
                .name("Standard DLMS Meter (No Auth)")
                .description("DLMS/COSEM Wrapper (IEC 62056-47) with no authentication; fastest setup for local polling")
                .protocolFamily(ProtocolFamily.DLMS_COSEM)
                .loginMode(LoginMode.NONE)
                .authLevel(AuthLevel.NONE)
                .clientSap(1)
                .serverSap(1)
                .publicClientSap(16)
                .llsPassword("")
                .permissiveAuth(false)
                .permissiveSap(true)
                .maxPduSize(1024)
                .heartbeatIntervalSec(30)
                .autoReconnect(true)
                .build());

        register(MeterProfile.builder()
                .templateId("STD_LLS")
                .name("Standard DLMS Meter (LLS)")
                .description("DLMS/COSEM Wrapper (IEC 62056-47) with Low-Level Security password authentication")
                .protocolFamily(ProtocolFamily.DLMS_COSEM)
                .loginMode(LoginMode.DLMS_STANDARD)
                .authLevel(AuthLevel.LLS)
                .clientSap(1)
                .serverSap(1)
                .publicClientSap(16)
                .llsPassword("12345678")
                .permissiveAuth(true)
                .permissiveSap(true)
                .maxPduSize(1024)
                .heartbeatIntervalSec(30)
                .autoReconnect(true)
                .build());

        register(MeterProfile.builder()
                .templateId("STD_HLS")
                .name("Standard DLMS Meter (HLS-GMAC)")
                .description("DLMS/COSEM Wrapper with Security Suite 0 AES-GCM-128 mutual auth (Public SAP 16 + Mgmt SAP 1)")
                .protocolFamily(ProtocolFamily.DLMS_COSEM)
                .loginMode(LoginMode.DLMS_STANDARD)
                .authLevel(AuthLevel.HLS_GMAC)
                .clientSap(1)
                .serverSap(1)
                .publicClientSap(16)
                .llsPassword("")
                .permissiveAuth(false)
                .permissiveSap(true)
                .serverSystemTitle("4D54574E30303031")
                .blockCipherKey("000102030405060708090A0B0C0D0E0F")
                .authenticationKey("D0D1D2D3D4D5D6D7D8D9DADBDCDDDEDF")
                .maxPduSize(1024)
                .heartbeatIntervalSec(30)
                .autoReconnect(true)
                .build());

        register(MeterProfile.builder()
                .templateId("ASCII_GPRS")
                .name("DLMS Meter (ASCII Login/Heartbeat)")
                .description("DLMS/COSEM Wrapper with customizable ASCII login/heartbeat templates (LOGIN:{ADDR}\\r\\n)")
                .protocolFamily(ProtocolFamily.DLMS_COSEM)
                .loginMode(LoginMode.ASCII_TEXT)
                .authLevel(AuthLevel.LLS)
                .clientSap(1)
                .serverSap(1)
                .publicClientSap(16)
                .llsPassword("12345678")
                .permissiveAuth(true)
                .permissiveSap(true)
                .maxPduSize(1024)
                .heartbeatIntervalSec(30)
                .autoReconnect(true)
                .build());

        register(MeterProfile.builder()
                .templateId("EDMI_MINI_E")
                .name("EDMI Mini-E · Mk10A (TCP)")
                .description("EDMI Mini-E command protocol session supporting login, serial read (F002) and relay status (F059)")
                .protocolFamily(ProtocolFamily.EDMI_CMD)
                .loginMode(LoginMode.EDMI_MINI_E)
                .authLevel(AuthLevel.NONE)
                .llsPassword("12345678")
                .permissiveAuth(false)
                .autoReconnect(false)
                .build());
    }

    private void register(MeterProfile profile) {
        templates.put(profile.getTemplateId(), profile);
    }

    public Collection<MeterProfile> listAll() {
        return Collections.unmodifiableCollection(templates.values());
    }

    public Optional<MeterProfile> findById(String templateId) {
        return Optional.ofNullable(templates.get(templateId)).map(MeterProfile::copy);
    }

    public MeterProfile getOrDefault(String templateId) {
        return findById(templateId).orElseGet(() -> templates.get("STD_LLS").copy());
    }
}
