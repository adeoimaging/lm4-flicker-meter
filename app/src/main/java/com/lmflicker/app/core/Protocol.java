package com.lmflicker.app.core;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Протокол Opple Light Master IV поверх Nordic UART.
 * Сообщение = заголовок 11 байт + тело, нарезанное на BLE-кадры до 20 байт.
 */
public final class Protocol {
    private Protocol() {}

    public static final String SERVICE = "6e400001-b5a3-f393-e0a9-e50e24dcca9e";
    /** Уведомления; прибор принимает команды в эту же характеристику. */
    public static final String TX = "6e400003-b5a3-f393-e0a9-e50e24dcca9e";
    public static final String RX = "6e400002-b5a3-f393-e0a9-e50e24dcca9e";
    public static final int OPPLE_COMPANY_ID = 0x0539;

    public static final int REQ_MEASURE = 0x0A00, RES_MEASURE = 0x0A01;
    public static final int REQ_CALIBRATION = 0x0A04, RES_CALIBRATION = 0x0A05;
    public static final int REQ_FLICKER = 0x0A0A, RES_FLICKER = 0x0A0B;

    public static final int HEADER = 11;
    public static final int SAMPLES = 1024;
    private static final int PAGE_STRIDE = 260;
    private static final int WAVE_OFFSET = 25;

    /** Готовый BLE-кадр команды. Все наши команды короткие и помещаются в один кадр. */
    public static byte[] command(int opcode, int seq, byte... body) {
        int len = HEADER + body.length;
        if (len >= 17) throw new IllegalArgumentException("body too long");
        byte[] f = new byte[3 + len];
        f[2] = (byte) (len + 3);
        f[4] = 0x13;
        f[7] = (byte) seq;
        f[9] = (byte) body.length;
        f[12] = (byte) (opcode >> 8);
        f[13] = (byte) opcode;
        System.arraycopy(body, 0, f, 14, body.length);
        return f;
    }

    public static byte[] flickerCommand(int seq, int period) {
        return command(REQ_FLICKER, seq, (byte) 0, (byte) (period >> 8), (byte) period);
    }

    /** Собирает сообщения из кадров; при потере кадра сообщение отбрасывается целиком. */
    public static final class Assembler {
        private ByteArrayOutputStream buf;
        private int expected, received, next;
        /** Сколько сообщений потеряно из-за пропавших кадров. */
        public int dropped;

        public void reset() { buf = null; }

        public byte[] feed(byte[] f) {
            if (f == null || f.length == 0) return null;
            int type = f[0] & 0xE0;
            if (type == 0x00) {
                drop();
                return f.length <= 3 ? null : java.util.Arrays.copyOfRange(f, 3, f.length);
            }
            if (type == 0x80) {
                drop();
                if (f.length < 3) return null;
                buf = new ByteArrayOutputStream(512);
                buf.write(f, 3, f.length - 3);
                expected = u16(f, 1);
                received = f.length;
                next = 1;
                return null;
            }
            if (buf == null || (type != 0xA0 && type != 0xC0)) return null;
            if ((f[0] & 0x1F) != (next & 0x1F)) {
                drop();
                return null;
            }
            next++;
            buf.write(f, 1, f.length - 1);
            received += f.length;
            if (type == 0xA0) return null;
            if (expected != 0 && received != expected) {
                drop();
                return null;
            }
            byte[] out = buf.toByteArray();
            buf = null;
            return out;
        }

        private void drop() {
            if (buf != null) dropped++;
            buf = null;
        }
    }

    public static int opcode(byte[] m) {
        return m == null || m.length < HEADER ? 0 : u16(m, 9);
    }

    static int u16(byte[] b, int i) { return ((b[i] & 0xFF) << 8) | (b[i + 1] & 0xFF); }

    /** Показание датчика: 9 каналов AS7341 и заряд батареи. */
    public static final class Measurement {
        public final int[] raw = new int[9];
        public int battery;

        static Measurement at(byte[] m, int off) {
            Measurement r = new Measurement();
            for (int i = 0; i < 9; i++) r.raw[i] = u16(m, off + 2 * i);
            r.battery = u16(m, off + 20);
            return r;
        }
    }

    public static Measurement parseMeasurement(byte[] m) {
        return m == null || m.length < HEADER + 23 ? null : Measurement.at(m, HEADER + 1);
    }

    /** Девять заводских коэффициентов конкретного экземпляра. */
    public static float[] parseCalibration(byte[] m) {
        if (m == null || m.length < HEADER + 37) return null;
        ByteBuffer b = ByteBuffer.wrap(m).order(ByteOrder.LITTLE_ENDIAN);
        float[] k = new float[9];
        for (int i = 0; i < 9; i++) {
            float v = b.getFloat(HEADER + 1 + 4 * i);
            k[i] = Float.isNaN(v) || Float.isInfinite(v) ? 1f : v;
        }
        return k;
    }

    /** Осциллограмма из 1024 отсчётов, приходящая четырьмя страницами. */
    public static final class Capture {
        public final int period;
        public final int[] samples = new int[SAMPLES];
        public int range;
        public Measurement light;
        private int pages;

        public Capture(int period) { this.period = period; }

        /** @return номер страницы или -1, если сообщение не разобрано */
        public int add(byte[] m) {
            if (m == null || m.length < HEADER + WAVE_OFFSET + 6) return -1;
            int page = m[HEADER + 1] & 0xFF;
            if (page > 3) return -1;
            int start = page * PAGE_STRIDE;
            int want = Math.min(PAGE_STRIDE, SAMPLES - start);
            int p = HEADER + WAVE_OFFSET;
            if ((m.length - p) / 6 * 4 < want) return -1;
            for (int i = 0; i < want; i += 4, p += 6) {
                int a = u16(m, p), b = u16(m, p + 2), c = u16(m, p + 4);
                samples[start + i] = a >> 4;
                samples[start + i + 1] = ((a & 0x0F) << 8) | (b >> 8);
                samples[start + i + 2] = ((b & 0xFF) << 4) | (c >> 12);
                samples[start + i + 3] = c & 0xFFF;
            }
            pages |= 1 << page;
            if (page == 3 || light == null) {
                range = m[HEADER + 2] & 0xFF;
                light = Measurement.at(m, HEADER + 3);
            }
            return page;
        }

        public boolean complete() { return pages == 0xF; }
    }
}
