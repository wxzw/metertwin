package io.metertwin.core.model;

import io.metertwin.core.dialect.TransportDialect;
import io.metertwin.core.spi.ProtocolFamily;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelConfig {
    @Pattern(regexp = "[A-Za-z0-9_-]{1,64}")
    private String id;

    @NotBlank
    @Size(max = 120)
    private String name;

    @Builder.Default
    private ChannelMode mode = ChannelMode.INBOUND_SERVER;

    @NotBlank
    @Pattern(regexp = "[^\\s/]+")
    @Size(max = 253)
    private String host;

    @Min(0)
    @Max(65535)
    private int port;

    @Builder.Default
    private ProtocolFamily protocolFamily = ProtocolFamily.DLMS_COSEM;

    @Builder.Default
    private InboundRoutingMode inboundRouting = InboundRoutingMode.BY_SERVER_SAP_OR_DEFAULT;

    private String defaultMeterId;

    @Builder.Default
    private boolean autoStart = false;

    @Builder.Default
    private TransportDialect dialect = new TransportDialect();

    private String description;

    public ChannelConfig copy() {
        return ChannelConfig.builder()
                .id(id)
                .name(name)
                .mode(mode != null ? mode : ChannelMode.INBOUND_SERVER)
                .host(host)
                .port(port)
                .protocolFamily(protocolFamily != null ? protocolFamily : ProtocolFamily.DLMS_COSEM)
                .inboundRouting(inboundRouting != null ? inboundRouting : InboundRoutingMode.BY_SERVER_SAP_OR_DEFAULT)
                .defaultMeterId(defaultMeterId)
                .autoStart(autoStart)
                .dialect(dialect != null ? dialect.copy() : new TransportDialect())
                .description(description)
                .build();
    }
}
