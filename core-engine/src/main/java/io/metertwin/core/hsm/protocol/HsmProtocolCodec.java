package io.metertwin.core.hsm.protocol;

/**
 * Pluggable SPI for Virtual HSM wire dialects (Prism TSM250 / STS600 ASCII, vendor custom TLV/XML, etc.).
 */
public interface HsmProtocolCodec {

    enum CommandType {
        HEALTH,
        CREDIT,
        MANAGEMENT,
        KEY_CHANGE
    }

    record HsmCommandRequest(
            CommandType type,
            String rawCommand,
            String cmdPrefix,
            String drn,
            String sgc,
            int ti,
            int krn,
            int kt,
            int subClass,
            String managementAction,
            double amountOrParam,
            Long overrideTid,
            // Key Change fields
            String newSgc,
            int newTi,
            int newKrn,
            int newKt,
            boolean rolloverTid
    ) {
    }

    record HsmCommandResponse(
            String cmdPrefix,
            String resultCode,
            String message,
            String token1,
            String token2,
            long tid
    ) {
    }

    String dialectId();

    HsmCommandRequest parseRequest(String payloadText);

    String encodeResponse(HsmCommandResponse response);
}
