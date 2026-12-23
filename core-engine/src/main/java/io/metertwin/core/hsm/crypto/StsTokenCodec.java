package io.metertwin.core.hsm.crypto;

import io.metertwin.core.hsm.model.StsDecodedToken;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Locale;

/**
 * IEC 62055-41 66-bit STS Token encoder & decoder (EA07 64-bit block cipher + CRC-16 + Class-bit transposition).
 */
public final class StsTokenCodec {

    private static final BigInteger MAX_66_BIT = BigInteger.ONE.shiftLeft(66).subtract(BigInteger.ONE);
    private static final long EPOCH_1993_SEC = ZonedDateTime.of(1993, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC).toEpochSecond();
    private static final long EPOCH_2014_SEC = ZonedDateTime.of(2014, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC).toEpochSecond();

    private StsTokenCodec() {
    }

    public static long computeTid(Instant now, int baseDateYear) {
        long baseSec = (baseDateYear == 1993) ? EPOCH_1993_SEC : EPOCH_2014_SEC;
        long diffMin = (now.getEpochSecond() - baseSec) / 60L;
        if (diffMin < 1L) {
            diffMin = 1L;
        }
        return diffMin & 0xFF_FFFFL;
    }

    public static String tidToUtcString(long tid, int baseDateYear) {
        if (tid <= 0) {
            return "-";
        }
        long baseSec = (baseDateYear == 1993) ? EPOCH_1993_SEC : EPOCH_2014_SEC;
        Instant ts = Instant.ofEpochSecond(baseSec + (tid & 0xFF_FFFFL) * 60L);
        return DateTimeFormatter.ISO_INSTANT.format(ts);
    }

    public static String formatToken20(String digits20) {
        String d = StsPanUtil.extractDigits(digits20);
        if (d.length() != 20) {
            return digits20;
        }
        return d.substring(0, 4) + "-" + d.substring(4, 8) + "-" + d.substring(8, 12)
                + "-" + d.substring(12, 16) + "-" + d.substring(16, 20);
    }

    /**
     * Generates a Class 0 Credit Transfer 20-digit STS Token.
     */
    public static String generateCreditToken(
            byte[] decoderKey8,
            int subClass,
            double amountUnits,
            long tid,
            int rnd,
            boolean corruptCrc) {
        int sc = subClass & 0x0F;
        int r = rnd & 0x0F;
        long t24 = tid & 0xFF_FFFFL;
        int amountReg16 = StsAmountCodec.encodeUnitsTenths(amountUnits) & 0xFFFF;
        long payload48 = ((long) sc << 44)
                | ((long) r << 40)
                | (t24 << 16)
                | (amountReg16 & 0xFFFFL);
        return encrypt66ToDigits20(decoderKey8, 0, payload48, corruptCrc);
    }

    /**
     * Generates Management / Reset / Test single 20-digit STS Token:
     * CLEAR_CREDIT (Class 2, SubClass 1), CLEAR_TAMPER (Class 2, SubClass 5),
     * SET_MAX_POWER (Class 2, SubClass 0, paramKw in kW -> encoded as Watts),
     * METER_TEST (Class 1, SubClass 0).
     */
    public static String generateManagementToken(
            byte[] decoderKey8,
            String action,
            double paramValue,
            long tid,
            int rnd,
            boolean corruptCrc) {
        String act = action == null ? "CLEAR_CREDIT" : action.trim().toUpperCase(Locale.ROOT);
        int r = rnd & 0x0F;
        long t24 = tid & 0xFF_FFFFL;

        if ("METER_TEST".equals(act) || "TEST".equals(act)) {
            long control36 = paramValue > 0 ? ((long) paramValue & 0xF_FFFF_FFFFL) : 0xF_FFFF_FFFFL;
            long payload48 = ((0L) << 44) | ((long) r << 40) | (control36 << 4);
            return encrypt66ToDigits20(decoderKey8, 1, payload48, corruptCrc);
        }

        int subClass;
        int reg16;
        switch (act) {
            case "CLEAR_CREDIT", "1" -> {
                subClass = 1;
                reg16 = 0x0000;
            }
            case "CLEAR_TAMPER", "5" -> {
                subClass = 5;
                reg16 = 0x0000;
            }
            case "SET_MAX_POWER", "MAX_POWER", "0" -> {
                subClass = 0;
                // Accept kW (e.g. 10.0 -> 10000 W) or raw Watts if > 500
                long watts = paramValue > 500.0 ? Math.round(paramValue) : Math.round(Math.max(0.1, paramValue) * 1000.0);
                reg16 = StsAmountCodec.encodeIntegerTicks(watts) & 0xFFFF;
            }
            default -> throw new IllegalArgumentException("Unsupported STS management action: " + action);
        }

        long payload48 = ((long) (subClass & 0x0F) << 44)
                | ((long) r << 40)
                | (t24 << 16)
                | (reg16 & 0xFFFFL);
        return encrypt66ToDigits20(decoderKey8, 2, payload48, corruptCrc);
    }

