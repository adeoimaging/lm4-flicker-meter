package com.lmflicker.app.ble;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import com.lmflicker.app.R;
import com.lmflicker.app.core.Flicker;
import com.lmflicker.app.core.Light;
import com.lmflicker.app.core.Protocol;

import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;

/**
 * Связь с Light Master IV: поиск, подключение, опрос и захват осциллограммы.
 * Вся логика выполняется в главном потоке, прибору уходит не больше одной команды за раз.
 */
@SuppressLint("MissingPermission") // разрешения проверяет MainActivity до вызова connect()
public final class Meter {
    public enum State { IDLE, SCANNING, CONNECTING, READY }

    public interface Listener {
        void onState(State state, String text);
        void onLight(Light light);
        void onFlickerProgress(String text);
        void onFlicker(Flicker.Result result);
        void onFlickerError(String text);
    }

    private interface Reply {
        /** @return true, если обмен завершён */
        boolean onMessage(byte[] message);
    }

    private static final UUID SERVICE = UUID.fromString(Protocol.SERVICE);
    private static final UUID TX = UUID.fromString(Protocol.TX);
    private static final UUID RX = UUID.fromString(Protocol.RX);
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private static final int SCAN_MS = 15000, PICK_MS = 1200, OPEN_MS = 15000;
    private static final int COMMAND_MS = 3000, FLICKER_MS = 8000, POLL_MS = 700;
    private static final int MAX_RETRIES = 4, MAX_MISSED = 3;

    private final Context context;
    private final Listener listener;
    private final Journal journal;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Protocol.Assembler assembler = new Protocol.Assembler();

    private State state = State.IDLE;
    private BluetoothLeScanner scanner;
    private ScanCallback scanCallback;
    private BluetoothDevice best;
    private int bestRssi;
    private BluetoothDevice device;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic writeChar;
    private int retries;

    private int seq, replyOpcode, missed;
    private Reply reply;
    private Runnable onTimeout;
    private float[] calibration;
    private double correction = 1;

    private boolean measuring;
    private int[] lastSamples;

    public Meter(Context context, Journal journal, Listener listener) {
        this.context = context.getApplicationContext();
        this.journal = journal;
        this.listener = listener;
    }

    public State state() { return state; }

    public boolean isMeasuring() { return measuring; }

    public void setCorrection(double value) { correction = value; }

    // --- поиск ---

