package com.lmflicker.app.core;

import java.util.Random;

/** Учебные сигналы, чтобы посмотреть приложение без прибора. */
public final class Demo {
    private Demo() {}

    private static double light(int kind, double t) {
        double s = Math.sin(2 * Math.PI * 100 * t);
        switch (kind) {
            case 0: return 1 + 0.12 * s;
            case 1: return 1 + 0.55 * s + 0.12 * Math.sin(4 * Math.PI * 100 * t + 1);
            case 2: return t * 240 % 1 < 0.4 ? 2.5 : 0;
            default: return 1;
        }
    }

    private static Flicker.Pass pass(int kind, int period) {
        Random noise = new Random();
        double rate = Flicker.sampleRate(period, 1), start = noise.nextDouble();
        int[] s = new int[Flicker.N];
        for (int i = 0; i < s.length; i++)
            s[i] = (int) Math.max(0, Math.round(29.74 + 160 * light(kind, start + i / rate) + 2 * noise.nextGaussian()));
        return Flicker.analyse(s, period, 0, 800, 1);
    }

    public static Flicker.Result measure(int kind) {
        Flicker.Pass broad = pass(kind, Flicker.BROAD);
        return Flicker.combine(broad, pass(kind, Flicker.nextPeriod(broad)));
    }
}