    /**
     * Generates Key Change Token pair [KCT1, KCT2] encrypted under oldDecoderKey8, embedding newDecoderKey8.
     */
    public static String[] generateKeyChangeTokens(
            byte[] oldDecoderKey8,
            byte[] newDecoderKey8,
            int newKrn,
            int newKt,
            int newTi,
            boolean rolloverTid,
            boolean corruptCrc) {
        if (newDecoderKey8 == null || newDecoderKey8.length != 8) {
            throw new IllegalArgumentException("New Decoder Key must be 8 bytes");
        }
        long nkho = ByteBuffer.wrap(newDecoderKey8, 0, 4).getInt() & 0xFFFF_FFFFL;
        long nklo = ByteBuffer.wrap(newDecoderKey8, 4, 4).getInt() & 0xFFFF_FFFFL;

        // KCT1: Class 2, SubClass 3 (0011)
        // [47..44]=3, [43]=RO, [42]=0, [41..40]=KT, [39..36]=KRN, [35..32]=KEN_HO(0), [31..0]=NKHO
        int roBit = rolloverTid ? 1 : 0;
        int flagsNibble = (roBit << 3) | (newKt & 0x03);
        int krnNibble = Math.max(1, Math.min(9, newKrn)) & 0x0F;
        long payloadKct1 = (3L << 44)
                | ((long) (flagsNibble & 0x0F) << 40)
                | ((long) krnNibble << 36)
                | nkho;

        // KCT2: Class 2, SubClass 4 (0100)
        // [47..44]=4, [43..40]=KEN_LO(0), [39..32]=TI(8b), [31..0]=NKLO
        int tiByte = Math.max(1, Math.min(99, newTi)) & 0xFF;
        long payloadKct2 = (4L << 44)
                | ((long) tiByte << 32)
                | nklo;

        String kct1 = encrypt66ToDigits20(oldDecoderKey8, 2, payloadKct1, corruptCrc);
        String kct2 = encrypt66ToDigits20(oldDecoderKey8, 2, payloadKct2, corruptCrc);
        return new String[]{kct1, kct2};
    }

