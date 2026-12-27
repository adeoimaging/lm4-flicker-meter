package com.lmflicker.app;

import static org.junit.Assert.*;

import com.lmflicker.app.core.*;
import java.io.*;
import java.util.*;
import java.util.function.DoubleUnaryOperator;
import org.junit.Test;

public class CoreTest {
    private static final double DARK0 = 29.7412109375;

    /** Осциллограмма источника: light(t) в долях от среднего, шум как у настоящего прибора. */
    private static Flicker.Pass shoot(int period, double level, double noise, DoubleUnaryOperator light) {
        Random rnd = new Random(7);
        double rate = Flicker.sampleRate(period, 1);
        int[] s = new int[1024];
        for (int i = 0; i < 1024; i++) {
            double v = DARK0 + level * light.applyAsDouble(i / rate + 0.0013) + noise * rnd.nextGaussian();
            s[i] = (int) Math.max(0, Math.min(4095, Math.round(v)));
        }
        return Flicker.analyse(s, period, 0, 500, 1);
    }

    private static Flicker.Result measure(double level, double noise, DoubleUnaryOperator light) {
        Flicker.Pass broad = shoot(Flicker.BROAD, level, noise, light);
        int next = Flicker.nextPeriod(broad);
        return Flicker.combine(broad, next == 0 ? null : shoot(next, level, noise, light));
    }

    private static DoubleUnaryOperator sine(double f, double m) {
        return t -> 1 + m * Math.sin(2 * Math.PI * f * t);
    }

    private static DoubleUnaryOperator pwm(double f, double duty) {
        return t -> (t * f) % 1 < duty ? 1 / duty : 0;
    }

    @Test public void mainsRipple() {
        for (double f : new double[] {100, 120}) for (double m : new double[] {0.05, 0.2, 0.6}) {
            Flicker.Result r = measure(150, 2, sine(f, m));
            assertTrue(r.detected);
            assertEquals(f, r.frequency, 0.7);
            assertEquals(m * 100, r.depth, 1.5);
            assertEquals(m * 100, r.pulsation, 1.5);
            assertEquals(m > 0.1 ? Flicker.Risk.HIGH : Flicker.Risk.LOW, r.risk);
        }
    }

    @Test public void steadyLampIsNotFlickering() {
        for (double level : new double[] {30, 56, 190, 2000}) {
            Flicker.Result r = measure(level, 2.1, t -> 1);
            assertFalse("level " + level, r.detected);
            assertEquals(0, r.depth, 0);
            assertEquals(Flicker.Risk.NONE, r.risk);
        }
        // Приложение Opple в этом случае показало бы заметную модуляцию.
        assertEquals(8, measure(56, 2.1, t -> 1).main.rawDepth, 2);
    }

    @Test public void pwmDimming() {
        for (double f : new double[] {240, 1000, 1900}) {
            Flicker.Result r = measure(200, 2, pwm(f, 0.5));
            assertEquals(f, r.frequency, 2);
            assertTrue("depth " + r.depth, r.depth > 90);
            assertEquals(0.5, r.index, 0.06);
        }
    }

    @Test public void highFrequency() {
        Flicker.Result r = measure(200, 2, pwm(5000, 0.5));
        assertEquals(5000, r.frequency, 20);
        assertEquals(Flicker.Risk.NONE, r.risk);
        assertTrue(r.pulsation < 2);
        // 30 кГц в широком режиме видны как ложные 10,3 кГц.
        assertEquals(30000, measure(200, 2, sine(30000, 0.3)).frequency, 60);
    }

    @Test public void narrowPulses() {
        Flicker.Result r = measure(40, 2, pwm(200, 0.02));
        assertTrue(r.detected);
        assertEquals(200, r.frequency, 4);
        assertTrue(r.depth > 60);
        assertEquals(Flicker.Risk.HIGH, r.risk);
    }

