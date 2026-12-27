package com.lmflicker.app.core;

import java.util.Arrays;

/**
 * Анализ осциллограммы фотодатчика.
 *
 * Глубина модуляции считается так же, как в приложении Opple (среднее 30 наибольших и
 * 30 наименьших отсчётов), но по сигналу, из которого убран шум датчика: на слабом свете
 * один только шум даёт 5-10 % «мерцания» у совершенно ровной лампы.
 */
public final class Flicker {
    /** Режимы выборки: код в команде. */
    public static final int BROAD = 25, FINE = 146, FAST = 11;

    public static final int N = Protocol.SAMPLES;
    private static final double[] DARK = {29.7412109375, 15.8720703125, 13.8447265625};
    /** Во сколько раз гармоника должна превышать медиану спектра, чтобы не считаться шумом. */
    private static final double KEEP = 4.5, DETECT = 6;
    private static final int FULL_SCALE = 4085;

    public enum Signal { OK, WEAK, TOO_DIM, OVERLOAD }

    public enum Risk { NONE, LOW, HIGH, UNKNOWN }

    /** Разбор одного захвата. */
    public static final class Pass {
        public final int period;
        /** Гц. */
        public double sampleRate;
        public Signal signal;
        /** Средний уровень над темновым, отсчёты АЦП. */
        public double level;
        /** Освещённость в момент захвата, лк. */
        public double lux;
        public boolean detected;
        public double frequency;
        /** Глубина модуляции, %: без шума и как в приложении Opple. */
        public double depth, rawDepth;
        /** Какую глубину дал бы один только шум, %. */
        public double noiseDepth;
        /** Самое слабое периодическое мерцание, которое ещё можно заметить, %. */
        public double minDepth;
        /** Яркость менялась во время захвата, например из-за картинки на экране. */
        public boolean unsteady;
        public double index;
        /** Коэффициент пульсации по составляющим до 300 Гц, %. */
        public double pulsation;
        /** Очищенный сигнал и исходный, оба в долях от среднего. */
        public double[] wave, rawWave;

        Pass(int period) { this.period = period; }
    }

    /** Итог измерения. */
    public static final class Result {
        public Pass main;
        public boolean detected;
        public double frequency, depth, index, pulsation;
        public Risk risk;
        /** Индекс риска 0..100 или -1, если оценить нельзя. */
        public double score = -1;
        /** Яркость менялась, а мерцания на этом фоне не найдено. */
        public boolean unsteady;
        /** Частоту уточнить не удалось: погрешность около 40 Гц. */
        public boolean coarse;
        /** Прибор повторно прислал старую осциллограмму. */
        public boolean stale;

        /** Подставляет частоту, уточнённую в предыдущем измерении той же лампы. */
        public void refineWith(double f) {
            if (score < 0 || !detected) return;
            frequency = f;
            coarse = false;
            risk = Flicker.risk(f, depth);
            score = Flicker.score(f, depth);
        }
    }

    /**
     * Частота выборки. Делители 26 / 150 / 12.285 взяты из приложения Opple; их точность
     * не документирована, поэтому есть поправка по лампе с известной частотой.
     */
    public static double sampleRate(int period, double correction) {
        double factor = period == FINE ? 150.0 : period == FAST ? 12.285 : 26.0;
        return (double) N * N / factor * correction;
    }

