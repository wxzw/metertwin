package io.metertwin.core.hsm;

import io.metertwin.core.hsm.crypto.StsAmountCodec;
import io.metertwin.core.hsm.crypto.StsKeyDeriver;
import io.metertwin.core.hsm.crypto.StsTokenCodec;
import io.metertwin.core.hsm.model.HsmConfig;
import io.metertwin.core.hsm.model.StsDecodedToken;
import io.metertwin.core.hsm.service.VirtualHsmService;
import io.metertwin.core.model.EventPreset;
import io.metertwin.core.model.MeterPersona;
import io.metertwin.core.model.MeterSimSnapshot;
import io.metertwin.core.model.PrepayState;
import io.metertwin.core.model.VirtualMeterRuntime;
import io.metertwin.core.sim.MeterSimulationService;
import io.metertwin.core.sim.VirtualClockService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class VirtualStsHsmClosedLoopTests {

    @DynamicPropertySource
    static void configureTempDb(DynamicPropertyRegistry registry) throws Exception {
        Path tempDir = Files.createTempDirectory("metertwin-hsm-test-");
        registry.add("metertwin.data-dir", () -> tempDir.toAbsolutePath().toString());
    }

    @Autowired
    private VirtualHsmService hsmService;

    @Autowired
    private MeterSimulationService simService;

    @Autowired
    private VirtualClockService clockService;

    @Autowired
    private MockMvc mockMvc;

    @Test
    void sts16BitFloatAnd66BitTokenCryptoRoundTrip() {
        for (double units : new double[]{0.0, 0.1, 25.5, 100.0, 1638.3, 5200.0, 85000.0}) {
            int reg = StsAmountCodec.encodeUnitsTenths(units);
            double decoded = StsAmountCodec.decodeUnitsTenths(reg);
            assertEquals(units, decoded, units > 2000 ? 10.0 : 0.1);
        }

        byte[] dk = StsKeyDeriver.deriveDecoderKey("01234567890", "600727", "999999", 1, 1, 2, "A73B92C4E516D807", null);
        String tok = StsTokenCodec.generateCreditToken(dk, 0, 125.5, 6829100L, 7, false);
        assertEquals(20, tok.length());

        StsDecodedToken ok = StsTokenCodec.decodeToken(tok, dk, 2014);
        assertTrue(ok.isCrcValid());
        assertEquals("CREDIT", ok.getTokenType());
        assertEquals(125.5, ok.getTransferUnits(), 0.01);
        assertEquals(6829100L, ok.getTid());

        // Wrong key must fail CRC-16
        byte[] wrongDk = StsKeyDeriver.deriveDecoderKey("01234567890", "600727", "600727", 1, 1, 2, "3E94B6207AC815DF", null);
        StsDecodedToken bad = StsTokenCodec.decodeToken(tok, wrongDk, 2014);
        assertFalse(bad.isCrcValid());
    }

    @Test
    void vendingResetKeyChangeClearTamperClearCreditAndReplayClosedLoop() {
        String addr = "880000001";
        VirtualMeterRuntime rt = VirtualMeterRuntime.builder()
                .meterId("m-sts-1")
                .logicalAddr(addr)
                .relayClosed(true)
                .controlState(1)
                .build();

        // 1. Put meter in factory DDTK (KT=1) state -> perform Key Change Reset (DDTK -> DUTK SGC=999999/TI=2/KRN=2)
        simService.resetStsCryptoProfile(addr, "FACTORY_DDTK");
        simService.configurePrepayAndLimiter(addr, true, 10.0, 1.0, 5.0, true, false, 15.0);

        VirtualHsmService.KeyChangeResult kc = hsmService.generateKeyChange(
                "TEST", "local", addr,
                "999999", 1, 1, 1,
                "999999", 2, 2, 2,
                true, null);
        assertEquals(20, kc.kct1().length());
        assertEquals(20, kc.kct2().length());

        // Apply KCT2 then KCT1 out-of-order to verify two-step pairing robustness
        String m2 = simService.applyStsToken(addr, kc.kct2(), null, rt);
        assertTrue(m2.contains("KCT2"));
        String m1 = simService.applyStsToken(addr, kc.kct1(), null, rt);
        assertTrue(m1.contains("密钥重置完成"));

        PrepayState afterKc = simService.getPrepayState(addr);
        assertEquals(2, afterKc.getKeyType());
        assertEquals(2, afterKc.getKeyRevision());
        assertEquals(2, afterKc.getTariffIndex());

        // Old DDTK token must now be rejected by meter
        VirtualHsmService.CreditResult oldKeyTok = hsmService.generateCredit(
                "TEST", "local", addr, "999999", 1, 1, 1, 0, 50.0, null, null);
        assertThrows(IllegalArgumentException.class, () -> simService.applyStsToken(addr, oldKeyTok.token(), null, rt));

        // New key Credit Token must pass and add 100.00 (tariff=1.0)
        VirtualHsmService.CreditResult newKeyTok = hsmService.generateCredit(
                "TEST", "local", addr, "999999", 2, 2, 2, 0, 100.0, null, null);
        simService.applyStsToken(addr, newKeyTok.token(), null, rt);
        assertEquals(110.0, simService.getPrepayState(addr).getBalanceCurrency(), 0.05);

        // Replaying the exact same Credit Token must be blocked by TID anti-replay
        IllegalArgumentException replayEx = assertThrows(IllegalArgumentException.class,
                () -> simService.applyStsToken(addr, newKeyTok.token(), null, rt));
        assertTrue(replayEx.getMessage().contains("防重放"));

        // 2. Trigger Cover-Open Fraud -> relay trips & tamper latches -> recharge cannot close relay until Clear Tamper
        simService.triggerPresetEvent(addr, rt, EventPreset.METER_COVER_OPEN, null, null, null, true, false, null);
        assertFalse(rt.isRelayClosed());
        assertTrue(simService.getPrepayState(addr).isTamperLatched());

        VirtualHsmService.CreditResult topupWhileTamper = hsmService.generateCredit(
                "TEST", "local", addr, "999999", 2, 2, 2, 0, 20.0, null, null);
        simService.applyStsToken(addr, topupWhileTamper.token(), null, rt);
        assertFalse(rt.isRelayClosed(), "Relay must stay open while tamper is latched");

        VirtualHsmService.ManagementResult clearTamper = hsmService.generateManagement(
                "TEST", "local", addr, "999999", 2, 2, 2, "CLEAR_TAMPER", 0.0, null, null);
        simService.applyStsToken(addr, clearTamper.token(), null, rt);
        assertFalse(simService.getPrepayState(addr).isTamperLatched());
        assertTrue(rt.isRelayClosed(), "Relay should reclose once Clear Tamper token is applied");

        // 3. Clear Credit Reset -> balance drops to 0.00 and relay auto-disconnects
        VirtualHsmService.ManagementResult clearCredit = hsmService.generateManagement(
                "TEST", "local", addr, "999999", 2, 2, 2, "CLEAR_CREDIT", 0.0, null, null);
        simService.applyStsToken(addr, clearCredit.token(), null, rt);
        assertEquals(0.0, simService.getPrepayState(addr).getBalanceCurrency(), 0.001);
        assertFalse(rt.isRelayClosed());
    }

    @Test
    void personaConsumptionZeroBalancePushAlarmAndRelayOpenFreezeWork() {
        String addr = "880000002";
        VirtualMeterRuntime rt = VirtualMeterRuntime.builder()
                .meterId("m-sts-2")
                .logicalAddr(addr)
                .relayClosed(true)
                .controlState(1)
                .build();

        List<Integer> pushedAlarmCodes = new ArrayList<>();
        MeterSimulationService.AutoAlarmPushCallback prevCb = (a, lb, code, bit, sum) -> false;
        simService.setAutoAlarmPushCallback((a, lb, code, bit, sum) -> {
            if (addr.equals(a)) {
                pushedAlarmCodes.add(code);
            }
            return true;
        });

        try {
            clockService.configure(1.0, false, 0L);
            simService.setPersona(addr, MeterPersona.INDUSTRIAL);
            simService.resetStsCryptoProfile(addr, "DEFAULT_DUTK");
            simService.configurePrepayAndLimiter(addr, true, 12.0, 2.0, 8.0, true, false, 500.0);
            // Initialize baseline energy reading
            simService.getSnapshot(addr, rt);

            // Jump +1 day so Industrial persona consumes > 6 kWh (cost > 12.00 -> crosses 8.00 warning AND hits <= 0.00)
            clockService.jump("+1d");
            simService.tickPrepayAndLimiter(addr, rt);

            assertFalse(rt.isRelayClosed(), "Meter must auto-disconnect when balance hits zero");
            assertTrue(pushedAlarmCodes.contains(72), "Zero-balance disconnect alarm (code=72) must be actively pushed");

            // Record frozen energy reading at the moment of trip
            MeterSimSnapshot atTrip = simService.getSnapshot(addr, rt);
            double frozenKwh = atTrip.getImpActiveTotal();
            assertEquals(0.0, atTrip.getActivePowerTotal(), 0.001);

            // Advance another +30 days while disconnected -> energy reading MUST NOT walk while relay is open!
            clockService.jump("+30d");
            MeterSimSnapshot after30dBlackout = simService.getSnapshot(addr, rt);
            assertEquals(frozenKwh, after30dBlackout.getImpActiveTotal(), 0.01,
                    "Cumulative kWh must remain frozen while disconnected");

            // Recharge via Virtual HSM -> relay recloses and balance is NOT eaten by the 30-day blackout duration
            VirtualHsmService.CreditResult recharge = hsmService.generateCredit(
                    "TEST", "local", addr, "999999", 1, 1, 2, 0, 100.0, null, null);
            simService.applyStsToken(addr, recharge.token(), null, rt);
            assertTrue(rt.isRelayClosed());
            MeterSimSnapshot afterReconnect = simService.getSnapshot(addr, rt);
            assertTrue(afterReconnect.getPrepay().getBalanceCurrency() > 150.0,
                    "Recharged balance must be preserved upon reconnection without blackout phantom deduction");
        } finally {
            clockService.configure(1.0, false, 0L);
            simService.setAutoAlarmPushCallback(prevCb);
        }
    }

    @Test
    void tcpPrismSts600ServerAndRestEndpointsWork() throws Exception {
        // Bind ephemeral TCP port for test isolation
        HsmConfig patch = HsmConfig.builder()
                .tcpEnabled(true)
                .tcpHost("127.0.0.1")
                .tcpPort(0)
                .framingMode("AUTO")
                .defaultIin("600727")
                .defaultBaseYear(2014)
                .ddtkHex("5A5A5A5A5A5A5A5A")
                .faultMode("NORMAL")
                .build();
        Map<String, Object> snap = hsmService.updateConfig(patch);
        int port = ((Number) snap.get("boundPort")).intValue();
        assertTrue(port > 0);

        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(3000);
            OutputStream out = socket.getOutputStream();
            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));

            out.write("SM?\r\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
            String smReply = reader.readLine();
            assertTrue(smReply.startsWith("SM:00,OK"));

            out.write("TR,100000001,999999,01,1,2,0,80.0\r\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
            String trReply = reader.readLine();
            assertTrue(trReply.startsWith("TR:00,"));
            String tok20 = trReply.split(",")[1];
            assertEquals(20, tok20.length());

            // Verify REST reverse decoder recognizes the TCP-generated token
            mockMvc.perform(post("/api/hsm/v1/tokens/decode")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"drn\":\"100000001\",\"token\":\"" + tok20 + "\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.valid").value(true))
                    .andExpect(jsonPath("$.decoded.tokenType").value("CREDIT"))
                    .andExpect(jsonPath("$.decoded.transferUnits").value(80.0));
        }

        mockMvc.perform(get("/api/hsm/v1/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tcpRunning").value(true));
    }
}
