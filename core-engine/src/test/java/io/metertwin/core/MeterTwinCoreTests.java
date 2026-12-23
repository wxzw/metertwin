package io.metertwin.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.metertwin.core.catalog.AnsiC12CatalogProvider;
import io.metertwin.core.catalog.DlmsCatalogProvider;
import io.metertwin.core.catalog.EdmiCatalogProvider;
import io.metertwin.core.model.VirtualMeterRuntime;
import io.metertwin.core.protocol.dlms.DlmsGatewayRouter;
import io.metertwin.core.protocol.edmi.EdmiMiniESession;
import io.metertwin.core.sim.DlmsFrameDecoderService;
import io.metertwin.core.sim.ObisCatalogService;
import io.metertwin.core.spi.CatalogItem;
import io.metertwin.core.spi.CodeBreakdown;
import io.metertwin.core.spi.ProtocolFamily;
import io.metertwin.core.spi.ProtocolSession;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class MeterTwinCoreTests {

    @DynamicPropertySource
    static void configureTempSqlite(DynamicPropertyRegistry registry) throws Exception {
        Path tempDir = Files.createTempDirectory("metertwin-test-");
        registry.add("metertwin.data-dir", () -> tempDir.toAbsolutePath().toString());
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void dlmsHexRecognitionAndDecoderRoundTrip() {
        ObisCatalogService obisSvc = new ObisCatalogService();
        DlmsCatalogProvider provider = new DlmsCatalogProvider(obisSvc, objectMapper);

        assertEquals("1.0.1.8.0.255", DlmsCatalogProvider.recognizeHexObis("01 00 01 08 00 FF").orElseThrow());
        CodeBreakdown breakdown = provider.explainCode("1-0:1.8.0*255").orElseThrow();
        assertEquals("01 00 01 08 00 FF", breakdown.hexCode());
        assertEquals(6, breakdown.segments().size());

        CatalogItem item = provider.builtInItems().stream()
                .filter(i -> "1.0.1.8.0.255".equals(i.code()))
                .findFirst().orElseThrow();
        String frameHex = provider.buildSampleReadFrameHex(item, null).orElseThrow();

        DlmsFrameDecoderService decoder = new DlmsFrameDecoderService();
        DlmsFrameDecoderService.DecodeResult decoded = decoder.decode(frameHex, null);
        assertTrue(decoded.ok());
        assertEquals("GetRequest", decoded.frameType());
        assertTrue(decoded.obisList().contains("1.0.1.8.0.255"));
    }

    @Test
    void edmiAndAnsiProvidersWork() {
        VirtualMeterRuntime rt = VirtualMeterRuntime.builder()
                .meterId("m-edmi")
                .logicalAddr("10000099")
                .relayClosed(true)
                .build();
        EdmiMiniESession session = new EdmiMiniESession(rt);

        byte[] loginReply = session.processFrame(new byte[]{0x01, 'L', 0x01});
        assertNotNull(loginReply);
        assertTrue(session.isLoggedIn());

        byte[] serialReply = session.processFrame(new byte[]{0x02, 'R', (byte) 0xF0, 0x02});
        assertTrue(new String(serialReply, StandardCharsets.US_ASCII).contains("10000099"));

        EdmiCatalogProvider edmiCat = new EdmiCatalogProvider(objectMapper);
        assertTrue(edmiCat.explainCode("0xF059").isPresent());

        AnsiC12CatalogProvider ansiCat = new AnsiC12CatalogProvider(objectMapper);
        assertTrue(ansiCat.explainCode("ST-023").isPresent());
        assertTrue(ansiCat.builtInItems().size() >= 6);
    }

    @Test
    void dcuGatewayRouterWrapsTransparentChildExchange() {
        ProtocolSession stubLocal = new ProtocolSession() {
            @Override public ProtocolFamily protocol() { return ProtocolFamily.DLMS_COSEM; }
            @Override public void resetSession() {}
            @Override public byte[] processFrame(byte[] frame) {
                return new byte[]{0, 1, 0, 1, 0, 1, 0, 2, (byte) 0xC4, 0x01};
            }
        };
        ProtocolSession stubChild = new ProtocolSession() {
            @Override public ProtocolFamily protocol() { return ProtocolFamily.DLMS_COSEM; }
            @Override public void resetSession() {}
            @Override public byte[] processFrame(byte[] frame) {
                return new byte[]{0, 1, 0, 1, 0, 1, 0, 3, (byte) 0xC4, 0x01, 0x2A};
            }
        };

        DlmsGatewayRouter router = new DlmsGatewayRouter(stubLocal, Map.of("MTR01", stubChild), (a, m) -> {});
        byte[] addrBytes = "MTR01".getBytes(StandardCharsets.US_ASCII);
        byte[] innerApdu = new byte[]{(byte) 0xC0, 0x01, (byte) 0xC1};
        int payloadLen = 3 + addrBytes.length + innerApdu.length;
        byte[] gwReq = ByteBuffer.allocate(8 + payloadLen)
                .putShort((short) 1).putShort((short) 1).putShort((short) 1).putShort((short) payloadLen)
                .put((byte) 0xE6).put((byte) 1).put((byte) addrBytes.length).put(addrBytes).put(innerApdu)
                .array();

        byte[] gwRes = router.processFrame(gwReq);
        assertNotNull(gwRes);
        assertEquals((byte) 0xE7, gwRes[8]);
    }

    @Test
    void explorerImporterAndBundleEndpointsWork() throws Exception {
        mockMvc.perform(get("/api/system/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.dcus").value(1));

        mockMvc.perform(get("/api/explorer/search")
                        .param("q", "01 00 01 08 00 FF")
                        .param("meterAddr", "100000001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hexRecognizedAs").value("1.0.1.8.0.255"))
                .andExpect(jsonPath("$.items[0].code").value("1.0.1.8.0.255"))
                .andExpect(jsonPath("$.liveValues['1.0.1.8.0.255']").exists());

        mockMvc.perform(get("/api/explorer/classes/70"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("DisconnectControl"));

        String csvReq = """
                {
                  "csvText": "logical_addr,name,template_id,persona,base_kwh\\n300000001,CSV Demo Meter,STD_NONE,COMMERCIAL,512.50"
                }
                """;
        mockMvc.perform(post("/api/import/csv/preview")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(csvReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.toCreate").value(1));

        mockMvc.perform(post("/api/import/csv/commit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(csvReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(1));

        mockMvc.perform(get("/api/workspace/bundle"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.schemaVersion").value("metertwin-bundle/v1"));
    }
}