    public static Pass analyse(int[] samples, int period, int range, double lux, double correction) {
        Pass p = new Pass(period);
        p.sampleRate = sampleRate(period, correction);
        p.lux = lux;
        double dark = DARK[Math.min(range, 2)];

        double sum = 0;
        int clipped = 0;
        double[] x = new double[N];
        for (int i = 0; i < N; i++) {
            x[i] = samples[i] - dark;
            sum += x[i];
            if (samples[i] >= FULL_SCALE) clipped++;
        }
        double mean = p.level = sum / N;
        double[] coupled = new double[N];
        for (int i = 0; i < N; i++) coupled[i] = Math.max(0, x[i]);
        p.rawDepth = depth(coupled);
        double peak = topLevel(coupled);

        // Узкие импульсы дают малое среднее при большом пике, поэтому смотрим и на пик.
        // Ярче ~4000 лк на чувствительном диапазоне выход датчика проседает к темновому уровню.
        boolean dim = mean < 8 && peak < 50;
        if (clipped > N / 50 || (range == 0 && lux > 4000) || (dim && lux > 1000)) p.signal = Signal.OVERLOAD;
        else if (dim) p.signal = Signal.TOO_DIM;
        else p.signal = mean < 50 && peak < 150 ? Signal.WEAK : Signal.OK;

        p.rawWave = scale(coupled, mean);
        p.wave = p.rawWave;
        if (dim || mean <= 0) return p;

        double[] re = new double[N], im = new double[N];
        for (int i = 0; i < N; i++) re[i] = x[i] - mean;
        fft(re, im, false);
        double[] mag = new double[N / 2];
        for (int k = 1; k < N / 2; k++) mag[k] = Math.hypot(re[k], im[k]) / N;
        double floor = noiseFloor(mag);
        // Для белого шума медиана |X|/N равна sigma*sqrt(ln2/N).
        double sigma = floor * Math.sqrt(N / Math.log(2));
        p.noiseDepth = Math.min(99.5, 2.27 * sigma / mean * 100);

        // Медиана спектра шума равна floor, а синус глубины m даёт пик m*mean/2.
        p.minDepth = Math.min(99.5, 2 * DETECT * floor / mean * 100);

        int best = 1;
        for (int k = 2; k < N / 2; k++) if (mag[k] > mag[best]) best = k;
        boolean tone = mag[best] >= DETECT * Math.max(floor, 1e-9) && mag[best] > 1e-6;
        int base = 0;
        // За 150 мс меньше полутора периодов — это не мерцание, а плавное или резкое изменение
        // яркости. Его спектр спадает как 1/k, поэтому мерцание ищем заметно выше этой кривой.
        boolean drift = period == FINE && mag[1] >= DETECT * floor && mag[1] > mag[2];
        if (drift) {
            // Лёгкий дрейф от движения руки не мешает; серьёзным считаем около 15 % за захват.
            p.unsteady = mag[1] > 0.025 * mean;
            double edge = 0; // k*mag[k] у скачка не превышает этой величины
            for (int k = 1; k <= 6; k++) edge = Math.max(edge, k * mag[k]);
            tone = false;
            for (int k = 3; k < N / 2 - 1; k++) {
                if (mag[k] < Math.max(DETECT * floor, 3 * edge / k) || mag[k] < mag[k - 1] || mag[k] < mag[k + 1]) continue;
                if (!tone || mag[k] > mag[best]) best = k;
                tone = true;
            }
            base = best;
        }

        // Очень узкие импульсы размазаны по всему спектру: шумом их считать нельзя.
        double timed = tone || drift ? 0 : pulseFrequency(coupled, peak, p.sampleRate);
        boolean irregular = !tone && !drift && timed == 0 && sigma > 6 + 0.05 * mean;
        p.detected = tone || timed > 0 || irregular;

        if (tone) {
            double[] clean = synth(re, im, mag, KEEP * floor, base, N / 2, mean);
            p.wave = scale(clean, mean);
            p.depth = depth(clean);
            p.index = index(clean);
            p.frequency = refine(x, mean, fundamental(mag, best, floor)) * p.sampleRate / N;
        } else if (p.detected) {
            p.depth = p.rawDepth;
            p.index = index(coupled);
            p.frequency = timed;
        } else {
            double[] flat = new double[N];
            Arrays.fill(flat, 1);
            p.wave = flat;
        }
        if (p.detected) {
            int limit = (int) Math.floor(300 * N / p.sampleRate) + 1;
            double[] low = synth(re, im, mag, KEEP * floor, base, limit + 1, mean);
            double lo = Double.MAX_VALUE, hi = 0;
            // У краёв окна обрезанный спектр даёт выбросы, поэтому берём середину.
            for (int i = N / 10; i < N - N / 10; i++) { lo = Math.min(lo, low[i]); hi = Math.max(hi, low[i]); }
            p.pulsation = (hi - lo) / (2 * mean) * 100;
        }
        return p;
    }

    /** Какой захват нужен после первого, или 0. */
    public static int nextPeriod(Pass broad) {
        if (broad.signal == Signal.OVERLOAD || broad.signal == Signal.TOO_DIM) return 0;
        return broad.detected && broad.frequency > 2000 ? FAST : FINE;
    }

