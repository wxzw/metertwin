package io.metertwin.core.hsm.crypto;

/**
 * IEC 62055-41 Clause 6.4.1 16-bit floating-point transfer amount codec.
 * High 2 bits = exponent e (0..3), low 14 bits = mantissa m (0..16383).
 */
public final class StsAmountCodec {

    private static final long BASE_E1 = 16_384L;
    private static final long BASE_E2 = 16_384L + 163_840L;          // 180,224
    private static final long BASE_E3 = 180_224L + 1_638_400L;       // 1,818,624
    public static final long MAX_TICKS = BASE_E3 + 16_383L * 1_000L; // 18,201,624

    private StsAmountCodec() {
    }

    /**
     * Encodes electricity units (resolution 0.1 kWh/unit, e.g. 100.5 -> 1005 ticks) into 16-bit STS register.
     */
    public static int encodeUnitsTenths(double units) {
        if (units < 0) {
            throw new IllegalArgumentException("STS transfer amount cannot be negative: " + units);
        }
        long ticks = Math.round(units * 10.0);
        return encodeTicks(ticks);
    }

    public static double decodeUnitsTenths(int reg16) {
        return decodeTicks(reg16) / 10.0;
    }

    /**
     * Encodes integer power limit in Watts (resolution 1 W) into 16-bit STS register.
     */
    public static int encodeIntegerTicks(long ticks) {
        return encodeTicks(ticks);
    }

    public static long decodeTicks(int reg16) {
        int u16 = reg16 & 0xFFFF;
        int e = (u16 >>> 14) & 0x03;
        long m = u16 & 0x3FFF;
        return switch (e) {
            case 0 -> m;
            case 1 -> BASE_E1 + m * 10L;
            case 2 -> BASE_E2 + m * 100L;
            case 3 -> BASE_E3 + m * 1_000L;
            default -> m;
        };
    }

    public static int encodeTicks(long ticks) {
        if (ticks < 0 || ticks > MAX_TICKS) {
            throw new IllegalArgumentException("STS transfer ticks out of 16-bit range [0.." + MAX_TICKS + "]: " + ticks);
        }
        int e;
        long m;
        if (ticks < BASE_E1) {
            e = 0;
            m = ticks;
        } else if (ticks < BASE_E2) {
            e = 1;
            m = Math.min(16_383L, Math.round((ticks - BASE_E1) / 10.0));
        } else if (ticks < BASE_E3) {
            e = 2;
            m = Math.min(16_383L, Math.round((ticks - BASE_E2) / 100.0));
        } else {
            e = 3;
            m = Math.min(16_383L, Math.round((ticks - BASE_E3) / 1_000.0));
        }
        return ((e & 0x03) << 14) | ((int) m & 0x3FFF);
    }
}