    /**
     * Decrypts a 20-digit STS Token under candidate decoderKey8 and validates its 50-bit CRC-16.
     */
    public static StsDecodedToken decodeToken(String rawToken, byte[] decoderKey8, int baseDateYear) {
        String digits = StsPanUtil.extractDigits(rawToken);
        if (digits.length() != 20) {
            throw new IllegalArgumentException("STS Token 必须为 20 位十进制数字（当前 " + digits.length() + " 位）");
        }
        BigInteger bi = new BigInteger(digits);
        if (bi.compareTo(BigInteger.ZERO) < 0 || bi.compareTo(MAX_66_BIT) > 0) {
            throw new IllegalArgumentException("STS Token 超出 66-bit 有效数值范围");
        }

        // Reverse IEC 62055-41 Clause 6.5.3 Class-bit transposition (b65..b64 <-> b28..b27)
        int top2 = bi.shiftRight(64).intValue() & 0x03;
        long transposedLow64 = bi.longValue();
        int tokenClass = (int) ((transposedLow64 >>> 27) & 0x03L);
        long c64 = (transposedLow64 & ~(0x03L << 27)) | (((long) top2) << 27);

        byte[] plainBytes = StsKeyDeriver.desDecryptSingleBlock(decoderKey8, longToBytes8(c64));
        long p64 = bytes8ToLong(plainBytes);
        long payload48 = p64 >>> 16;
        int actualCrc = (int) (p64 & 0xFFFFL);
        int expectedCrc = computeStsCrc16(tokenClass, payload48);
        boolean crcValid = (actualCrc == expectedCrc);

        int subClass = (int) ((payload48 >>> 44) & 0x0FL);
        StsDecodedToken.StsDecodedTokenBuilder b = StsDecodedToken.builder()
                .rawDigits(digits)
                .formattedToken(formatToken20(digits))
                .tokenClass(tokenClass)
                .subClass(subClass)
                .crcValid(crcValid)
                .expectedCrcHex(String.format(Locale.ROOT, "0x%04X", expectedCrc))
                .actualCrcHex(String.format(Locale.ROOT, "0x%04X", actualCrc));

        if (tokenClass == 0) {
            int rnd = (int) ((payload48 >>> 40) & 0x0FL);
            long tid = (payload48 >>> 16) & 0xFF_FFFFL;
            int reg16 = (int) (payload48 & 0xFFFFL);
            double units = StsAmountCodec.decodeUnitsTenths(reg16);
            b.tokenType("CREDIT")
                    .typeLabel(subClass == 3 ? "CREDIT_CURRENCY (购电金额充值)" : "CREDIT_ELECTRICITY (购电电量充值)")
                    .rnd(rnd)
                    .tid(tid)
                    .tidUtcTime(tidToUtcString(tid, baseDateYear))
                    .transferUnits(units);
        } else if (tokenClass == 1) {
            int rnd = (int) ((payload48 >>> 40) & 0x0FL);
            b.tokenType("METER_TEST")
                    .typeLabel("METER_TEST (电表自检测试码)")
                    .rnd(rnd)
                    .tid(0L)
                    .tidUtcTime("-")
                    .transferUnits(0.0);
        } else if (tokenClass == 2) {
            if (subClass == 3) {
                int flags = (int) ((payload48 >>> 40) & 0x0FL);
                boolean ro = ((flags >>> 3) & 0x01) == 1;
                int newKt = flags & 0x03;
                int newKrn = (int) ((payload48 >>> 36) & 0x0FL);
                int nkho = (int) (payload48 & 0xFFFF_FFFFL);
                String halfHex = String.format(Locale.ROOT, "%08X", nkho);
                b.tokenType("KEY_CHANGE_1")
                        .typeLabel("KEY_CHANGE_1 (密钥重置第1码 · 高32位密钥)")
                        .rolloverTid(ro)
                        .newKt(newKt)
                        .newKrn(newKrn)
                        .keyHalfHex(halfHex)
                        .tid(0L)
                        .tidUtcTime("-");
            } else if (subClass == 4) {
                int newTi = (int) ((payload48 >>> 32) & 0xFFL);
                int nklo = (int) (payload48 & 0xFFFF_FFFFL);
                String halfHex = String.format(Locale.ROOT, "%08X", nklo);
                b.tokenType("KEY_CHANGE_2")
                        .typeLabel("KEY_CHANGE_2 (密钥重置第2码 · 低32位密钥)")
                        .newTi(newTi)
                        .keyHalfHex(halfHex)
                        .tid(0L)
                        .tidUtcTime("-");
            } else {
                int rnd = (int) ((payload48 >>> 40) & 0x0FL);
                long tid = (payload48 >>> 16) & 0xFF_FFFFL;
                int reg16 = (int) (payload48 & 0xFFFFL);
                b.rnd(rnd).tid(tid).tidUtcTime(tidToUtcString(tid, baseDateYear));
                switch (subClass) {
                    case 0 -> {
                        double kw = StsAmountCodec.decodeTicks(reg16) / 1000.0;
                        b.tokenType("SET_MAX_POWER")
                                .typeLabel("SET_MAX_POWER (设置最大功率限流)")
                                .transferUnits(kw);
                    }
                    case 1 -> b.tokenType("CLEAR_CREDIT")
                            .typeLabel("CLEAR_CREDIT (余额清零重置)")
                            .transferUnits(0.0);
                    case 5 -> b.tokenType("CLEAR_TAMPER")
                            .typeLabel("CLEAR_TAMPER (清除窃电/开盖告警重置)")
                            .transferUnits(0.0);
                    default -> b.tokenType("UNKNOWN")
                            .typeLabel("MANAGEMENT_SUB_" + subClass)
                            .transferUnits(reg16);
                }
            }
        } else {
            b.tokenType("UNKNOWN").typeLabel("RESERVED_CLASS_3").tid(0L).tidUtcTime("-");
        }
        return b.build();
    }

