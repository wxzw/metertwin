package io.metertwin.core.importer;

import io.metertwin.core.config.PresetTemplateRegistry;
import io.metertwin.core.model.AuthLevel;
import io.metertwin.core.model.DcuConfig;
import io.metertwin.core.model.MeterPersona;
import io.metertwin.core.model.MeterProfile;
import io.metertwin.core.model.MeterView;
import io.metertwin.core.service.DcuTopologyService;
import io.metertwin.core.service.MeterManager;
import io.metertwin.core.sim.MeterSimulationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class CsvArchiveImporter {

    private final MeterManager meterManager;
    private final DcuTopologyService dcuService;
    private final PresetTemplateRegistry templateRegistry;
    private final MeterSimulationService simulationService;

    public record CsvRowPlan(
            int lineNum,
            String logicalAddr,
            String name,
            String channelId,
            String templateId,
            String authLevel,
            String llsPassword,
            String systemTitle,
            String blockCipherKey,
            String authKey,
            String dcuAddr,
            String persona,
            Double baseKwh,
            String action
    ) {}

    public record CsvPreviewResult(
            int totalRows,
            int toCreate,
            int toUpdate,
            int dcusAffected,
            List<String> errors,
            List<CsvRowPlan> rows
    ) {}

    public record CsvCommitRequest(
            String csvText,
            String defaultChannelId,
            String defaultTemplateId
    ) {}

    public record CsvCommitResult(
            int created,
            int updated,
            int dcuChildrenBound,
            List<String> errors
    ) {}

    public CsvPreviewResult preview(String csvText, String defaultChannelId, String defaultTemplateId) {
        if (csvText == null || csvText.isBlank()) {
            throw new IllegalArgumentException("CSV content is empty");
        }
        String[] lines = csvText.split("\\r?\\n");
        Map<String, Integer> colIdx = new HashMap<>();
        List<String> errors = new ArrayList<>();
        List<CsvRowPlan> plans = new ArrayList<>();

        Map<String, MeterView> existingByAddr = new HashMap<>();
        for (MeterView m : meterManager.listMeters()) {
            existingByAddr.put(m.getConfig().getLogicalAddr().toLowerCase(Locale.ROOT), m);
        }

        String fallbackCh = (defaultChannelId == null || defaultChannelId.isBlank())
                ? MeterManager.DEFAULT_LOCAL_CHANNEL_ID : defaultChannelId;
        String fallbackTpl = (defaultTemplateId == null || defaultTemplateId.isBlank())
                ? "STD_LLS" : defaultTemplateId;

        int headerLine = -1;
        for (int i = 0; i < lines.length; i++) {
            String raw = lines[i].trim();
            if (raw.isEmpty() || raw.startsWith("#")) continue;
            String[] cols = splitCsvLine(raw);
            if (headerLine < 0) {
                headerLine = i;
                for (int c = 0; c < cols.length; c++) {
                    colIdx.put(cols[c].trim().toLowerCase(Locale.ROOT), c);
                }
                if (!colIdx.containsKey("logical_addr")) {
                    throw new IllegalArgumentException("CSV header must contain 'logical_addr'");
                }
                continue;
            }
            String addr = cell(cols, colIdx, "logical_addr");
            if (addr.isEmpty() || !addr.matches("[!-~]{1,128}")) {
                errors.add("Line " + (i + 1) + ": invalid logical_addr '" + addr + "'");
                continue;
            }
            String dcuAddr = cell(cols, colIdx, "dcu_addr");
            String action = !dcuAddr.isEmpty()
                    ? "BIND_DCU"
                    : (existingByAddr.containsKey(addr.toLowerCase(Locale.ROOT)) ? "UPDATE" : "CREATE");
            Double baseKwh = parseDoubleOpt(cell(cols, colIdx, "base_kwh"));

            plans.add(new CsvRowPlan(
                    i + 1,
                    addr,
                    emptyOr(cell(cols, colIdx, "name"), "Meter-" + addr),
                    emptyOr(cell(cols, colIdx, "channel_id"), fallbackCh),
                    emptyOr(cell(cols, colIdx, "template_id"), fallbackTpl),
                    cell(cols, colIdx, "auth_level"),
                    cell(cols, colIdx, "lls_password"),
                    cell(cols, colIdx, "system_title"),
                    cell(cols, colIdx, "block_cipher_key"),
                    cell(cols, colIdx, "auth_key"),
                    dcuAddr,
                    emptyOr(cell(cols, colIdx, "persona"), "RESIDENTIAL"),
                    baseKwh,
                    action
            ));
        }

        int toCreate = 0;
        int toUpdate = 0;
        Set<String> dcus = new LinkedHashSet<>();
        for (CsvRowPlan p : plans) {
            if ("BIND_DCU".equals(p.action())) {
                dcus.add(p.dcuAddr().toLowerCase(Locale.ROOT));
            } else if ("UPDATE".equals(p.action())) {
                toUpdate++;
            } else {
                toCreate++;
            }
        }
        return new CsvPreviewResult(plans.size(), toCreate, toUpdate, dcus.size(), errors, plans);
    }

    public CsvCommitResult commit(CsvCommitRequest req) {
        CsvPreviewResult pre = preview(req.csvText(), req.defaultChannelId(), req.defaultTemplateId());
        Map<String, MeterView> existingByAddr = new HashMap<>();
        for (MeterView m : meterManager.listMeters()) {
            existingByAddr.put(m.getConfig().getLogicalAddr().toLowerCase(Locale.ROOT), m);
        }

        int created = 0;
        int updated = 0;
        int dcuBound = 0;
        List<String> errs = new ArrayList<>(pre.errors());

        for (CsvRowPlan row : pre.rows()) {
            try {
                MeterProfile prof = buildRowProfile(row);
                if (!row.dcuAddr().isEmpty()) {
                    DcuConfig.ChildNode child = DcuConfig.ChildNode.builder()
                            .meterAddr(row.logicalAddr())
                            .routeKey(row.logicalAddr())
                            .modelName(row.name())
                            .profile(prof)
                            .build();
                    dcuService.ensureDcuAndAttachChild(row.dcuAddr(), row.channelId(), child);
                    dcuBound++;
                } else {
                    MeterView ex = existingByAddr.get(row.logicalAddr().toLowerCase(Locale.ROOT));
                    if (ex != null) {
                        MeterManager.UpdateMeterRequest up = new MeterManager.UpdateMeterRequest();
                        up.setName(row.name());
                        up.setChannelId(row.channelId());
                        up.setTemplateId(row.templateId());
                        up.setProfile(prof);
                        meterManager.updateMeter(ex.getConfig().getId(), up);
                        updated++;
                    } else {
                        MeterManager.CreateMeterRequest cr = new MeterManager.CreateMeterRequest();
                        cr.setLogicalAddr(row.logicalAddr());
                        cr.setName(row.name());
                        cr.setChannelId(row.channelId());
                        cr.setTemplateId(row.templateId());
                        cr.setProfile(prof);
                        MeterView mv = meterManager.createMeter(cr);
                        existingByAddr.put(row.logicalAddr().toLowerCase(Locale.ROOT), mv);
                        created++;
                    }
                }
                applySimAttributes(row);
            } catch (Exception e) {
                errs.add("Line " + row.lineNum() + " (" + row.logicalAddr() + "): " + e.getMessage());
            }
        }
        return new CsvCommitResult(created, updated, dcuBound, errs);
    }

    private MeterProfile buildRowProfile(CsvRowPlan row) {
        MeterProfile p = templateRegistry.getOrDefault(row.templateId());
        if (!row.authLevel().isEmpty()) {
            try {
                p.setAuthLevel(AuthLevel.valueOf(row.authLevel().toUpperCase(Locale.ROOT)));
            } catch (Exception ignored) {
            }
        }
        if (!row.llsPassword().isEmpty()) p.setLlsPassword(row.llsPassword());
        if (!row.systemTitle().isEmpty()) p.setServerSystemTitle(row.systemTitle());
        if (!row.blockCipherKey().isEmpty()) p.setBlockCipherKey(row.blockCipherKey());
        if (!row.authKey().isEmpty()) p.setAuthenticationKey(row.authKey());
        return p;
    }

    private void applySimAttributes(CsvRowPlan row) {
        try {
            MeterPersona persona = MeterPersona.valueOf(row.persona().toUpperCase(Locale.ROOT));
            simulationService.setPersona(row.logicalAddr(), persona);
        } catch (Exception ignored) {
        }
        if (row.baseKwh() != null) {
            simulationService.setBaseEnergy(row.logicalAddr(), row.baseKwh(), false,
                    meterManager.findRuntimeByAddr(row.logicalAddr()));
        }
    }

    private static String[] splitCsvLine(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                inQuotes = !inQuotes;
            } else if (c == ',' && !inQuotes) {
                out.add(cur.toString().trim());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        out.add(cur.toString().trim());
        return out.toArray(new String[0]);
    }

    private static String cell(String[] cols, Map<String, Integer> idx, String key) {
        Integer pos = idx.get(key);
        if (pos == null || pos < 0 || pos >= cols.length) return "";
        return cols[pos].trim();
    }

    private static String emptyOr(String v, String fallback) {
        return (v == null || v.isEmpty()) ? fallback : v;
    }

    private static Double parseDoubleOpt(String v) {
        if (v == null || v.isEmpty()) return null;
        try {
            return Double.parseDouble(v);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
