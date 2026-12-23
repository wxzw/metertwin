package io.metertwin.core.catalog;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.metertwin.core.dialect.TransportDialectCodec;
import io.metertwin.core.model.MeterProfile;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class AnsiC12CatalogProvider implements ProtocolCatalogProvider {

    private static final Pattern TABLE_PAT = Pattern.compile("^(ST|MT)[\\-\\s_]?(\\d{1,4})$");
    private final List<CatalogItem> items;

    public AnsiC12CatalogProvider(ObjectMapper mapper) {
        this.items = loadJson(mapper);
    }

    private static List<CatalogItem> loadJson(ObjectMapper mapper) {
        try (InputStream in = new ClassPathResource("catalogs/ansi-c1219-tables.json").getInputStream()) {
            return List.copyOf(mapper.readValue(in, new TypeReference<List<CatalogItem>>() {}));
        } catch (Exception e) {
            return List.of();
        }
    }

    @Override
    public ProtocolFamily protocol() {
        return ProtocolFamily.ANSI_C12;
    }

    @Override
    public List<CatalogItem> builtInItems() {
        return items;
    }

    @Override
    public Optional<CodeBreakdown> explainCode(String rawInput) {
        if (rawInput == null || rawInput.isBlank()) return Optional.empty();
        Matcher m = TABLE_PAT.matcher(rawInput.trim().toUpperCase(Locale.ROOT));
        if (!m.matches()) return Optional.empty();

        String kind = m.group(1);
        int num = Integer.parseInt(m.group(2));
        boolean vendor = "MT".equals(kind);
        int tableId = vendor ? (2048 + num) : num;
        String code = String.format(Locale.ROOT, "%s-%03d", kind, num);
        String hex = String.format(Locale.ROOT, "%02X %02X", (tableId >>> 8) & 0xFF, tableId & 0xFF);

        return Optional.of(new CodeBreakdown(
                ProtocolFamily.ANSI_C12,
                code,
                "C12.19 " + code,
                hex,
                vendor ? ("ANSI C12.19 厂商扩展表 #" + num) : ("ANSI C12.19 标准表 #" + num),
                vendor ? ("ANSI C12.19 Manufacturer Table #" + num) : ("ANSI C12.19 Standard Table #" + num),
                vendor,
                List.of(
                        new CodeBreakdown.Segment("SCOPE", kind, "表空间", "Table Scope",
                                vendor ? "厂商自定义表 (MT, +0x0800)" : "标准公共表 (ST, 0x0000+)",
                                vendor ? "Manufacturer Table (MT)" : "Standard Table (ST)"),
                        new CodeBreakdown.Segment("ID", String.valueOf(num), "表编号", "Table Index",
                                "Table ID = " + tableId + " (0x" + hex.replace(" ", "") + ")",
                                "Table ID = " + tableId)
                )
        ));
    }

    @Override
    public Optional<String> buildSampleReadFrameHex(CatalogItem item, MeterProfile profile) {
        if (item == null || item.code() == null) return Optional.empty();
        Matcher m = TABLE_PAT.matcher(item.code().trim().toUpperCase(Locale.ROOT));
        if (!m.matches()) return Optional.empty();
        int num = Integer.parseInt(m.group(2));
        int tableId = "MT".equals(m.group(1)) ? (2048 + num) : num;
        // C12.18 Full Read Service (0x30) + 16-bit Big-Endian Table ID
        byte[] pdu = new byte[]{0x30, (byte) ((tableId >>> 8) & 0xFF), (byte) (tableId & 0xFF)};
        return Optional.of(TransportDialectCodec.toSpacedHex(pdu));
    }
}
