package com.lmflicker.app.core;

/** Освещённость, цветовая температура и заряд по показаниям датчика. */
public final class Light {
    // Матрица XYZ из набора коэффициентов Opple LightmasterIVCoeff_20231115.
    private static final double[][] XYZ = {
        {-0.873112331303128, 0.805269469275936, -0.14141487926448, 0.0341236934045446, 0.290053924131123, 0.681542877395036, 0.237949611300369, -0.0216220125618065},
        {-0.892318403241807, 0.283584501574269, -0.142426509016336, 0.670437256572805, 0.619588489202499, 0.436347226426992, 0.0482937353635748, -0.00263886395266582},
        {-1.60374782255152, 3.11179541056893, 0.945597350971534, -0.0788297890447575, 0.103830669638194, -0.0824849988110418, -0.0071035486372898, -0.0659551443269493},
    };

    public final double lux;
    /** Цветовая температура, К; 0, если света мало. */
    public final double cct;
    public final int batteryPercent;

    public Light(Protocol.Measurement m, float[] k) {
        double[] v = new double[3];
        for (int r = 0; r < 3; r++) {
            for (int i = 0; i < 8; i++) v[r] += XYZ[r][i] * m.raw[i] * (k == null ? 1 : k[i]);
            v[r] = Math.max(0, v[r]);
        }
        lux = v[1];
        double sum = v[0] + v[1] + v[2], t = 0;
        if (lux >= 5) {
            double x = v[0] / sum, y = v[1] / sum;
            double n = (x - 0.3320) / (0.1858 - y); // формула Маккэми
            t = 449 * n * n * n + 3525 * n * n + 6823.3 * n + 5520.33;
        }
        cct = t > 1000 && t < 25000 ? t : 0;
        batteryPercent = battery(m.battery);
    }

    /** Две прошивки отдают заряд в разных единицах; диапазоны не пересекаются. */
    static int battery(int raw) {
        if (raw <= 0) return -1;
        // Новая прошивка: четверти милливольта одной литиевой ячейки, оценка грубая.
        double p = raw < 2000 ? (raw * 4 - 3300) / 8.5 : (raw - 3027) / 2.7;
        return (int) Math.round(Math.max(1, Math.min(100, p)));
    }
}
