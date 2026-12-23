package io.metertwin.core.catalog;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.metertwin.core.dialect.TransportDialectCodec;
import io.metertwin.core.model.MeterProfile;
import io.metertwin.core.protocol.edmi.EdmiMiniESession;
import io.metertwin.core.spi.CatalogItem;
import io.metertwin.core.spi.CodeBreakdown;
import io.metertwin.core.spi.ProtocolCatalogProvider;
import io.metertwin.core.spi.ProtocolFamily;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

@Component
public class EdmiCatalogProvider implements ProtocolCatalogProvider {

    private final List<CatalogItem> builtIn;

    public EdmiCatalogProvider(ObjectMapper mapper) {
        this.builtIn = loadJson(mapper);
    }

    private static List<CatalogItem> loadJson(ObjectMapper mapper) {
        try (InputStream in = new ClassPathResource("catalogs/edmi-registers.json").getInputStream()) {
            return List.copyOf(mapper.readValue(in, new TypeReference<List<CatalogItem>>() {}));
        } catch (Exception e) {
            return List.of();
        }
    }

    @Override
    public ProtocolFamily protocol() {
        return ProtocolFamily.EDMI_CMD;
    }

    @Override
    public List<CatalogItem> builtInItems() {
        return builtIn;
    }

    @Override
    public Optional<CodeBreakdown> explainCode(String rawInput) {
        if (rawInput == null || rawInput.isBlank()) return Optional.empty();
        String cleaned = rawInput.trim().toUpperCase(Locale.ROOT).replace("0X", "").replace(" ", "");
        if (!cleaned.matches("[0-9A-F]{4}")) return Optional.empty();
        String hi = cleaned.substring(0, 2);
        String lo = cleaned.substring(2, 4);
        String bankZh = switch (hi) {
            case "F0" -> "系统与硬件状态寄存器页 (0xF0xx)";
            case "FF" -> "Mini-E 主动上报扩展页 (0xFFxx)";
            default -> "寄存器页 0x" + hi;
        };
        return Optional.of(new CodeBreakdown(
                ProtocolFamily.EDMI_CMD,
                cleaned,
                "0x" + cleaned,
                hi + " " + lo,
                "EDMI 16-bit 寄存器 · " + bankZh,
                "EDMI 16-bit register 0x" + cleaned,
                true,
                List.of(
                        new CodeBreakdown.Segment("PAGE", "0x" + hi, "寄存器页", "Register Page", bankZh, "Page 0x" + hi),
                        new CodeBreakdown.Segment("INDEX", "0x" + lo, "页内偏移", "Register Offset", "偏移 0x" + lo, "Offset 0x" + lo)
                )
        ));
    }

    @Override
    public Optional<String> buildSampleReadFrameHex(CatalogItem item, MeterProfile profile) {
        if (item == null || item.code() == null) return Optional.empty();
        String cleaned = item.code().trim().toUpperCase(Locale.ROOT).replace("0X", "").replace(" ", "");
        if (!cleaned.matches("[0-9A-F]{4}")) return Optional.empty();
        int reg = Integer.parseInt(cleaned, 16);
        byte[] frame = EdmiMiniESession.crc(new byte[]{
                0x01, (byte) 'R', (byte) ((reg >>> 8) & 0xFF), (byte) (reg & 0xFF)
        });
        return Optional.of(TransportDialectCodec.toSpacedHex(frame));
    }
}
