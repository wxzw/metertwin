package io.metertwin.core.catalog;

import io.metertwin.core.model.CustomObisOverride;
import io.metertwin.core.model.MeterProfile;
import io.metertwin.core.model.MeterSimSnapshot;
import io.metertwin.core.model.VirtualMeterRuntime;
import io.metertwin.core.sim.MeterSimulationService;
import io.metertwin.core.spi.CatalogItem;
import io.metertwin.core.spi.CodeBreakdown;
import io.metertwin.core.spi.ProtocolCatalogProvider;
import io.metertwin.core.spi.ProtocolFamily;
import io.metertwin.core.storage.CustomCatalogRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class ProtocolCatalogService {

    private static final Pattern CLASS_Q = Pattern.compile("^class\\s+(\\d+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern UNIT_Q = Pattern.compile("^unit\\s+(\\d+)$", Pattern.CASE_INSENSITIVE);

    private final Map<ProtocolFamily, ProtocolCatalogProvider> providers = new EnumMap<>(ProtocolFamily.class);
    private final DlmsCatalogProvider dlmsProvider;
    private final CustomCatalogRepository customRepo;

    public record LiveValueInfo(
            String displayValue,
            boolean overridden,
            String faultMode
    ) {}

    public record ExplorerSearchResponse(
            String query,
            String hexRecognizedAs,
            CodeBreakdown codeBreakdown,
            List<CatalogItem> items,
            Map<String, LiveValueInfo> liveValues
    ) {}

    public ProtocolCatalogService(
            List<ProtocolCatalogProvider> providerList,
            DlmsCatalogProvider dlmsProvider,
            CustomCatalogRepository customRepo) {
        for (ProtocolCatalogProvider p : providerList) {
            providers.put(p.protocol(), p);
        }
        this.dlmsProvider = dlmsProvider;
        this.customRepo = customRepo;
    }

    public ExplorerSearchResponse explore(
            ProtocolFamily protocol,
            String rawQuery,
            String category,
            int limit,
            String meterAddr,
            MeterSimulationService sim,
            VirtualMeterRuntime runtime) {
        String q = rawQuery == null ? "" : rawQuery.trim();
        String hexAs = DlmsCatalogProvider.recognizeHexObis(q).orElse(null);

        String effectiveQuery = q;
        if (hexAs != null) {
            effectiveQuery = hexAs;
        } else {
            int[] parsedObis = DlmsCatalogProvider.parseObisParts(q);
            if (parsedObis != null) {
                effectiveQuery = DlmsCatalogProvider.formatDotted(parsedObis);
            }
        }

        CodeBreakdown breakdown = q.isEmpty() ? null : explain(protocol, q).orElse(null);
        List<CatalogItem> items = search(protocol, effectiveQuery, category, limit);

        Map<String, LiveValueInfo> live = new LinkedHashMap<>();
        if (meterAddr != null && !meterAddr.isBlank() && sim != null) {
            MeterSimSnapshot snap = sim.getSnapshot(meterAddr, runtime);
            Map<String, CustomObisOverride> ovs = snap.getOverrides() != null ? snap.getOverrides() : Map.of();
            for (CatalogItem it : items) {
                if (it.protocol() == ProtocolFamily.DLMS_COSEM) {
                    CustomObisOverride ov = ovs.get(it.code());
                    String val = resolveLiveDisplay(it.code(), snap, ov, it.defaultValue());
                    boolean isOv = ov != null && ov.isLockValue();
                    String fm = ov != null && ov.getFaultMode() != null ? ov.getFaultMode().name() : "NONE";
                    live.put(it.code(), new LiveValueInfo(val, isOv, fm));
                }
            }
            if (breakdown != null && breakdown.protocol() == ProtocolFamily.DLMS_COSEM && !live.containsKey(breakdown.normalizedCode())) {
                CustomObisOverride ov = ovs.get(breakdown.normalizedCode());
                live.put(breakdown.normalizedCode(), new LiveValueInfo(
                        resolveLiveDisplay(breakdown.normalizedCode(), snap, ov, "-"),
                        ov != null && ov.isLockValue(),
                        ov != null && ov.getFaultMode() != null ? ov.getFaultMode().name() : "NONE"
                ));
            }
        }

        return new ExplorerSearchResponse(q, hexAs, breakdown, items, live);
    }

    public List<CatalogItem> search(ProtocolFamily protocol, String query, String category, int limit) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        String cat = category == null ? "" : category.trim().toLowerCase(Locale.ROOT);
        int cap = Math.min(Math.max(limit, 1), 500);

        Integer filterClass = null;
        Integer filterUnit = null;
        Matcher cm = CLASS_Q.matcher(q);
        if (cm.matches()) filterClass = Integer.parseInt(cm.group(1));
        Matcher um = UNIT_Q.matcher(q);
        if (um.matches()) filterUnit = Integer.parseInt(um.group(1));

        Map<String, CatalogItem> merged = new LinkedHashMap<>();
        for (ProtocolCatalogProvider p : providers.values()) {
            if (protocol != null && p.protocol() != protocol) continue;
            for (CatalogItem item : p.builtInItems()) {
                merged.put(CustomCatalogRepository.itemId(item.protocol(), item.code()), item);
            }
        }
        List<CatalogItem> customs = protocol == null ? customRepo.findAll() : customRepo.findByProtocol(protocol);
        for (CatalogItem custom : customs) {
            merged.put(CustomCatalogRepository.itemId(custom.protocol(), custom.code()), custom);
        }

        List<CatalogItem> out = new ArrayList<>();
        for (CatalogItem item : merged.values()) {
            if (!cat.isEmpty() && !"all".equals(cat) && (item.category() == null || !item.category().equalsIgnoreCase(cat))) {
                continue;
            }
            if (filterClass != null) {
                if (!filterClass.equals(item.classId())) continue;
            } else if (filterUnit != null) {
                if (!filterUnit.equals(item.unitCode())) continue;
            } else if (!q.isEmpty()) {
                String hay = (item.code() + " " + nullSafe(item.hexCode()) + " " + nullSafe(item.standardCode())
                        + " " + nullSafe(item.nameZh()) + " " + nullSafe(item.nameEn())
                        + " " + nullSafe(item.category()) + " " + nullSafe(item.className())
                        + " " + nullSafe(item.dataType())).toLowerCase(Locale.ROOT);
                if (!hay.contains(q)) continue;
            }
            out.add(item);
            if (out.size() >= cap) break;
        }
        return out;
    }

    public Optional<CatalogItem> findByProtocolAndCode(ProtocolFamily pf, String code) {
        if (code == null || code.isBlank()) return Optional.empty();
        return search(pf, code, null, 50).stream()
                .filter(i -> i.code().equalsIgnoreCase(code.trim()))
                .findFirst();
    }

    public Optional<CodeBreakdown> explain(ProtocolFamily protocol, String code) {
        if (protocol != null) {
            ProtocolCatalogProvider p = providers.get(protocol);
            return p == null ? Optional.empty() : p.explainCode(code);
        }
        for (ProtocolCatalogProvider p : providers.values()) {
            Optional<CodeBreakdown> res = p.explainCode(code);
            if (res.isPresent()) return res;
        }
        return Optional.empty();
    }

    public Optional<String> buildSampleFrame(ProtocolFamily protocol, String code, Integer classId, Integer attrIndex,
                                             MeterProfile profile, boolean includeWrapper) {
        ProtocolFamily pf = protocol != null ? protocol : ProtocolFamily.DLMS_COSEM;
        if (pf == ProtocolFamily.DLMS_COSEM) {
            CatalogItem found = findByProtocolAndCode(pf, code).orElse(null);
            int cid = classId != null ? classId : (found != null && found.classId() != null ? found.classId() : 3);
            int attr = attrIndex != null ? attrIndex : (found != null && found.defaultAttr() != null ? found.defaultAttr() : 2);
            return dlmsProvider.buildReadFrameHex(code, cid, attr, profile, includeWrapper);
        }
        ProtocolCatalogProvider provider = providers.get(pf);
        if (provider == null) return Optional.empty();
        CatalogItem target = findByProtocolAndCode(pf, code).orElseGet(() ->
                new CatalogItem(pf, code, "", code, code, code, "custom", null, "", null, "", null, null, "", "", "TEMP", "CUSTOM"));
        return provider.buildSampleReadFrameHex(target, profile);
    }

    public List<CatalogItem> listCustomItems() {
        return customRepo.findAll();
    }

    public CatalogItem saveCustomItem(CatalogItem raw) {
        if (raw == null || raw.code() == null || raw.code().isBlank()) {
            throw new IllegalArgumentException("Catalog item code is required");
        }
        ProtocolFamily pf = raw.protocol() != null ? raw.protocol() : ProtocolFamily.DLMS_COSEM;
        CatalogItem normalized = new CatalogItem(
                pf,
                raw.code().trim(),
                raw.hexCode() != null ? raw.hexCode() : "",
                raw.standardCode() != null ? raw.standardCode() : raw.code().trim(),
                raw.nameZh() != null ? raw.nameZh() : raw.code().trim(),
                raw.nameEn() != null ? raw.nameEn() : raw.nameZh(),
                raw.category() != null ? raw.category() : "control",
                raw.classId() != null ? raw.classId() : 3,
                raw.className() != null ? raw.className() : "Register",
                raw.defaultAttr() != null ? raw.defaultAttr() : 2,
                raw.dataType() != null ? raw.dataType() : "double_long_unsigned",
                raw.scaler(),
                raw.unitCode(),
                raw.unitSymbol() != null ? raw.unitSymbol() : "",
                raw.defaultValue(),
                raw.source() != null ? raw.source() : "CUSTOM",
                raw.vendorTag() != null ? raw.vendorTag() : "USER"
        );
        customRepo.upsert(normalized);
        return normalized;
    }

    public void deleteCustomItem(ProtocolFamily protocol, String code) {
        if (!customRepo.delete(protocol, code)) {
            throw new NoSuchElementException("Custom catalog item not found: " + protocol + ":" + code);
        }
    }

    private static String resolveLiveDisplay(String obis, MeterSimSnapshot s, CustomObisOverride ov, String fallback) {
        if (ov != null && ov.isLockValue() && ov.getValue() != null && !ov.getValue().isBlank()) {
            return ov.getValue() + " (Locked)";
        }
        return switch (obis) {
            case "1.0.1.8.0.255" -> String.format(Locale.ROOT, "%.2f kWh", s.getImpActiveTotal());
            case "1.0.1.8.1.255" -> String.format(Locale.ROOT, "%.2f kWh", s.getImpActiveT1());
            case "1.0.1.8.2.255" -> String.format(Locale.ROOT, "%.2f kWh", s.getImpActiveT2());
            case "1.0.2.8.0.255" -> String.format(Locale.ROOT, "%.2f kWh", s.getExpActiveTotal());
            case "1.0.3.8.0.255" -> String.format(Locale.ROOT, "%.2f kvarh", s.getImpReactiveTotal());
            case "1.0.32.7.0.255" -> String.format(Locale.ROOT, "%.1f V", s.getVoltageL1());
            case "1.0.52.7.0.255" -> String.format(Locale.ROOT, "%.1f V", s.getVoltageL2());
            case "1.0.72.7.0.255" -> String.format(Locale.ROOT, "%.1f V", s.getVoltageL3());
            case "1.0.31.7.0.255" -> String.format(Locale.ROOT, "%.2f A", s.getCurrentL1());
            case "1.0.51.7.0.255" -> String.format(Locale.ROOT, "%.2f A", s.getCurrentL2());
            case "1.0.71.7.0.255" -> String.format(Locale.ROOT, "%.2f A", s.getCurrentL3());
            case "1.0.1.7.0.255" -> String.format(Locale.ROOT, "%.2f kW", s.getActivePowerTotal());
            case "1.0.13.7.0.255" -> String.format(Locale.ROOT, "%.3f", s.getPowerFactor());
            case "1.0.14.7.0.255" -> String.format(Locale.ROOT, "%.2f Hz", s.getFrequency());
            case "1.0.1.6.0.255" -> String.format(Locale.ROOT, "%.2f kW", s.getMaxDemandActive());
            case "1.0.0.2.0.255" -> s.getActiveFirmware();
            case "0.0.97.98.0.255" -> "0x" + Long.toHexString(s.getAlarmRegister()).toUpperCase(Locale.ROOT);
            case "0.0.19.0.0.255" -> s.getPrepay() != null ? String.format(Locale.ROOT, "%.2f", s.getPrepay().getBalanceCurrency()) : fallback;
            default -> fallback != null ? fallback : "-";
        };
    }

    private static String nullSafe(String s) {
        return s == null ? "" : s;
    }
}
