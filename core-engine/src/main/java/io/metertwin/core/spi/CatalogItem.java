package io.metertwin.core.spi;

public record CatalogItem(
        ProtocolFamily protocol,
        String code,
        String hexCode,
        String standardCode,
        String nameZh,
        String nameEn,
        String category,
        Integer classId,
        String className,
        Integer defaultAttr,
        String dataType,
        Integer scaler,
        Integer unitCode,
        String unitSymbol,
        String defaultValue,
        String source,
        String vendorTag
) {}
