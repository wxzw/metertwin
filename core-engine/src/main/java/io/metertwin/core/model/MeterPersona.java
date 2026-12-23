package io.metertwin.core.model;

import lombok.Getter;

@Getter
public enum MeterPersona {
    RESIDENTIAL(
            "居民单相", "单相 220V · 早晚双高峰", 1, 221.2, 6.2, 0.97, false, 200, 3800,
            new double[]{0.18, 0.15, 0.14, 0.14, 0.16, 0.28, 0.65, 0.82, 0.45, 0.32, 0.30, 0.38,
                    0.42, 0.34, 0.30, 0.35, 0.48, 0.78, 0.98, 1.00, 0.88, 0.62, 0.35, 0.22}
    ),
    RESIDENTIAL_PV(
            "居民光伏", "单相双向 · 午间余电上网", 1, 224.6, 7.5, 0.99, true, 600, 2800,
            new double[]{0.16, 0.14, 0.13, 0.13, 0.15, 0.25, 0.52, 0.35, -0.25, -0.68, -0.92, -1.00,
                    -0.95, -0.78, -0.42, 0.15, 0.55, 0.85, 0.96, 0.90, 0.65, 0.38, 0.24, 0.18}
    ),
    COMMERCIAL(
            "商业三相", "三相四线 · 营业白昼高平台", 3, 220.4, 52.0, 0.93, false, 12000, 85000,
            new double[]{0.22, 0.20, 0.19, 0.19, 0.20, 0.25, 0.38, 0.62, 0.88, 0.96, 1.00, 0.98,
                    0.95, 0.97, 1.00, 0.98, 0.96, 0.95, 0.92, 0.88, 0.76, 0.48, 0.30, 0.24}
    ),
    INDUSTRIAL(
            "工业专变", "三相大负荷 · 全天高负载高无功", 3, 218.8, 215.0, 0.86, false, 120000, 900000,
            new double[]{0.76, 0.75, 0.74, 0.74, 0.76, 0.80, 0.88, 0.95, 0.98, 1.00, 0.99, 0.92,
                    0.88, 0.98, 1.00, 0.99, 0.97, 0.94, 0.90, 0.88, 0.86, 0.83, 0.79, 0.77}
    ),
    AGRICULTURAL(
            "农业排灌", "末端低压 · 时段性抽水启停", 3, 211.5, 34.0, 0.84, false, 1500, 18000,
            new double[]{0.04, 0.04, 0.04, 0.05, 0.15, 0.85, 0.98, 0.92, 0.60, 0.12, 0.06, 0.06,
                    0.08, 0.45, 0.95, 1.00, 0.88, 0.40, 0.08, 0.05, 0.04, 0.04, 0.04, 0.04}
    );

    private final String label;
    private final String summary;
    private final int phases;
    private final double baseVoltage;
    private final double baseCurrent;
    private final double powerFactor;
    private final boolean pvExport;
    private final double minInitKwh;
    private final double maxInitKwh;
    private final double[] hourlyWeights;

    MeterPersona(String label, String summary, int phases, double baseVoltage, double baseCurrent,
                 double powerFactor, boolean pvExport, double minInitKwh, double maxInitKwh,
                 double[] hourlyWeights) {
        this.label = label;
        this.summary = summary;
        this.phases = phases;
        this.baseVoltage = baseVoltage;
        this.baseCurrent = baseCurrent;
        this.powerFactor = powerFactor;
        this.pvExport = pvExport;
        this.minInitKwh = minInitKwh;
        this.maxInitKwh = maxInitKwh;
        this.hourlyWeights = hourlyWeights;
    }

    public double[] getHourlyWeightsCopy() {
        return hourlyWeights.clone();
    }
}