    public void connect() {
        if (state != State.IDLE) return;
        BluetoothManager manager = (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        scanner = adapter == null ? null : adapter.getBluetoothLeScanner();
        if (scanner == null) {
            set(State.IDLE, R.string.bluetooth_off);
            return;
        }
        best = null;
        retries = 0;
        set(State.SCANNING, R.string.scanning);
        scanCallback = new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult result) {
                main.post(() -> found(this, result));
            }

            @Override public void onScanFailed(int code) {
                main.post(() -> {
                    if (scanCallback != this) return;
                    stopScan();
                    set(State.IDLE, R.string.scan_failed, code);
                });
            }
        };
        ScanSettings settings = new ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
        scanner.startScan(null, settings, scanCallback);
        main.postDelayed(scanTimeout, SCAN_MS);
    }

    private final Runnable scanTimeout = () -> {
        stopScan();
        set(State.IDLE, R.string.not_found);
    };

    private final Runnable pick = () -> {
        stopScan();
        device = best;
        open();
    };

    private void found(ScanCallback from, ScanResult r) {
        if (scanCallback != from || !looksLikeMeter(r)) return;
        if (best == null) {
            // Немного ждём: рядом может быть второй прибор с более сильным сигналом.
            main.removeCallbacks(scanTimeout);
            main.postDelayed(pick, PICK_MS);
        } else if (r.getRssi() <= bestRssi) {
            return;
        }
        best = r.getDevice();
        bestRssi = r.getRssi();
        journal.add("found \"" + best.getName() + "\", " + bestRssi + " dBm");
    }

    private static boolean looksLikeMeter(ScanResult r) {
        ScanRecord record = r.getScanRecord();
        String name = record == null ? null : record.getDeviceName();
        if (name == null) name = r.getDevice().getName();
        if (name != null) for (String prefix : new String[] {"SigMesh", "LMaster", "LightMaster", "Light Master", "LM4"})
            if (name.startsWith(prefix)) return true;
        return record != null && record.getManufacturerSpecificData(Protocol.OPPLE_COMPANY_ID) != null;
    }

    private void stopScan() {
        main.removeCallbacks(scanTimeout);
        main.removeCallbacks(pick);
        if (scanCallback == null) return;
        try {
            scanner.stopScan(scanCallback);
        } catch (RuntimeException e) { // Bluetooth успели выключить
            journal.add("stop scan: " + e);
        }
        scanCallback = null;
    }

    // --- соединение ---

    private void open() {
        if (retries == 0) set(State.CONNECTING, R.string.connecting);
        else set(State.CONNECTING, R.string.connecting_attempt, retries + 1, MAX_RETRIES + 1);
        assembler.reset();
        main.postDelayed(openTimeout, OPEN_MS);
        gatt = device.connectGatt(context, false, new Callback(), BluetoothDevice.TRANSPORT_LE);
        if (gatt == null) lost("connectGatt returned null");
    }

    private final Runnable openTimeout = () -> lost("timed out while opening");

    /** Соединение потеряно или не открылось: закрываем и пробуем снова с растущей паузой. */
    private void lost(String why) {
        if (state == State.IDLE) return;
        journal.add("link lost: " + why);
        closeGatt();
        if (retries++ >= MAX_RETRIES) {
            set(State.IDLE, R.string.link_lost);
            return;
        }
        set(State.CONNECTING, R.string.reconnecting);
        main.postDelayed(reopen, 600L * retries);
    }

    private final Runnable reopen = this::open;

    private void closeGatt() {
        main.removeCallbacks(openTimeout);
        main.removeCallbacks(reopen);
        main.removeCallbacks(poll);
        if (onTimeout != null) main.removeCallbacks(onTimeout);
        onTimeout = null;
        reply = null;
        writeChar = null;
        BluetoothGatt g = gatt;
        gatt = null;
        if (g != null) {
            g.disconnect();
            g.close();
        }
        if (measuring) {
            measuring = false;
            listener.onFlickerError(context.getString(R.string.dropped_while_measuring));
        }
    }

    public void disconnect() {
        if (state == State.IDLE) return;
        stopScan();
        closeGatt();
        set(State.IDLE, R.string.disconnected);
    }

    private void set(State s, int message, Object... args) {
        String text = context.getString(message, args);
        state = s;
        journal.add(s + ": " + text);
        listener.onState(s, text);
    }

    /** Колбэки приходят в потоке Bluetooth; события старых соединений отсекаются по gatt. */
    private final class Callback extends BluetoothGattCallback {
        private void post(BluetoothGatt g, Runnable r) {
            main.post(() -> { if (g == gatt) r.run(); });
        }

        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            post(g, () -> {
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
                    // Короткая пауза: на части телефонов поиск служб сразу после соединения зависает.
                    main.postDelayed(() -> {
                        if (g == gatt && !g.discoverServices()) lost("discoverServices refused");
                    }, 300);
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                    lost("status " + status);
                }
            });
        }

        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            post(g, () -> subscribe(g, status));
        }

        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            post(g, () -> {
                if (status != BluetoothGatt.GATT_SUCCESS) lost("subscribe failed, status " + status);
                else readCalibration(2, Meter.this::ready);
            });
        }

        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            byte[] copy = value.clone();
            post(g, () -> received(copy));
        }

        @SuppressWarnings("deprecation") // Android 12 и старше
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            byte[] value = c.getValue();
            if (value == null) return;
            byte[] copy = value.clone();
            post(g, () -> received(copy));
        }
    }

    @SuppressWarnings("deprecation")
    private void subscribe(BluetoothGatt g, int status) {
        BluetoothGattService service = status == BluetoothGatt.GATT_SUCCESS ? g.getService(SERVICE) : null;
        BluetoothGattCharacteristic tx = service == null ? null : service.getCharacteristic(TX);
        BluetoothGattDescriptor cccd = tx == null ? null : tx.getDescriptor(CCCD);
        if (cccd == null) {
            lost("meter service not found, status " + status);
            return;
        }
        int writable = BluetoothGattCharacteristic.PROPERTY_WRITE | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE;
        writeChar = (tx.getProperties() & writable) != 0 ? tx : service.getCharacteristic(RX);
        if (writeChar == null) {
            lost("no writable characteristic");
            return;
        }
        g.setCharacteristicNotification(tx, true);
        cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
        if (!g.writeDescriptor(cccd)) lost("descriptor write refused");
    }

    private void ready() {
        main.removeCallbacks(openTimeout);
        missed = 0;
        set(State.READY, R.string.connected);
        if (calibration == null) journal.add("calibration not read, lux is approximate");
        main.post(poll);
    }

    // --- обмен командами ---

    @SuppressWarnings("deprecation")
    private void exchange(int opcode, byte[] frame, int timeout, Reply handler, Runnable failed) {
        replyOpcode = opcode + 1;
        reply = handler;
        onTimeout = () -> {
            reply = null;
            onTimeout = null;
            failed.run();
        };
        main.postDelayed(onTimeout, timeout);
        boolean noResponse = (writeChar.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0;
        writeChar.setWriteType(noResponse ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        writeChar.setValue(frame);
        if (!gatt.writeCharacteristic(writeChar)) journal.add("the phone refused to send the command");
    }

    private void received(byte[] frame) {
        byte[] message = assembler.feed(frame);
        if (message == null || reply == null || Protocol.opcode(message) != replyOpcode) return;
        Reply current = reply;
        if (!current.onMessage(message)) return;
        // Обработчик мог уже начать следующий обмен.
        if (reply == current) finishExchange();
    }

    private void finishExchange() {
        if (onTimeout != null) main.removeCallbacks(onTimeout);
        onTimeout = null;
        reply = null;
    }

    private int nextSeq() { return seq = (seq + 1) & 0xFF; }

    private void readCalibration(int attempts, Runnable done) {
        exchange(Protocol.REQ_CALIBRATION, Protocol.command(Protocol.REQ_CALIBRATION, nextSeq()), COMMAND_MS, m -> {
            float[] k = Protocol.parseCalibration(m);
            if (k != null) {
                calibration = k;
                journal.add("calibration " + Arrays.toString(k));
            }
            finishExchange();
            done.run();
            return false;
        }, () -> {
            if (attempts > 1) readCalibration(attempts - 1, done);
            else done.run();
        });
    }

    /** Постоянный опрос показывает люксы и не даёт прибору разорвать простаивающую связь. */
    private final Runnable poll = this::pollOnce;

    private void pollOnce() {
        if (state != State.READY || measuring || reply != null) return;
        exchange(Protocol.REQ_MEASURE, Protocol.command(Protocol.REQ_MEASURE, nextSeq()), COMMAND_MS, m -> {
            Protocol.Measurement raw = Protocol.parseMeasurement(m);
            missed = 0;
            retries = 0;
            if (raw != null) listener.onLight(new Light(raw, calibration));
            main.postDelayed(poll, POLL_MS);
            return true;
        }, () -> {
            if (++missed >= MAX_MISSED) lost("meter stopped answering");
            else main.post(poll);
        });
    }

    // --- мерцание ---

    public void measureFlicker() {
        if (state != State.READY || measuring) return;
        measuring = true;
        main.removeCallbacks(poll);
        listener.onFlickerProgress(context.getString(R.string.capturing));
        whenFree(() -> capture(Flicker.BROAD, 2, broad -> {
            int next = Flicker.nextPeriod(broad.pass);
            if (next == 0) {
                finish(Flicker.combine(broad.pass, null), broad.stale);
                return;
            }
            listener.onFlickerProgress(context.getString(R.string.refining));
            capture(next, 2, second -> finish(Flicker.combine(broad.pass, second.pass), broad.stale || second.stale),
                // Первый захват уже полноценный, не выбрасываем его.
                () -> finish(Flicker.combine(broad.pass, null), broad.stale));
        }, () -> {
            measuring = false;
            main.postDelayed(poll, POLL_MS);
            listener.onFlickerError(context.getString(R.string.no_waveform));
        }));
    }

    /** Ждёт окончания опроса, который уже в пути. */
    private void whenFree(Runnable r) {
        if (!measuring) return;
        if (reply == null) r.run();
        else main.postDelayed(() -> whenFree(r), 30);
    }

    private static final class Shot {
        Flicker.Pass pass;
        boolean stale;
    }

    private interface OnShot { void accept(Shot shot); }

    private void capture(int period, int attempts, OnShot done, Runnable failed) {
        Protocol.Capture c = new Protocol.Capture(period);
        long started = SystemClock.elapsedRealtime();
        Runnable again = () -> {
            // Пауза, чтобы опоздавшие страницы не смешались со следующим захватом.
            if (attempts > 1) later(500, () -> capture(period, attempts - 1, done, failed));
            else failed.run();
        };
        exchange(Protocol.REQ_FLICKER, Protocol.flickerCommand(nextSeq(), period), FLICKER_MS, m -> {
            int page = c.add(m);
            if (!c.complete()) {
                if (page == 3) {
                    // Последняя страница пришла, а часть предыдущих потерялась: ждать нечего.
                    journal.add("capture " + period + ": pages lost");
                    finishExchange();
                    again.run();
                }
                return false;
            }
            finishExchange();
            boolean stale = Arrays.equals(c.samples, lastSamples);
            lastSamples = c.samples;
            if (stale && attempts > 1) {
                journal.add("capture " + period + ": the meter resent the previous waveform");
                again.run();
                return false;
            }
            Light light = new Light(c.light, calibration);
            Shot shot = new Shot();
            shot.stale = stale;
            shot.pass = Flicker.analyse(c.samples, period, c.range, light.lux, correction);
            Flicker.Pass p = shot.pass;
            journal.add(String.format(Locale.ROOT,
                "capture %d in %d ms: range %d, %.0f lx, level %.1f, %s; f=%.1f Hz, depth %.2f%% (raw %.2f%%, noise %.2f%%)",
                period, SystemClock.elapsedRealtime() - started, c.range, light.lux, p.level, p.signal,
                p.frequency, p.depth, p.rawDepth, p.noiseDepth));
            journal.add("samples " + Arrays.toString(c.samples).replace(" ", ""));
            done.accept(shot);
            return false;
        }, () -> {
            journal.add("capture " + period + ": no answer, messages dropped " + assembler.dropped);
            again.run();
        });
    }

    private void later(int ms, Runnable r) {
        BluetoothGatt g = gatt;
        main.postDelayed(() -> { if (g != null && g == gatt && measuring) r.run(); }, ms);
    }

    private void finish(Flicker.Result r, boolean stale) {
        r.stale = stale;
        measuring = false;
        main.postDelayed(poll, POLL_MS);
        listener.onFlicker(r);
    }
}
