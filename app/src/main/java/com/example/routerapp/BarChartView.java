package com.example.routerapp;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;
import android.view.animation.Interpolator;
import android.view.animation.LinearInterpolator;
import android.view.animation.OvershootInterpolator;

import androidx.core.content.ContextCompat;

import java.util.List;

/** Barras por dispositivo: altas = con internet, bajas = bloqueado. Crecen escalonadas. */
public class BarChartView extends View {

    private static final int SLOTS = 7;

    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint offPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float[] from = new float[SLOTS];
    private final float[] to = new float[SLOTS];
    private final float[] cur = new float[SLOTS];
    private final boolean[] ok = new boolean[SLOTS];
    private final String[] labels = new String[SLOTS];
    private final Interpolator overshoot = new OvershootInterpolator(1.5f);
    private final int colorTop;
    private final int colorBottom;
    private int count = 0;
    private String signature = "";
    private ValueAnimator animator;
    private float topY;
    private float baseY;
    private String emptyText = "";

    public BarChartView(Context c) {
        this(c, null);
    }

    public BarChartView(Context c, AttributeSet a) {
        this(c, a, 0);
    }

    public BarChartView(Context c, AttributeSet a, int d) {
        super(c, a, d);
        colorTop = ContextCompat.getColor(c, R.color.cyan);
        colorBottom = ContextCompat.getColor(c, R.color.cyan_deep);
        offPaint.setColor(ContextCompat.getColor(c, R.color.red));
        offPaint.setAlpha(150);
        gridPaint.setColor(0x16000000);
        gridPaint.setStrokeWidth(Anim.dp(c, 1f));
        textPaint.setColor(ContextCompat.getColor(c, R.color.text_secondary));
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 9f,
                c.getResources().getDisplayMetrics()));
        emptyText = c.getString(R.string.no_devices_chart);
    }

    public void setData(List<String> names, List<Boolean> online) {
        int n = Math.min(SLOTS, names.size());
        StringBuilder sig = new StringBuilder();
        for (int i = 0; i < n; i++) sig.append(names.get(i)).append(online.get(i)).append('|');
        if (sig.toString().equals(signature)) return;
        signature = sig.toString();
        System.arraycopy(cur, 0, from, 0, SLOTS);
        for (int i = 0; i < SLOTS; i++) {
            if (i < n) {
                ok[i] = online.get(i);
                to[i] = ok[i] ? 1f : 0.26f;
                String s = names.get(i);
                labels[i] = s.length() > 3 ? s.substring(0, 3) : s;
            } else {
                to[i] = 0f;
                cur[i] = 0f;
                from[i] = 0f;
            }
        }
        count = n;
        if (animator != null) animator.cancel();
        if (n == 0) {
            invalidate();
            return;
        }
        final int cnt = n;
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(950);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator va) {
                float t = (Float) va.getAnimatedValue();
                float s = 0.10f;
                for (int i = 0; i < cnt; i++) {
                    float lt = t * (1f + s * (cnt - 1)) - s * i;
                    lt = Math.max(0f, Math.min(1f, lt));
                    float e = overshoot.getInterpolation(lt);
                    cur[i] = from[i] + (to[i] - from[i]) * e;
                }
                invalidate();
            }
        });
        animator.start();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        topY = Anim.dp(this, 10);
        baseY = h - textPaint.getTextSize() * 1.9f;
        barPaint.setShader(new LinearGradient(0, topY, 0, baseY, colorTop, colorBottom,
                Shader.TileMode.CLAMP));
    }

    @Override
    protected void onDetachedFromWindow() {
        if (animator != null) animator.cancel();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        for (int k = 0; k < 4; k++) {
            float y = topY + (baseY - topY) * k / 3f;
            canvas.drawLine(0, y, w, y, gridPaint);
        }
        if (count == 0) {
            textPaint.setColor(Color.argb(160, 123, 128, 135));
            canvas.drawText(emptyText, w / 2f, (topY + baseY) / 2f, textPaint);
            return;
        }
        float slot = w / SLOTS;
        float bw = slot * 0.46f;
        float start = (SLOTS - count) / 2f;
        canvas.save();
        canvas.clipRect(0, 0, w, baseY);
        for (int i = 0; i < count; i++) {
            float cx = (start + i + 0.5f) * slot;
            float bh = (baseY - topY) * Math.max(0f, cur[i]);
            rect.set(cx - bw / 2f, baseY - bh, cx + bw / 2f, baseY + bw);
            canvas.drawRoundRect(rect, bw * 0.4f, bw * 0.4f, ok[i] ? barPaint : offPaint);
        }
        canvas.restore();
        textPaint.setColor(ContextCompat.getColor(getContext(), R.color.text_secondary));
        for (int i = 0; i < count; i++) {
            float cx = (start + i + 0.5f) * slot;
            canvas.drawText(labels[i], cx, h - textPaint.getTextSize() * 0.35f, textPaint);
        }
    }
}
