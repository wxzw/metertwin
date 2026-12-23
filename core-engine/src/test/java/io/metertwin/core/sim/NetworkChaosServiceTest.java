package io.metertwin.core.sim;

import io.metertwin.core.model.ConnectionStatus;
import io.metertwin.core.service.DcuTopologyService;
import io.metertwin.core.service.EventBroadcaster;
import io.metertwin.core.service.MeterManager;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

class NetworkChaosServiceTest {

    @Test
    void presetAndPinExemptionAndCsvExportWork() {
        MeterManager meterManager = Mockito.mock(MeterManager.class);
        DcuTopologyService dcuService = Mockito.mock(DcuTopologyService.class);
        EventBroadcaster broadcaster = Mockito.mock(EventBroadcaster.class);

        when(meterManager.listChaosTargets()).thenReturn(List.of(
                new MeterManager.ChaosMeterTarget("m1", "982700001", true, ConnectionStatus.ONLINE, false),
                new MeterManager.ChaosMeterTarget("m2", "982700002", true, ConnectionStatus.ONLINE, false),
                new MeterManager.ChaosMeterTarget("m3", "982700003", true, ConnectionStatus.OFFLINE, false)
        ));
        when(dcuService.listChaosTargets()).thenReturn(List.of(
                new DcuTopologyService.ChaosDcuTarget(
                        "d1", "982799001", true, ConnectionStatus.ONLINE, false,
                        List.of(new DcuTopologyService.ChaosPlcChildTarget("d1", "982799001", "982710001", true))
                )
        ));

        NetworkChaosService svc = new NetworkChaosService(meterManager, dcuService, broadcaster);

        // Apply URBAN_4G preset
        NetworkChaosService.NetworkChaosSnapshot snap = svc.applyPreset("URBAN_4G");
        assertTrue(snap.config().isEnabled());
        assertEquals("URBAN_4G", snap.config().getPreset());
        assertEquals(NetworkChaosService.DisconnectMode.ABRUPT_RST, snap.config().getDisconnectMode());
        assertEquals(5, snap.overall().total());
        assertEquals(1, snap.direct().manualOffline());
        assertTrue(snap.activeDevices().containsKey("982700003"));
        assertEquals("MANUAL_OFFLINE", snap.activeDevices().get("982700003").phase());

        // Toggle pin
        snap = svc.togglePin("982700001");
        assertTrue(snap.pinnedAddrs().contains("982700001"));

        // Run a tick and verify SLA accounting & CSV export
        svc.tick();
        String csv = svc.exportSlaReportCsv();
        assertTrue(csv.contains("LDN,DeviceType,ParentDCU,CurrentPhase,Pinned"));
        assertTrue(csv.contains("982700001"));
        assertTrue(csv.contains("982710001"));

        // Apply IDEAL preset disables chaos
        snap = svc.applyPreset("IDEAL");
        assertFalse(snap.config().isEnabled());
        assertEquals("IDEAL", snap.config().getPreset());
        svc.shutdown();
    }
}
