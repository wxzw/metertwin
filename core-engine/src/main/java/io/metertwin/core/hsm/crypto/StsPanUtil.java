package io.metertwin.core.hsm.crypto;

import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

/**
 * IEC 62055-41 DRN / PAN normalization, Luhn check-digit calculation, and 64-bit PAN Block builder.
 */
public final class StsPanUtil {

    private StsPanUtil() {
    }

    public static String extractDigits(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replaceAll("[^0-9]", "");
    }

    /**
     * Normalizes any meter logical address or DRN into a deterministic 11- or 13-digit DRN string.
     * Preserves explicit 11- or 13-digit inputs verbatim so test meter numbers without strict Luhn still match.
     */
    public static String normalizeDrn(String rawAddrOrDrn) {
        String digits = extractDigits(rawAddrOrDrn);
        if (digits.isEmpty()) {
            CRC32 crc = new CRC32();
            byte[] bytes = rawAddrOrDrn == null ? new byte[0] : rawAddrOrDrn.trim().getBytes(StandardCharsets.UTF_8);
            crc.update(bytes);
            digits = String.format("%010d", crc.getValue() % 10_000_000_000L);
        }
        if (digits.length() == 11 || digits.length() == 13) {
            return digits;
        }
        if (digits.length() < 10) {
            String base10 = "0".repeat(10 - digits.length()) + digits;
            return base10 + computeLuhnCheckDigit(base10);
        }
        if (digits.length() == 10) {
            return digits + computeLuhnCheckDigit(digits);
        }
        if (digits.length() == 12) {
            return digits + computeLuhnCheckDigit(digits);
        }
        // > 13 digits: take rightmost 13 digits
        return digits.substring(digits.length() - 13);
    }

    public static char computeLuhnCheckDigit(String numberWithoutCheck) {
        int sum = 0;
        boolean doubleIt = true;
        for (int i = numberWithoutCheck.length() - 1; i >= 0; i--) {
            int d = numberWithoutCheck.charAt(i) - '0';
            if (doubleIt) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
            doubleIt = !doubleIt;
        }
        int check = (10 - (sum % 10)) % 10;
        return (char) ('0' + check);
    }

    public static boolean isValidLuhn(String digits) {
        if (digits == null || digits.length() < 2 || !digits.matches("\\d+")) {
            return false;
        }
        String body = digits.substring(0, digits.length() - 1);
        return computeLuhnCheckDigit(body) == digits.charAt(digits.length() - 1);
    }

    /**
     * Builds the 64-bit (16 BCD nibbles = 8 bytes) PAN block per IEC 62055-41 DKGA02:
     * - 11-digit DRN -> 6-digit IIN (e.g. 600727) + first 10 digits of DRN (dropping check digit)
     * - 13-digit DRN -> 4-digit IIN (e.g. 0000 or last 4 of IIN) + first 12 digits of DRN
     */
    public static byte[] buildPanBlock(String rawAddrOrDrn, String defaultIin) {
        String drn = normalizeDrn(rawAddrOrDrn);
        String iinDigits = extractDigits(defaultIin);
        if (iinDigits.isEmpty()) {
            iinDigits = "600727";
        }
        String pan16;
        if (drn.length() == 13) {
            String iin4 = iinDigits.length() >= 4
                    ? iinDigits.substring(iinDigits.length() - 4)
                    : ("0".repeat(4 - iinDigits.length()) + iinDigits);
            pan16 = iin4 + drn.substring(0, 12);
        } else {
            String iin6 = iinDigits.length() >= 6
                    ? iinDigits.substring(0, 6)
                    : ("0".repeat(6 - iinDigits.length()) + iinDigits);
            pan16 = iin6 + drn.substring(0, 10);
        }
        return bcd16ToBytes8(pan16);
    }

    public static byte[] bcd16ToBytes8(String digits16) {
        if (digits16 == null || digits16.length() != 16) {
            throw new IllegalArgumentException("Expected 16 decimal/hex digits for 64-bit block, got: " + digits16);
        }
        byte[] out = new byte[8];
        for (int i = 0; i < 8; i++) {
            int hi = Character.digit(digits16.charAt(i * 2), 16);
            int lo = Character.digit(digits16.charAt(i * 2 + 1), 16);
            if (hi < 0) hi = 0;
            if (lo < 0) lo = 0;
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }
}
