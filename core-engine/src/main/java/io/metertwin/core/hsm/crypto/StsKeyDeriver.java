package io.metertwin.core.hsm.crypto;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import java.util.HexFormat;
import java.util.Locale;

/**
 * IEC 62055-41 DKGA02 Decoder Key Derivation & DDTK factory default key support.
 */
public final class StsKeyDeriver {

    public static final String DEFAULT_DDTK_HEX = "5A5A5A5A5A5A5A5A";

    private StsKeyDeriver() {
    }

    public static byte[] deriveDecoderKey(
            String drn,
            String defaultIin,
            String sgc,
            int ti,
            int krn,
            int kt,
            String vendingKeyHex,
            String ddtkHex) {
        if (kt == 1) {
            String ddtk = (ddtkHex == null || ddtkHex.isBlank()) ? DEFAULT_DDTK_HEX : ddtkHex;
            return applyOddParity(parseHex8(ddtk));
        }
        byte[] vk = applyOddParity(parseHex8(vendingKeyHex));
        byte[] panBlock = StsPanUtil.buildPanBlock(drn, defaultIin);
        byte[] ctrlBlock = buildControlBlock(kt, sgc, ti, krn, vk);
        byte[] xored = new byte[8];
        for (int i = 0; i < 8; i++) {
            xored[i] = (byte) (panBlock[i] ^ ctrlBlock[i]);
        }
        byte[] rawDk = desEncryptSingleBlock(vk, xored);
        return applyOddParity(rawDk);
    }

    public static String deriveDecoderKeyHex(
            String drn,
            String defaultIin,
            String sgc,
            int ti,
            int krn,
            int kt,
            String vendingKeyHex,
            String ddtkHex) {
        return toHex(deriveDecoderKey(drn, defaultIin, sgc, ti, krn, kt, vendingKeyHex, ddtkHex));
    }

    /**
     * Builds 64-bit Control Block: KT(1) + SGC(6) + TI(2) + KRN(1) + 6 padding hex nibbles from VK.
     */
    public static byte[] buildControlBlock(int kt, String sgc, int ti, int krn, byte[] vk) {
        String sgc6 = normalizeDigits(sgc, 6, "999999");
        int clampedKt = Math.max(0, Math.min(3, kt));
        int clampedTi = Math.max(1, Math.min(99, ti));
        int clampedKrn = Math.max(1, Math.min(9, krn));
        String vkHex = toHex(vk);
        String pad6 = vkHex.length() >= 6 ? vkHex.substring(vkHex.length() - 6) : "FFFFFF";
        String ctrl16 = String.format(Locale.ROOT, "%1d%s%02d%1d%s", clampedKt, sgc6, clampedTi, clampedKrn, pad6);
        return StsPanUtil.bcd16ToBytes8(ctrl16);
    }

    public static byte[] desEncryptSingleBlock(byte[] key8, byte[] block8) {
        try {
            Cipher cipher = Cipher.getInstance("DES/ECB/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key8, "DES"));
            return cipher.doFinal(block8);
        } catch (Exception e) {
            throw new IllegalStateException("STS DES block encrypt failed", e);
        }
    }

    public static byte[] desDecryptSingleBlock(byte[] key8, byte[] block8) {
        try {
            Cipher cipher = Cipher.getInstance("DES/ECB/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key8, "DES"));
            return cipher.doFinal(block8);
        } catch (Exception e) {
            throw new IllegalStateException("STS DES block decrypt failed", e);
        }
    }

    /**
     * Adjusts LSB of each byte so every byte has odd bit parity (standard 64-bit DES key representation).
     */
    public static byte[] applyOddParity(byte[] key8) {
        byte[] out = new byte[8];
        for (int i = 0; i < 8; i++) {
            int b = key8[i] & 0xFE;
            int ones = Integer.bitCount(b);
            out[i] = (byte) ((ones % 2 == 0) ? (b | 0x01) : b);
        }
        return out;
    }

    public static byte[] parseHex8(String hex) {
        if (hex == null) {
            throw new IllegalArgumentException("Key hex cannot be null");
        }
        String clean = hex.replaceAll("[^0-9A-Fa-f]", "");
        if (clean.length() < 16) {
            clean = clean + "A".repeat(16 - clean.length());
        } else if (clean.length() > 16) {
            clean = clean.substring(0, 16);
        }
        return HexFormat.of().parseHex(clean);
    }

    public static String toHex(byte[] bytes) {
        return HexFormat.of().withUpperCase().formatHex(bytes);
    }

    private static String normalizeDigits(String raw, int len, String fallback) {
        String d = StsPanUtil.extractDigits(raw);
        if (d.isEmpty()) {
            d = fallback;
        }
        if (d.length() < len) {
            return "0".repeat(len - d.length()) + d;
        }
        return d.substring(0, len);
    }
}