    @Test public void slowFlicker() {
        Flicker.Result r = measure(150, 2, sine(12, 0.3));
        assertEquals(12, r.frequency, 2.5);
        assertEquals(30, r.depth, 5);
        assertEquals(Flicker.Risk.HIGH, r.risk);
    }

    /** Таблица, согласованная с автором приложения. */
    @Test public void scoreTable() {
        double[][] t = {{100, 2, 18}, {100, 10, 61}, {100, 30, 69}, {246.6, 99.5, 71}, {100, 100, 77},
            {50, 100, 89}, {10, 100, 100}, {5, 100, 100}, {1000, 100, 61.5}, {5000, 100, 18}, {20000, 100, 5}};
        for (double[] x : t) assertEquals(x[2], Flicker.score(x[0], x[1]), 0.51);
        for (double f = 1; f < 40000; f *= 1.07) for (double d = 0.05; d < 100; d *= 1.2) {
            double v = Flicker.score(f, d);
            Flicker.Risk r = Flicker.risk(f, d);
            assertEquals(f + " Гц " + d, r, v <= 30.1 && r == Flicker.Risk.NONE ? Flicker.Risk.NONE
                : v <= 60 ? Flicker.Risk.LOW : Flicker.Risk.HIGH);
        }
    }

    @Test public void scoreOfResults() {
        assertEquals(0, measure(190, 2.1, t -> 1).score, 0);
        assertEquals(-1, measure(4, 2.1, t -> 1).score, 0); // темно
        assertEquals(-1, measure(12, 2.1, t -> 1).score, 0); // мерцание могло утонуть в шуме
        assertEquals(66, measure(150, 2, sine(100, 0.2)).score, 1);
    }

    /** Картинка на экране: яркость плывёт или переключается, это не мерцание. */
    @Test public void changingPicture() {
        List<DoubleUnaryOperator> scenes = Arrays.asList(
            t -> 1 + 3 * (t - 0.07), t -> 1 - 2 * (t - 0.07), t -> t < 0.06 ? 0.7 : 1.3, t -> t < 0.013 ? 1.4 : 0.8,
            sine(3, 0.3), sine(1, 0.5));
        for (int i = 0; i < scenes.size(); i++) {
            DoubleUnaryOperator s = scenes.get(i);
            Flicker.Result r = measure(100, 2, s);
            assertFalse("scene " + i + " f=" + r.frequency, r.detected);
            assertTrue("scene " + i, r.unsteady);
            assertEquals(-1, r.score, 0);
            // Настоящее мерцание подсветки должно быть видно и на фоне смены картинки.
            Flicker.Result m = measure(100, 2, t -> s.applyAsDouble(t) * (1 + 0.25 * Math.sin(2 * Math.PI * 120 * t)));
            assertEquals("scene " + i, 120, m.frequency, 2);
            assertEquals("scene " + i, 25, m.depth, 12);
        }
    }

    /** Прибор держат в руке: освещённость слегка плывёт, но лампа ровная. */
    @Test public void handDrift() {
        Flicker.Result r = measure(190, 2, t -> 1 + 0.4 * t);
        assertFalse(r.detected);
        assertEquals(0, r.score, 0);
        Flicker.Result m = measure(190, 2, t -> (1 + 0.4 * t) * (1 + 0.2 * Math.sin(2 * Math.PI * 100 * t)));
        assertEquals(100, m.frequency, 1);
        assertEquals(20, m.depth, 2);
    }

    @Test public void frequencyCorrection() {
        assertEquals(1024.0 * 1024 / 150 * 0.95, Flicker.sampleRate(Flicker.FINE, 0.95), 1e-9);
    }

