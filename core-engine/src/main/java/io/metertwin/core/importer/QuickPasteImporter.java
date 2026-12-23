package io.metertwin.core.importer;

import io.metertwin.core.model.MeterPersona;
import io.metertwin.core.model.MeterView;
import io.metertwin.core.service.MeterManager;
import io.metertwin.core.sim.MeterSimulationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class QuickPasteImporter {

    private final MeterManager meterManager;
    private final MeterSimulationService simulationService;

    public record PasteRequest(
            String rawText,
            String channelId,
            String templateId,
            String personaMode,
            boolean autoOnline
    ) {}

    public record PasteResult(
            int createdCount,
            int skippedExisting,
            List<MeterView> createdMeters
    ) {}

    public PasteResult importText(PasteRequest req) {
        if (req == null || req.rawText() == null || req.rawText().isBlank()) {
            throw new IllegalArgumentException("Paste content cannot be empty");
        }
        Set<String> existing = meterManager.listMeters().stream()
                .map(m -> m.getConfig().getLogicalAddr().toLowerCase())
                .collect(Collectors.toSet());

        Set<String> tokens = new LinkedHashSet<>();
        for (String part : req.rawText().split("[\\r\\n,;\\t\\s]+")) {
            String t = part.trim();
            if (!t.isEmpty() && t.matches("[!-~]{1,128}")) {
                tokens.add(t);
            }
        }
        if (tokens.isEmpty()) {
            throw new IllegalArgumentException("No valid meter addresses found in input");
        }

        String chId = (req.channelId() == null || req.channelId().isBlank())
                ? MeterManager.DEFAULT_LOCAL_CHANNEL_ID : req.channelId();
        String tplId = (req.templateId() == null || req.templateId().isBlank())
                ? "STD_LLS" : req.templateId();
        MeterPersona[] personas = MeterPersona.values();

        List<MeterView> created = new ArrayList<>();
        int skipped = 0;
        int idx = 0;
        for (String addr : tokens) {
            if (existing.contains(addr.toLowerCase())) {
                skipped++;
                continue;
            }
            MeterManager.CreateMeterRequest cr = new MeterManager.CreateMeterRequest();
            cr.setLogicalAddr(addr);
            cr.setName("Meter-" + addr);
            cr.setChannelId(chId);
            cr.setTemplateId(tplId);
            cr.setAutoOnline(req.autoOnline());
            MeterView view = meterManager.createMeter(cr);

            MeterPersona chosen = resolvePersona(req.personaMode(), personas, idx++);
            simulationService.setPersona(addr, chosen);
            created.add(view);
        }
        return new PasteResult(created.size(), skipped, created);
    }

    private static MeterPersona resolvePersona(String mode, MeterPersona[] all, int idx) {
        if (mode == null || mode.isBlank() || "RANDOM".equalsIgnoreCase(mode)) {
            return all[idx % all.length];
        }
        try {
            return MeterPersona.valueOf(mode.trim().toUpperCase());
        } catch (Exception e) {
            return MeterPersona.RESIDENTIAL;
        }
    }
}