    /** Сводит широкий захват с уточняющим (он может отсутствовать). */
    public static Result combine(Pass broad, Pass second) {
        Result r = new Result();
        r.main = broad;
        boolean usable = second != null && second.signal != Signal.OVERLOAD && second.signal != Signal.TOO_DIM;
        // В широком захвате такая частота — меньше полутора периодов: судим по длинному захвату.
        boolean vague = broad.detected && broad.frequency > 0 && broad.frequency < 60;
        if (usable && second.period == FINE && vague) {
            r.main = second;
        } else if (usable && second.period == FINE && second.detected) {
            boolean agrees = broad.detected && broad.frequency > 0
                && Math.abs(second.frequency - broad.frequency) < 60;
            // Захват 25 мс не видит медленное мерцание, а 150 мс видит.
            boolean slow = second.frequency > 0 && second.frequency < 90;
            if (slow || (agrees && broad.frequency < 300)) r.main = second;
        }
        Pass m = r.main;
        r.detected = m.detected;
        r.frequency = m.frequency;
        r.depth = m.depth;
        r.index = m.index;
        r.pulsation = m.pulsation;
        r.coarse = broad.detected && m == broad && broad.frequency < 2000;
        if (usable && broad.detected && broad.frequency > 0 && second.detected && second.frequency > 0) {
            if (second.period == FINE && Math.abs(second.frequency - broad.frequency) < 60) {
                r.frequency = second.frequency;
                r.coarse = false;
            } else if (second.period == FAST && second.frequency > 18000) {
                // Выше 20 кГц широкий режим показывает ложную низкую частоту.
                r.frequency = second.frequency;
            }
        }
        r.unsteady = !r.detected && (m.unsteady || (usable && second.unsteady));
        boolean bad = m.signal == Signal.OVERLOAD || m.signal == Signal.TOO_DIM || r.unsteady
            || (r.detected && r.frequency <= 0)
            // Света так мало, что под шумом могло бы спрятаться и опасное мерцание на 100 Гц.
            || (!r.detected && m.minDepth > noRiskLimit(100));
        r.risk = bad ? Risk.UNKNOWN : r.detected ? risk(r.frequency, r.depth) : Risk.NONE;
        r.score = bad ? -1 : r.detected ? score(r.frequency, r.depth) : 0;
        return r;
    }

    /** Границы рекомендаций IEEE 1789-2015, % глубины модуляции. */
    public static double noRiskLimit(double f) {
        return f > 3000 ? 100 : Math.min(100, noRiskLine(f));
    }

    public static double lowRiskLimit(double f) {
        return f > 1250 ? 100 : Math.min(100, lowRiskLine(f));
    }

    private static double noRiskLine(double f) { return (f < 90 ? 0.01 : 0.0333) * f; }

    private static double lowRiskLine(double f) { return (f < 90 ? 0.025 : 0.08) * f; }

    /**
     * Индекс риска 0..100. Зоны совпадают с IEEE 1789: до 30 без риска, 30-60 низкий, выше 60
     * повышенный. Сами баллы — условная шкала приложения: 100 соответствует полному мерцанию
     * на 10 Гц: там глубина 100 % превышает границу низкого риска в 400 раз. Границы здесь продолжаются выше 100 %, чтобы баллы убывали с частотой плавно.
     */
    public static double score(double f, double depth) {
        double n = noRiskLine(f), l = lowRiskLine(f);
        if (depth <= n) return 30 * depth / n;
        if (depth <= l) return 30 + 30 * (depth - n) / (l - n);
        return Math.min(100, 60 + 40 * Math.log(depth / l) / Math.log(400));
    }

    public static Risk risk(double f, double depth) {
        if (depth <= noRiskLimit(f)) return Risk.NONE;
        return depth <= lowRiskLimit(f) ? Risk.LOW : Risk.HIGH;
    }

    // --- вычисления ---

    static double depth(double[] w) {
        double[] s = w.clone();
        Arrays.sort(s);
        double lo = 0, hi = 0;
        for (int i = 0; i < 30; i++) { lo += s[i]; hi += s[s.length - 1 - i]; }
        return hi + lo <= 0 ? 0 : Math.max(0, Math.min(99.5, (hi - lo) / (hi + lo) * 100));
    }

    /** Индекс мерцания: площадь над средним, делённая на всю площадь. */
    static double index(double[] w) {
        double total = 0, above = 0;
        for (double v : w) total += v;
        if (total <= 0) return 0;
        double mean = total / w.length;
        for (double v : w) if (v > mean) above += v - mean;
        return above / total;
    }

    private static double topLevel(double[] w) {
        double[] s = w.clone();
        Arrays.sort(s);
        return s[s.length - 3];
    }

    private static double[] scale(double[] w, double mean) {
        double[] r = new double[w.length];
        if (mean > 0) for (int i = 0; i < w.length; i++) r[i] = w[i] / mean;
        return r;
    }

