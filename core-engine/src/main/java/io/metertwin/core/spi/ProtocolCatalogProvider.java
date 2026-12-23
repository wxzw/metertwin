package io.metertwin.core.spi;

import io.metertwin.core.model.MeterProfile;

import java.util.List;
import java.util.Optional;

public interface ProtocolCatalogProvider {
    ProtocolFamily protocol();

    List<CatalogItem> builtInItems();

    Optional<CodeBreakdown> explainCode(String rawInput);

    Optional<String> buildSampleReadFrameHex(CatalogItem item, MeterProfile profile);
}
