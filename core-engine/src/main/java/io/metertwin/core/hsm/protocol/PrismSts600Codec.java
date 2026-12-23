package io.metertwin.core.hsm.protocol;

import java.util.Locale;

/**
 * Standard Prism TSM250 / STS600 ASCII command codec:
 * - SM? / ID? / PING
 * - TR,<DRN>,<SGC>,<TI>,<KRN>,<KT>,<SUBCLASS>,<UNITS>[,<TID>] (or compact TR,<DRN>,<UNITS>)
 * - CM,<DRN>,<SGC>,<TI>,<KRN>,<KT>,<ACTION>[,<VALUE>] (or compact CM,<DRN>,<ACTION>[,<VALUE>])
 * - KC,<DRN>,<OLD_SGC>,<OLD_TI>,<OLD_KRN>,<OLD_KT>,<NEW_SGC>,<NEW_TI>,<NEW_KRN>,<NEW_KT>[,<RO>]
 * - TK,<DRN>[,<SGC>,<TI>,<KRN>,<KT>,<MASK>]
 */
public class PrismSts600Codec implements HsmProtocolCodec {

    @Override
    public String dialectId() {
        return "PRISM_STS600";
    }

    @Override
    public HsmCommandRequest parseRequest(String payloadText) {
        if (payloadText == null || payloadText.isBlank()) {
            throw new IllegalArgumentException("Empty HSM request frame");
        }
        String clean = payloadText.trim();
        String[] parts = clean.split("[,;|\\s]+");
        String cmd = parts[0].toUpperCase(Locale.ROOT);

        if (cmd.startsWith("SM") || cmd.startsWith("ID") || "PING".equals(cmd)) {
            return new HsmCommandRequest(CommandType.HEALTH, clean, "SM", null, "999999", 1, 1, 2, 0,
                    null, 0.0, null, null, 1, 1, 2, false);
        }

        if ("TR".equals(cmd) || "VC".equals(cmd)) {
            if (parts.length < 3) {
                throw new IllegalArgumentException("TR command requires at least DRN and UNITS");
            }
            String drn = parts[1];
            if (parts.length <= 5) {
                // Compact form: TR,<DRN>,<UNITS>[,<SGC>,<TI>]
                double units = Double.parseDouble(parts[2]);
                String sgc = parts.length > 3 ? parts[3] : "999999";
                int ti = parts.length > 4 ? Integer.parseInt(parts[4]) : 1;
                return new HsmCommandRequest(CommandType.CREDIT, clean, cmd, drn, sgc, ti, 1, 2, 0,
                        null, units, null, null, 1, 1, 2, false);
            }
            String sgc = parts[2];
            int ti = Integer.parseInt(parts[3]);
            int krn = Integer.parseInt(parts[4]);
            int kt = Integer.parseInt(parts[5]);
            int subClass = parts.length > 7 ? Integer.parseInt(parts[6]) : 0;
            double units = Double.parseDouble(parts.length > 7 ? parts[7] : parts[6]);
            Long overrideTid = parts.length > 8 ? Long.parseLong(parts[8]) : null;
            return new HsmCommandRequest(CommandType.CREDIT, clean, cmd, drn, sgc, ti, krn, kt, subClass,
                    null, units, overrideTid, null, 1, 1, 2, false);
        }

        if ("CM".equals(cmd) || "MT".equals(cmd)) {
            if (parts.length < 3) {
                throw new IllegalArgumentException("CM command requires at least DRN and ACTION");
            }
            String drn = parts[1];
            if (parts.length <= 4) {
                // Compact form: CM,<DRN>,<ACTION>[,<VALUE>]
                String action = parts[2];
                double val = parts.length > 3 ? Double.parseDouble(parts[3]) : 0.0;
                return new HsmCommandRequest(CommandType.MANAGEMENT, clean, cmd, drn, "999999", 1, 1, 2, 0,
                        action, val, null, null, 1, 1, 2, false);
            }
            String sgc = parts[2];
            int ti = Integer.parseInt(parts[3]);
            int krn = Integer.parseInt(parts[4]);
            int kt = Integer.parseInt(parts[5]);
            String action = parts[6];
            double val = parts.length > 7 ? Double.parseDouble(parts[7]) : 0.0;
            Long overrideTid = parts.length > 8 ? Long.parseLong(parts[8]) : null;
            return new HsmCommandRequest(CommandType.MANAGEMENT, clean, cmd, drn, sgc, ti, krn, kt, 0,
                    action, val, overrideTid, null, 1, 1, 2, false);
        }

        if ("TK".equals(cmd)) {
            if (parts.length < 2) {
                throw new IllegalArgumentException("TK command requires DRN");
            }
            String drn = parts[1];
            String sgc = parts.length > 2 ? parts[2] : "999999";
            int ti = parts.length > 3 ? Integer.parseInt(parts[3]) : 1;
            int krn = parts.length > 4 ? Integer.parseInt(parts[4]) : 1;
            int kt = parts.length > 5 ? Integer.parseInt(parts[5]) : 2;
            double mask = parts.length > 6 ? Double.parseDouble(parts[6]) : 0.0;
            return new HsmCommandRequest(CommandType.MANAGEMENT, clean, cmd, drn, sgc, ti, krn, kt, 0,
                    "METER_TEST", mask, null, null, 1, 1, 2, false);
        }

        if ("KC".equals(cmd)) {
            if (parts.length < 10) {
                throw new IllegalArgumentException("KC requires DRN, Old[SGC,TI,KRN,KT], New[SGC,TI,KRN,KT][,RO]");
            }
            String drn = parts[1];
            String oldSgc = parts[2];
            int oldTi = Integer.parseInt(parts[3]);
            int oldKrn = Integer.parseInt(parts[4]);
            int oldKt = Integer.parseInt(parts[5]);
            String newSgc = parts[6];
            int newTi = Integer.parseInt(parts[7]);
            int newKrn = Integer.parseInt(parts[8]);
            int newKt = Integer.parseInt(parts[9]);
            boolean ro = parts.length <= 10 || "1".equals(parts[10]) || Boolean.parseBoolean(parts[10]);
            return new HsmCommandRequest(CommandType.KEY_CHANGE, clean, cmd, drn, oldSgc, oldTi, oldKrn, oldKt, 0,
                    null, 0.0, null, newSgc, newTi, newKrn, newKt, ro);
        }

        throw new IllegalArgumentException("Unknown HSM command prefix: " + cmd);
    }

    @Override
    public String encodeResponse(HsmCommandResponse res) {
        String prefix = res.cmdPrefix() == null ? "SM" : res.cmdPrefix();
        if (!"00".equals(res.resultCode())) {
            return prefix + ":" + res.resultCode() + ",ERR," + (res.message() == null ? "FAILED" : res.message());
        }
        if ("SM".equals(prefix)) {
            return "SM:00,OK,MT-VHSM-1.0,EA07,READY";
        }
        if ("KC".equals(prefix)) {
            return "KC:00," + res.token1() + "," + res.token2();
        }
        if (res.tid() > 0) {
            return prefix + ":00," + res.token1() + ",TID=" + res.tid();
        }
        return prefix + ":00," + res.token1();
    }
}
