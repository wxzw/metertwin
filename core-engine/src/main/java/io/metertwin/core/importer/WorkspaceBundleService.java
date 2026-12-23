package io.metertwin.core.importer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.metertwin.core.model.ChannelConfig;
import io.metertwin.core.model.ChannelView;
import io.metertwin.core.model.DcuConfig;
import io.metertwin.core.model.DcuView;
import io.metertwin.core.model.MeterSimState;
import io.metertwin.core.model.MeterView;
import io.metertwin.core.model.VirtualMeterConfig;
import io.metertwin.core.service.DcuTopologyService;
import io.metertwin.core.service.MeterManager;
import io.metertwin.core.sim.MeterSimulationService;
import io.metertwin.core.spi.CatalogItem;
import io.metertwin.core.storage.CustomCatalogRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.stream.Stream;

@Service
@RequiredArgsConstructor
public class WorkspaceBundleService {

    private static final Path PROFILES_DIR = Paths.get("data", "workspaces");
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());
    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private final MeterManager meterManager;
    private final DcuTopologyService dcuService;
    private final MeterSimulationService simulationService;
    private final CustomCatalogRepository customCatalogRepository;

    public record WorkspaceProfileMeta(
            String name,
            String updatedAtIso,
            int channelCount,
            int meterCount,
            int dcuCount,
            long sizeBytes
    ) {}

    public record WorkspaceBundle(
            String schemaVersion,
            String exportedAt,
            List<ChannelConfig> channels,
            List<VirtualMeterConfig> meters,
            List<DcuConfig> dcus,
            Map<String, MeterSimState> simStates,
            List<CatalogItem> customCatalogItems
    ) {}

    public WorkspaceBundle exportBundle() {
        List<ChannelConfig> channels = meterManager.listChannels().stream()
                .map(ChannelView::getConfig)
                .toList();
        List<VirtualMeterConfig> meters = meterManager.listMeters().stream()
                .map(MeterView::getConfig)
                .toList();
        List<DcuConfig> dcus = dcuService.listDcus().stream()
                .map(DcuView::getConfig)
                .toList();

        Map<String, MeterSimState> states = new LinkedHashMap<>();
        for (VirtualMeterConfig m : meters) {
            states.put(m.getLogicalAddr(), simulationService.getOrCreateState(m.getLogicalAddr()).copy());
        }
        for (DcuConfig d : dcus) {
            states.put(d.getLogicalAddr(), simulationService.getOrCreateState(d.getLogicalAddr()).copy());
            if (d.getChildren() != null) {
                for (DcuConfig.ChildNode c : d.getChildren()) {
                    states.put(c.getMeterAddr(), simulationService.getOrCreateState(c.getMeterAddr()).copy());
                }
            }
        }
        return new WorkspaceBundle(
                "metertwin-bundle/v1",
                Instant.now().toString(),
                channels,
                meters,
                dcus,
                states,
                customCatalogRepository.findAll()
        );
    }

    public Map<String, Object> importBundle(WorkspaceBundle bundle, String mode) {
        if (bundle == null) {
            throw new IllegalArgumentException("Bundle payload cannot be null");
        }
        boolean replace = "REPLACE".equalsIgnoreCase(mode);
        if (replace) {
            try {
                saveProfileInternal("_auto_before_replace");
            } catch (Exception ignored) { }
            dcuService.clearAllDcus();
            for (MeterView mv : meterManager.listMeters()) {
                meterManager.deleteMeter(mv.getConfig().getId());
            }
            for (ChannelView cv : meterManager.listChannels()) {
                meterManager.deleteChannel(cv.getConfig().getId());
            }
        }

        int chCount = 0;
        if (bundle.channels() != null) {
            for (ChannelConfig ch : bundle.channels()) {
                meterManager.saveChannel(ch);
                chCount++;
            }
        }

        Map<String, MeterView> existingMeters = new LinkedHashMap<>();
        for (MeterView mv : meterManager.listMeters()) {
            existingMeters.put(mv.getConfig().getLogicalAddr().toLowerCase(), mv);
        }

        int mCount = 0;
        if (bundle.meters() != null) {
            for (VirtualMeterConfig mc : bundle.meters()) {
                MeterView ex = existingMeters.get(mc.getLogicalAddr().toLowerCase());
                if (ex != null) {
                    MeterManager.UpdateMeterRequest up = new MeterManager.UpdateMeterRequest();
                    up.setName(mc.getName());
                    up.setChannelId(mc.getChannelId());
                    up.setTemplateId(mc.getTemplateId());
                    up.setAutoOnline(mc.isAutoOnline());
                    up.setProfile(mc.getProfile());
                    meterManager.updateMeter(ex.getConfig().getId(), up);
                } else {
                    MeterManager.CreateMeterRequest cr = new MeterManager.CreateMeterRequest();
                    cr.setLogicalAddr(mc.getLogicalAddr());
                    cr.setName(mc.getName());
                    cr.setChannelId(mc.getChannelId());
                    cr.setTemplateId(mc.getTemplateId());
                    cr.setAutoOnline(mc.isAutoOnline());
                    cr.setProfile(mc.getProfile());
                    meterManager.createMeter(cr);
                }
                mCount++;
            }
        }

        int dcuCount = 0;
        if (bundle.dcus() != null) {
            for (DcuConfig dc : bundle.dcus()) {
                DcuConfig existing = dcuService.findByLogicalAddr(dc.getLogicalAddr()).orElse(null);
                DcuTopologyService.CreateDcuRequest req = new DcuTopologyService.CreateDcuRequest();
                req.setId(dc.getId());
                req.setLogicalAddr(dc.getLogicalAddr());
                req.setName(dc.getName());
                req.setChannelId(dc.getChannelId());
                req.setGatewayMode(dc.getGatewayMode());
                req.setProfile(dc.getProfile());
                req.setChildren(dc.getChildren());
                if (existing != null) {
                    dcuService.updateDcu(existing.getId(), req);
                } else {
                    dcuService.createDcu(req);
                }
                dcuCount++;
            }
        }

        if (bundle.simStates() != null) {
            bundle.simStates().forEach((addr, st) -> {
                if (st.getPersona() != null) simulationService.setPersona(addr, st.getPersona());
                if (st.getCondition() != null) {
                    simulationService.setCondition(addr, st.getCondition(), meterManager.findRuntimeByAddr(addr));
                }
                if (st.getOverrides() != null) {
                    st.getOverrides().values().forEach(ov -> simulationService.upsertOverride(addr, ov));
                }
            });
        }

        int catCount = 0;
        if (bundle.customCatalogItems() != null) {
            for (CatalogItem item : bundle.customCatalogItems()) {
                customCatalogRepository.upsert(item);
                catCount++;
            }
        }

        return Map.of(
                "mode", replace ? "REPLACE" : "MERGE",
                "channelsImported", chCount,
                "metersImported", mCount,
                "dcusImported", dcuCount,
                "customItemsImported", catCount
        );
    }

    public List<WorkspaceProfileMeta> listProfiles() {
        List<WorkspaceProfileMeta> out = new ArrayList<>();
        if (!Files.exists(PROFILES_DIR)) {
            return out;
        }
        try (Stream<Path> files = Files.list(PROFILES_DIR)) {
            List<Path> list = files
                    .filter(p -> p.getFileName().toString().endsWith(".metertwin.json"))
                    .sorted(Comparator.comparingLong((Path p) -> {
                        try {
                            return Files.getLastModifiedTime(p).toMillis();
                        } catch (IOException e) {
                            return 0L;
                        }
                    }).reversed())
                    .toList();
            for (Path p : list) {
                try {
                    WorkspaceBundle b = mapper.readValue(p.toFile(), WorkspaceBundle.class);
                    String fileName = p.getFileName().toString();
                    String name = fileName.substring(0, fileName.length() - ".metertwin.json".length());
                    out.add(new WorkspaceProfileMeta(
                            name,
                            FMT.format(Files.getLastModifiedTime(p).toInstant()),
                            b.channels() != null ? b.channels().size() : 0,
                            b.meters() != null ? b.meters().size() : 0,
                            b.dcus() != null ? b.dcus().size() : 0,
                            Files.size(p)
                    ));
                } catch (Exception ignored) { }
            }
        } catch (IOException ignored) { }
        return out;
    }

    public WorkspaceProfileMeta saveProfile(String rawName) {
        String safe = sanitizeProfileName(rawName);
        return saveProfileInternal(safe);
    }

    public Map<String, Object> loadProfile(String rawName) {
        String safe = sanitizeProfileName(rawName);
        Path target = PROFILES_DIR.resolve(safe + ".metertwin.json");
        if (!Files.exists(target)) {
            throw new NoSuchElementException("Workspace profile not found: " + safe);
        }
        try {
            saveProfileInternal("_auto_before_switch");
            WorkspaceBundle bundle = mapper.readValue(target.toFile(), WorkspaceBundle.class);
            Map<String, Object> res = new LinkedHashMap<>(importBundle(bundle, "REPLACE"));
            res.put("profileName", safe);
            return res;
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load workspace profile: " + e.getMessage(), e);
        }
    }

    public void deleteProfile(String rawName) {
        String safe = sanitizeProfileName(rawName);
        Path target = PROFILES_DIR.resolve(safe + ".metertwin.json");
        try {
            if (!Files.deleteIfExists(target)) {
                throw new NoSuchElementException("Workspace profile not found: " + safe);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to delete workspace profile: " + e.getMessage(), e);
        }
    }

    private WorkspaceProfileMeta saveProfileInternal(String safeName) {
        try {
            Files.createDirectories(PROFILES_DIR);
            WorkspaceBundle bundle = exportBundle();
            Path target = PROFILES_DIR.resolve(safeName + ".metertwin.json");
            mapper.writeValue(target.toFile(), bundle);
            return new WorkspaceProfileMeta(
                    safeName,
                    FMT.format(Instant.now()),
                    bundle.channels().size(),
                    bundle.meters().size(),
                    bundle.dcus().size(),
                    Files.size(target)
            );
        } catch (IOException e) {
            throw new IllegalStateException("Failed to save workspace profile: " + e.getMessage(), e);
        }
    }

    private static String sanitizeProfileName(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Workspace profile name cannot be empty");
        }
        String cleaned = raw.trim().replaceAll("[^a-zA-Z0-9_\\-\\.\\u4e00-\\u9fa5]+", "_");
        if (cleaned.isBlank() || cleaned.equals(".") || cleaned.equals("..")) {
            throw new IllegalArgumentException("Invalid workspace profile name");
        }
        return cleaned.length() > 48 ? cleaned.substring(0, 48) : cleaned;
    }
}