    /** Данные настоящего прибора из проекта lightmeter (MIT), см. THIRD_PARTY_NOTICES.md. */
    @Test public void realMeter() throws IOException {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(
                getClass().getResourceAsStream("/lm4-bench.txt")))) {
            String[] w = in.readLine().split(",");
            int[] dim = new int[1024];
            for (int i = 0; i < 1024; i++) dim[i] = Integer.parseInt(w[i]);
            Flicker.Pass p = Flicker.analyse(dim, Flicker.BROAD, 0, 7.3, 1);
            assertEquals(Flicker.Signal.TOO_DIM, p.signal);
            assertEquals(Flicker.Risk.UNKNOWN, Flicker.combine(p, null).risk);

            float[] k = Protocol.parseCalibration(hex(in.readLine()));
            Light[] l = new Light[3];
            for (int i = 0; i < 3; i++) {
                l[i] = new Light(Protocol.parseMeasurement(hex(in.readLine())), k);
                assertTrue(l[i].lux > 500 && l[i].lux < 3000);
                assertTrue(l[i].batteryPercent > 50);
            }
            // Эталонный Sekonic C-800 есть только для уставки 4000 К: 3982 К.
            // Для 2700 и 6500 К известна лишь уставка лампы, проверяем порядок.
            assertEquals(3982, l[1].cct, 100);
            assertTrue(l[0].cct < 3200 && l[2].cct > 5000);
        }
    }

    /** Страницы осциллограммы проходят путь от кадров Bluetooth до массива отсчётов. */
    @Test public void capturePages() {
        Protocol.Capture c = new Protocol.Capture(Flicker.BROAD);
        Protocol.Assembler a = new Protocol.Assembler();
        for (int page = 0; page < 4; page++) {
            byte[] m = new byte[11 + 25 + 65 * 6];
            m[9] = 0x0A; m[10] = 0x0B; m[12] = (byte) page; m[13] = 1;
            for (int i = 0; i < 260; i += 2) {
                int x = (page * 260 + i) * 3, y = x + 3, o = 36 + i / 2 * 3;
                m[o] = (byte) (x >> 4); m[o + 1] = (byte) (x << 4 | y >> 8 & 15); m[o + 2] = (byte) y;
            }
            byte[] whole = null;
            for (byte[] f : fragments(m)) whole = a.feed(f);
            assertArrayEquals(m, whole);
            assertEquals(page, c.add(whole));
        }
        assertTrue(c.complete());
        assertEquals(1, c.range);
        for (int i = 0; i < 1024; i++) assertEquals(i * 3, c.samples[i]);
    }

    static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    static List<byte[]> fragments(byte[] m) {
        int n = (m.length - 17 + 18) / 19 + 1, total = m.length + n + 2, off = 17;
        List<byte[]> out = new ArrayList<>();
        byte[] f = new byte[20];
        f[0] = (byte) 0x80; f[1] = (byte) (total >> 8); f[2] = (byte) total;
        System.arraycopy(m, 0, f, 3, 17);
        out.add(f);
        for (int i = 1; i < n; i++) {
            int len = Math.min(19, m.length - off);
            byte[] g = new byte[len + 1];
            g[0] = (byte) ((i == n - 1 ? 0xC0 : 0xA0) | i);
            System.arraycopy(m, off, g, 1, len);
            off += len;
            out.add(g);
        }
        return out;
    }

    @Test public void lostFragmentDropsMessage() {
        byte[] m = new byte[426];
        m[9] = 0x0A; m[10] = 0x0B;
        Protocol.Assembler a = new Protocol.Assembler();
        List<byte[]> f = fragments(m);
        f.remove(5);
        for (byte[] x : f) assertNull(a.feed(x));
        assertEquals(1, a.dropped);
        byte[] whole = null;
        for (byte[] x : fragments(m)) whole = a.feed(x);
        assertArrayEquals(m, whole);
    }

    /** Ожидаемые байты составлены вручную по описанию протокола. */
    @Test public void commandBytes() {
        assertArrayEquals(hex("0000110013000007000300000a0a000092"), Protocol.flickerCommand(7, Flicker.FINE));
        assertArrayEquals(hex("00000e0013000001000000000a00"), Protocol.command(Protocol.REQ_MEASURE, 1));
    }
}