    private static double noiseFloor(double[] mag) {
        double[] s = Arrays.copyOfRange(mag, 1, mag.length);
        Arrays.sort(s);
        return s[s.length / 2];
    }

    /** Обратное преобразование только по гармоникам выше порога и ниже номера limit. */
    private static double[] synth(double[] re, double[] im, double[] mag, double threshold, int base, int limit, double mean) {
        double[] a = new double[N], b = new double[N];
        for (int k = 1; k < Math.min(limit, N / 2); k++) {
            if (mag[k] < threshold) continue;
            // На фоне дрейфа яркости оставляем только основную частоту base и её гармоники.
            if (base > 0 && (k < base - 3 || Math.abs(k - base * Math.round(k / (double) base)) > 3)) continue;
            a[k] = re[k]; b[k] = im[k];
            a[N - k] = re[N - k]; b[N - k] = im[N - k];
        }
        fft(a, b, true);
        for (int i = 0; i < N; i++) a[i] = Math.max(0, a[i] / N + mean);
        return a;
    }

    /** У импульсного сигнала высшая гармоника может обогнать основную: ищем самую низкую сравнимую. */
    private static int fundamental(double[] mag, int best, double floor) {
        for (int d = 5; d >= 2; d--) {
            int c = Math.round(best / (float) d);
            if (c < 2) continue;
            int at = c;
            for (int k = Math.max(1, c - 1); k <= c + 1; k++) if (mag[k] > mag[at]) at = k;
            if (at + 2 < best && mag[at] >= 0.6 * mag[best] && mag[at] >= DETECT * floor
                && mag[at] >= mag[Math.max(1, at - 1)] && mag[at] >= mag[at + 1]) return at;
        }
        return best;
    }

    /** Положение пика с точностью до долей бина: окно Ханна и парабола по логарифмам. */
    private static double refine(double[] x, double mean, int bin) {
        double[] re = new double[N], im = new double[N];
        for (int i = 0; i < N; i++) re[i] = (x[i] - mean) * (0.5 - 0.5 * Math.cos(2 * Math.PI * i / N));
        fft(re, im, false);
        int at = bin;
        for (int k = Math.max(2, bin - 1); k <= Math.min(N / 2 - 2, bin + 1); k++)
            if (Math.hypot(re[k], im[k]) > Math.hypot(re[at], im[at])) at = k;
        if (at < 2 || at > N / 2 - 2) return bin;
        double l = Math.log(Math.hypot(re[at - 1], im[at - 1]) + 1e-12);
        double c = Math.log(Math.hypot(re[at], im[at]) + 1e-12);
        double r = Math.log(Math.hypot(re[at + 1], im[at + 1]) + 1e-12);
        double den = l - 2 * c + r;
        double d = den < 0 ? 0.5 * (l - r) / den : 0;
        return at + Math.max(-0.5, Math.min(0.5, d));
    }

    /** Частота по промежуткам между фронтами; 0, если они неровные. */
    private static double pulseFrequency(double[] w, double peak, double rate) {
        if (peak < 50) return 0;
        int[] gaps = new int[N];
        int n = 0, last = -1;
        boolean above = w[0] > peak / 2;
        for (int i = 1; i < N; i++) {
            boolean now = w[i] > peak / 2;
            if (now && !above) {
                if (last >= 0) gaps[n++] = i - last;
                last = i;
            }
            above = now;
        }
        if (n < 2) return 0;
        int[] s = Arrays.copyOf(gaps, n);
        Arrays.sort(s);
        double mid = s[n / 2];
        // Шум пересекает порог через каждые несколько отсчётов: это не импульсы.
        if (mid < 8) return 0;
        for (int g : s) if (Math.abs(g - mid) > 0.2 * mid) return 0;
        return rate / mid;
    }

    static void fft(double[] re, double[] im, boolean inverse) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) {
                double t = re[i]; re[i] = re[j]; re[j] = t;
                t = im[i]; im[i] = im[j]; im[j] = t;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double ang = (inverse ? 2 : -2) * Math.PI / len;
            for (int k = 0; k < len / 2; k++) {
                double c = Math.cos(ang * k), s = Math.sin(ang * k);
                for (int i = k; i < n; i += len) {
                    int j = i + len / 2;
                    double a = re[j] * c - im[j] * s, b = re[j] * s + im[j] * c;
                    re[j] = re[i] - a; im[j] = im[i] - b;
                    re[i] += a; im[i] += b;
                }
            }
        }
    }
}