    private static String encrypt66ToDigits20(byte[] decoderKey8, int tokenClass, long payload48, boolean corruptCrc) {
        int cls2 = tokenClass & 0x03;
        long p48 = payload48 & 0xFFFF_FFFF_FFFFL;
        int crc16 = computeStsCrc16(cls2, p48);
        if (corruptCrc) {
            crc16 ^= 0xFFFF;
        }
        long p64 = (p48 << 16) | (crc16 & 0xFFFFL);
        byte[] cBytes = StsKeyDeriver.desEncryptSingleBlock(decoderKey8, longToBytes8(p64));
        long c64 = bytes8ToLong(cBytes);

        // IEC 62055-41 Clause 6.5.3 Class-bit transposition: move original b28..b27 to b65..b64, insert Class at b28..b27
        int orig28_27 = (int) ((c64 >>> 27) & 0x03L);
        long transposedLow64 = (c64 & ~(0x03L << 27)) | (((long) cls2) << 27);

        byte[] raw9 = new byte[9];
        raw9[0] = (byte) orig28_27;
        byte[] low8 = longToBytes8(transposedLow64);
        System.arraycopy(low8, 0, raw9, 1, 8);
        BigInteger bi = new BigInteger(1, raw9);
        String dec = bi.toString(10);
        if (dec.length() < 20) {
            dec = "0".repeat(20 - dec.length()) + dec;
        }
        return dec;
    }

    /**
     * IEC 62055-41 Annex B 16-bit CRC (reflected polynomial 0xA001, init 0xFFFF) over 7 right-justified octets (50 bits).
     */
    public static int computeStsCrc16(int tokenClass, long payload48) {
        byte[] data7 = new byte[7];
        data7[0] = (byte) (tokenClass & 0x03);
        data7[1] = (byte) ((payload48 >>> 40) & 0xFF);
        data7[2] = (byte) ((payload48 >>> 32) & 0xFF);
        data7[3] = (byte) ((payload48 >>> 24) & 0xFF);
        data7[4] = (byte) ((payload48 >>> 16) & 0xFF);
        data7[5] = (byte) ((payload48 >>> 8) & 0xFF);
        data7[6] = (byte) (payload48 & 0xFF);

        int crc = 0xFFFF;
        for (byte b : data7) {
            crc ^= (b & 0xFF);
            for (int bit = 0; bit < 8; bit++) {
                if ((crc & 0x0001) != 0) {
                    crc = (crc >>> 1) ^ 0xA001;
                } else {
                    crc >>>= 1;
                }
            }
        }
        return crc & 0xFFFF;
    }

    public static byte[] combineKeyHalves(String nkhoHex8, String nkloHex8) {
        return HexFormat.of().parseHex(nkhoHex8 + nkloHex8);
    }

    private static byte[] longToBytes8(long v) {
        return ByteBuffer.allocate(8).putLong(v).array();
    }

    private static long bytes8ToLong(byte[] b) {
        return ByteBuffer.wrap(b).getLong();
    }
}
