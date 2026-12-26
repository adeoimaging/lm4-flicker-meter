package com.lmflicker.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

import com.lmflicker.app.R;
import com.lmflicker.app.core.Flicker;

import java.util.Locale;

/** Диаграмма IEEE 1789: частота и глубина модуляции в логарифмическом масштабе. */
public final class RiskView extends View {
    private static final double F0 = 1, F1 = 100_000, M0 = 0.1, M1 = 100;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;
    private double frequency, depth;
    private float l, t, r, b;

    public RiskView(Context c) {
        super(c);
        dp = getResources().getDisplayMetrics().density;
    }

    /** Нулевая частота убирает точку с диаграммы. */
    public void show(double frequency, double depth) {
        this.frequency = frequency;
        this.depth = depth;
        invalidate();
    }

    private float x(double f) {
        double v = Math.max(F0, Math.min(F1, f));
        return (float) (l + (r - l) * Math.log(v / F0) / Math.log(F1 / F0));
    }

    private float y(double m) {
        double v = Math.max(M0, Math.min(M1, m));
        return (float) (b - (b - t) * Math.log(v / M0) / Math.log(M1 / M0));
    }

    private Path below(boolean low) {
        Path p = new Path();
        p.moveTo(l, b);
        for (int i = 0; i <= 400; i++) {
            double f = F0 * Math.pow(F1 / F0, i / 400.0);
            p.lineTo(x(f), y(low ? Flicker.lowRiskLimit(f) : Flicker.noRiskLimit(f)));
        }
        p.lineTo(r, b);
        p.close();
        return p;
    }

    @Override protected void onDraw(Canvas c) {
        l = 44 * dp; t = 8 * dp; r = getWidth() - 8 * dp; b = getHeight() - 24 * dp;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Palette.ZONE_HIGH);
        c.drawRect(l, t, r, b, paint);
        paint.setColor(Palette.ZONE_LOW);
        c.drawPath(below(true), paint);
        paint.setColor(Palette.ZONE_NONE);
        c.drawPath(below(false), paint);

        paint.setTextSize(11 * dp);
        paint.setStrokeWidth(dp);
        String[] fs = getResources().getStringArray(R.array.frequency_axis);
        for (int i = 0; i < fs.length; i++) {
            float x = x(Math.pow(10, i));
            paint.setColor(Palette.GRID);
            c.drawLine(x, t, x, b, paint);
            paint.setColor(Palette.MUTED);
            paint.setTextAlign(i == 0 ? Paint.Align.LEFT : i == 5 ? Paint.Align.RIGHT : Paint.Align.CENTER);
            c.drawText(fs[i], x, b + 16 * dp, paint);
        }
        paint.setTextAlign(Paint.Align.RIGHT);
        for (int i = 0; i < 4; i++) {
            float y = y(Math.pow(10, i - 1));
            paint.setColor(Palette.GRID);
            c.drawLine(l, y, r, y, paint);
            paint.setColor(Palette.MUTED);
            c.drawText(String.format(Locale.getDefault(), i == 0 ? "%.1f%%" : "%.0f%%", Math.pow(10, i - 1)), l - 5 * dp, y + 4 * dp, paint);
        }
        if (frequency <= 0) return;
        paint.setColor(Palette.TEXT);
        c.drawCircle(x(frequency), y(depth), 7 * dp, paint);
        paint.setColor(Palette.ACCENT);
        c.drawCircle(x(frequency), y(depth), 5 * dp, paint);
    }
}
