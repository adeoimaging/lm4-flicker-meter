package com.lmflicker.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

import com.lmflicker.app.R;
import com.lmflicker.app.core.Flicker;

/** Осциллограмма: яркость в процентах от средней по времени. */
public final class WaveView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final float dp;
    private Flicker.Pass pass;
    private double frequency;

    public WaveView(Context c) {
        super(c);
        dp = getResources().getDisplayMetrics().density;
    }

    public void show(Flicker.Pass pass, double frequency) {
        this.pass = pass;
        this.frequency = frequency;
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        float left = 44 * dp, top = 8 * dp, right = getWidth() - 8 * dp, bottom = getHeight() - 24 * dp;
        double max = 2;
        int count = Flicker.N;
        if (pass != null) {
            for (double v : pass.rawWave) max = Math.max(max, v * 1.05);
            // Быстрое мерцание показываем крупно: около восьми периодов.
            if (frequency > 0) count = (int) Math.max(64, Math.min(count, 8 * pass.sampleRate / frequency));
        }
        double step = max <= 2.5 ? 0.5 : max <= 6 ? 1 : max <= 25 ? 5 : 20;

        paint.setStyle(Paint.Style.FILL);
        paint.setTextSize(11 * dp);
        paint.setStrokeWidth(dp);
        for (double v = 0; v <= max + 1e-9; v += step) {
            float y = (float) (bottom - (bottom - top) * v / max);
            paint.setColor(Palette.GRID);
            c.drawLine(left, y, right, y, paint);
            paint.setColor(Palette.MUTED);
            paint.setTextAlign(Paint.Align.RIGHT);
            c.drawText(Math.round(v * 100) + "%", left - 5 * dp, y + 4 * dp, paint);
        }
        if (pass == null) return;

        double ms = count / pass.sampleRate * 1000;
        paint.setTextAlign(Paint.Align.LEFT);
        c.drawText("0", left, bottom + 16 * dp, paint);
        paint.setTextAlign(Paint.Align.RIGHT);
        c.drawText(getContext().getString(ms < 10 ? R.string.ms_fine : R.string.ms, ms), right, bottom + 16 * dp, paint);

        paint.setStyle(Paint.Style.STROKE);
        line(c, pass.rawWave, count, max, left, top, right, bottom, Palette.NOISE, dp);
        line(c, pass.wave, count, max, left, top, right, bottom, Palette.ACCENT, 2 * dp);
    }

    private void line(Canvas c, double[] w, int count, double max, float l, float t, float r, float b, int color, float width) {
        path.reset();
        for (int i = 0; i < count; i++) {
            float x = l + (r - l) * i / (count - 1);
            float y = (float) (b - (b - t) * w[i] / max);
            if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
        }
        paint.setColor(color);
        paint.setStrokeWidth(width);
        c.drawPath(path, paint);
    }
}
