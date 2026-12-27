package com.lmflicker.app.ui;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;

import com.lmflicker.app.R;
import com.lmflicker.app.ble.Journal;
import com.lmflicker.app.ble.Meter;
import com.lmflicker.app.core.Demo;
import com.lmflicker.app.core.Flicker;
import com.lmflicker.app.core.Light;

import java.util.Locale;

public final class MainActivity extends Activity implements Meter.Listener {
    private static final int ASK_PERMISSIONS = 1, ASK_BLUETOOTH = 2, REPEAT_MS = 800, MAX_RESUMES = 2;
    private static final String CORRECTION = "correction";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Journal journal = new Journal();
    private SharedPreferences prefs;
    private Meter meter;
    private boolean resumeOnStart;
    /** Нажатое измерение ещё не дало результата; после обрыва связи его нужно повторить. */
    private boolean pending;
    private int resumes;
    private double lux = -1;
    private Flicker.Result last;

    private float dp;
    private TextView status, light, verdict, score, details, note;
    private WaveView wave;
    private RiskView risk;
    private CheckBox repeat;
    private Button action;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        dp = getResources().getDisplayMetrics().density;
        prefs = getPreferences(MODE_PRIVATE);
        journal.add("LM4 Flicker Meter " + version() + ", " + Build.MANUFACTURER + " " + Build.MODEL
            + ", Android " + Build.VERSION.RELEASE);
        meter = new Meter(this, journal, this);
        meter.setCorrection(prefs.getFloat(CORRECTION, 1));
        setContentView(build());
        refreshAction();
    }

    private String version() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "?";
        }
    }

    // --- экран ---

    private View build() {
        LinearLayout root = column();
        root.setBackgroundColor(Palette.BACK);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(px(16), px(8), px(4), px(4));
        TextView title = text(20, Palette.TEXT);
        title.setText(R.string.app_name);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        TextView more = text(24, Palette.TEXT);
        more.setText("⋮");
        more.setGravity(Gravity.CENTER);
        more.setContentDescription(getString(R.string.menu));
        more.setOnClickListener(this::menu);
        bar.addView(more, new LinearLayout.LayoutParams(px(48), px(48)));
        root.addView(bar);

        LinearLayout body = column();
        body.setPadding(px(12), 0, px(12), px(12));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout top = card(body);
        status = text(14, Palette.MUTED);
        status.setText(R.string.not_connected);
        top.addView(status);
        light = text(18, Palette.TEXT);
        light.setVisibility(View.GONE);
        top.addView(light);

        LinearLayout result = card(body);
        verdict = text(16, Palette.MUTED);
        verdict.setText(R.string.no_result);
        verdict.setTypeface(Typeface.DEFAULT_BOLD);
        result.addView(verdict);
        score = text(64, Palette.TEXT);
        score.setText("—");
        score.setIncludeFontPadding(false);
        result.addView(score);
        TextView caption = text(13, Palette.MUTED);
        caption.setText(R.string.score_caption);
        result.addView(caption);
        details = text(16, Palette.TEXT);
        details.setLineSpacing(0, 1.25f);
        details.setPadding(0, px(10), 0, 0);
        details.setVisibility(View.GONE);
        result.addView(details);
        note = text(14, Palette.YELLOW);
        note.setPadding(0, px(10), 0, 0);
        note.setVisibility(View.GONE);
        result.addView(note);

        LinearLayout waveCard = card(body);
        heading(waveCard, R.string.wave_title, R.string.wave_hint);
        wave = new WaveView(this);
        waveCard.addView(wave, new LinearLayout.LayoutParams(-1, px(180)));

        LinearLayout riskCard = card(body);
        heading(riskCard, R.string.risk_title, R.string.risk_hint);
        risk = new RiskView(this);
        riskCard.addView(risk, new LinearLayout.LayoutParams(-1, px(200)));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setPadding(px(12), px(8), px(12), px(12));
        repeat = new CheckBox(this);
        repeat.setText(R.string.repeat);
        repeat.setTextColor(Palette.TEXT);
        repeat.setOnCheckedChangeListener((v, on) -> { if (!on && !pending) main.removeCallbacks(again); });
        bottom.addView(repeat);
        action = new Button(this);
        action.setAllCaps(false);
        action.setTextSize(18);
        action.setTextColor(Palette.BACK);
        action.setBackground(round(Palette.ACCENT));
        action.setOnClickListener(v -> onAction());
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, px(56), 1);
        p.leftMargin = px(12);
        bottom.addView(action, p);
        root.addView(bottom);
        return root;
    }

    private int px(float v) { return Math.round(v * dp); }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private GradientDrawable round(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(px(14));
        return d;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout l = column();
        l.setPadding(px(16), px(14), px(16), px(14));
        l.setBackground(round(Palette.CARD));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.bottomMargin = px(10);
        parent.addView(l, p);
        return l;
    }

    private TextView text(int sp, int color) {
        TextView t = new TextView(this);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private void heading(LinearLayout card, int title, int hint) {
        TextView t = text(16, Palette.TEXT);
        t.setText(title);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(t);
        TextView h = text(12, Palette.MUTED);
        h.setText(hint);
        h.setPadding(0, 0, 0, px(8));
        card.addView(h);
    }

    private static void put(TextView v, String text) {
        v.setText(text);
        v.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void refreshAction() {
        switch (meter.state()) {
            case IDLE: action.setText(R.string.connect); break;
            case READY: action.setText(meter.isMeasuring() ? R.string.measuring : R.string.measure); break;
            default: action.setText(R.string.cancel);
        }
        boolean enabled = !meter.isMeasuring();
        action.setEnabled(enabled);
        action.setAlpha(enabled ? 1 : 0.6f);
    }

    private void onAction() {
        switch (meter.state()) {
            case IDLE: start(); break;
            case READY:
                pending = true;
                resumes = 0;
                measure();
                break;
            default: meter.disconnect();
        }
    }

    private void measure() {
        main.removeCallbacks(again);
        meter.measureFlicker(repeat.isChecked());
        refreshAction();
    }

    /** Повтор: ждёт связи и подходящего света, чтобы не мучить прибор заведомо негодными захватами. */
    private final Runnable again = this::repeatMeasure;

    private void repeatMeasure() {
        if (!repeat.isChecked() && !pending || meter.state() == Meter.State.IDLE) return;
        boolean unsuitable = lux >= 0 && (lux < 10 || lux > 4000);
        if (meter.state() == Meter.State.READY && lux >= 0 && !unsuitable) {
            measure();
            return;
        }
        if (unsuitable) put(note, getString(R.string.waiting_for_light));
        main.postDelayed(again, REPEAT_MS);
    }

    // --- разрешения и Bluetooth ---

    private String[] permissions() {
        return Build.VERSION.SDK_INT >= 31
            ? new String[] {Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT}
            : new String[] {Manifest.permission.ACCESS_FINE_LOCATION};
    }

    private boolean allowed() {
        for (String p : permissions())
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        return true;
    }

    @SuppressLint("MissingPermission") // проверено в allowed()
    private void start() {
        if (!allowed()) {
            requestPermissions(permissions(), ASK_PERMISSIONS);
            return;
        }
        BluetoothManager manager = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter == null) {
            status.setText(R.string.no_bluetooth);
            return;
        }
        if (!adapter.isEnabled()) {
            startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), ASK_BLUETOOTH);
            return;
        }
        if (Build.VERSION.SDK_INT >= 28 && Build.VERSION.SDK_INT < 31
            && !((LocationManager) getSystemService(LOCATION_SERVICE)).isLocationEnabled()) {
            new AlertDialog.Builder(this)
                .setMessage(R.string.location_needed)
                .setPositiveButton(R.string.turn_on, (d, w) -> startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)))
                .setNegativeButton(R.string.cancel, null).show();
            return;
        }
        meter.connect();
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        if (code != ASK_PERMISSIONS) return;
        if (allowed()) start();
        else status.setText(R.string.permission_denied);
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        if (code == ASK_BLUETOOTH && result == RESULT_OK) start();
    }

    @Override protected void onStart() {
        super.onStart();
        if (resumeOnStart && allowed()) start();
        resumeOnStart = false;
    }

    /** В фоне освобождаем прибор: он держит только одно соединение. */
    @Override protected void onStop() {
        resumeOnStart = meter.state() == Meter.State.READY;
        main.removeCallbacks(again);
        meter.disconnect();
        super.onStop();
    }

    // --- события прибора ---

    @Override public void onState(Meter.State state, String text) {
        status.setText(text);
        if (state != Meter.State.READY) {
            put(light, "");
            lux = -1;
        }
        if (state == Meter.State.IDLE) pending = false;
        if (state == Meter.State.IDLE) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        refreshAction();
    }

    @Override public void onLight(Light l) {
        lux = l.lux;
        put(light, getString(R.string.lux, num(l.lux, l.lux < 100 ? 1 : 0)) + (l.cct > 0 ? "   " + num(l.cct, 0) + " K" : ""));
        String hint = getString(l.lux < 100 ? R.string.light_low : l.lux > 4000 ? R.string.light_high
            : l.lux < 300 || l.lux > 3000 ? R.string.light_fair : R.string.light_good);
        status.setText(l.batteryPercent >= 0 ? getString(R.string.with_battery, hint, l.batteryPercent) : hint);
    }

    @Override public void onFlickerProgress(String text) { put(note, text); }

    @Override public void onFlickerError(String text, boolean dropped) {
        put(note, text);
        if (!dropped || ++resumes > MAX_RESUMES) pending = false;
        if (pending || repeat.isChecked()) main.postDelayed(again, REPEAT_MS);
        refreshAction();
    }

    @Override public void onFlicker(Flicker.Result r, boolean finished) {
        show(r, false);
        if (!finished) return;
        pending = false;
        resumes = 0;
        refreshAction();
        if (repeat.isChecked()) main.postDelayed(again, REPEAT_MS);
    }

    private void show(Flicker.Result r, boolean demo) {
        Flicker.Pass p = r.main;
        last = demo ? null : r;
        boolean unusable = p.signal == Flicker.Signal.OVERLOAD || p.signal == Flicker.Signal.TOO_DIM;
        int title;
        int color;
        if (unusable || r.unsteady || (!r.detected && r.score < 0)) {
            title = R.string.unreliable;
            color = Palette.MUTED;
        } else if (!r.detected) {
            title = R.string.no_flicker;
            color = Palette.GREEN;
        } else {
            switch (r.risk) {
                case NONE: title = R.string.risk_none; color = Palette.GREEN; break;
                case LOW: title = R.string.risk_low; color = Palette.YELLOW; break;
                case HIGH: title = R.string.risk_high; color = Palette.RED; break;
                default: title = R.string.irregular; color = Palette.YELLOW;
            }
        }
        verdict.setText(demo ? getString(R.string.demo_result, getString(title)) : getString(title));
        verdict.setTextColor(color);
        score.setText(r.score < 0 ? "—" : num(r.score, 0));
        score.setTextColor(r.score < 0 ? Palette.MUTED : color);
        StringBuilder s = new StringBuilder();
        if (!unusable && r.detected) {
            s.append(r.frequency <= 0 ? getString(R.string.frequency_unknown)
                : getString(r.coarse ? R.string.frequency_coarse : R.string.frequency,
                    num(r.frequency, r.frequency < 1000 && !r.coarse ? 1 : 0)));
            s.append('\n').append(getString(R.string.depth, num(r.depth, 1)));
            s.append('\n').append(getString(R.string.pulsation, num(r.pulsation, 1)));
            s.append('\n').append(getString(R.string.flicker_index, num(r.index, 3)));
        }
        if (!unusable && !r.detected && !r.unsteady) s.append(getString(R.string.depth_below, num(Math.max(p.minDepth, 0.1), 1)));
        if (!unusable) s.append(s.length() > 0 ? "\n" : "").append(getString(R.string.raw_depth, num(p.rawDepth, 1)));
        put(details, s.toString());
        put(note, p.signal == Flicker.Signal.OVERLOAD ? getString(R.string.overload, num(p.lux, 0))
            : p.signal == Flicker.Signal.TOO_DIM ? getString(R.string.too_dim, num(p.lux, 0))
            : r.stale ? getString(R.string.stale)
            : r.unsteady ? getString(R.string.unsteady)
            : p.unsteady ? getString(R.string.unsteady_depth)
            : !r.detected && r.score < 0 ? getString(R.string.cannot_exclude)
            : p.signal == Flicker.Signal.WEAK ? getString(R.string.weak) : "");
        wave.show(p, r.detected ? r.frequency : 0);
        risk.show(unusable || !r.detected ? 0 : r.frequency, r.depth);
    }

    private static String num(double v, int digits) {
        return String.format(Locale.getDefault(), "%." + digits + "f", v);
    }

    // --- меню ---

    private void menu(View anchor) {
        PopupMenu m = new PopupMenu(this, anchor);
        if (meter.state() != Meter.State.IDLE) item(m, R.string.disconnect, this::disconnect);
        item(m, R.string.correction, this::calibrate);
        item(m, R.string.demo, this::demo);
        item(m, R.string.share_log, this::shareJournal);
        item(m, R.string.about_title, () -> new AlertDialog.Builder(this).setTitle(R.string.app_name)
            .setMessage(R.string.about).setPositiveButton(R.string.close, null).show());
        m.show();
    }

    private static void item(PopupMenu m, int title, Runnable run) {
        m.getMenu().add(title).setOnMenuItemClickListener(i -> { run.run(); return true; });
    }

    private void disconnect() {
        main.removeCallbacks(again);
        pending = false;
        meter.disconnect();
    }

    private void demo() {
        new AlertDialog.Builder(this).setTitle(R.string.demo_title)
            .setItems(R.array.demo_sources, (d, i) -> show(Demo.measure(i), true)).show();
    }

    /** Точная скорость выборки прибора неизвестна, но лампа от сети мерцает ровно на 100 или 120 Гц. */
    private void calibrate() {
        float now = prefs.getFloat(CORRECTION, 1);
        double f = last == null || last.coarse ? 0 : last.frequency;
        double target = f > 90 && f < 110 ? 100 : f >= 110 && f < 132 ? 120 : 0;
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle(getString(R.string.correction_value, num(now, 4)));
        if (target == 0) {
            b.setMessage(R.string.correction_how);
        } else {
            b.setMessage(getString(R.string.correction_ask, num(f, 1), num(target, 0)));
            b.setPositiveButton(R.string.adjust, (d, w) -> correct((float) (now * target / f)));
        }
        if (now != 1) b.setNeutralButton(R.string.reset, (d, w) -> correct(1));
        b.setNegativeButton(R.string.close, null).show();
    }

    private void correct(float value) {
        prefs.edit().putFloat(CORRECTION, value).apply();
        meter.setCorrection(value);
        journal.add("frequency correction " + value);
        last = null; // старое измерение сделано со старой шкалой
    }

    private void shareJournal() {
        startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, getString(R.string.log_subject))
            .putExtra(Intent.EXTRA_TEXT, journal.text()), getString(R.string.share_log)));
    }
}
