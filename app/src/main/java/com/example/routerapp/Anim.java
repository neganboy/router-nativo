package com.example.routerapp;

import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.TextView;

/** Utilidades de animación: curvas suaves, retroalimentación al tocar, entradas escalonadas. */
public final class Anim {
    private Anim() {}

    public static final Interpolator EMPH_DECEL = new PathInterpolator(0.05f, 0.7f, 0.1f, 1f);
    public static final Interpolator EMPH = new PathInterpolator(0.2f, 0f, 0f, 1f);

    public static float dp(Context c, float v) {
        return v * c.getResources().getDisplayMetrics().density;
    }

    public static float dp(View v, float x) {
        return dp(v.getContext(), x);
    }

    public static int lerpColor(int a, int b, float t) {
        t = Math.max(0f, Math.min(1f, t));
        return Color.argb(
                (int) (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t),
                (int) (Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                (int) (Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                (int) (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }

    /** Se encoge al tocar y rebota al soltar. */
    @SuppressLint("ClickableViewAccessibility")
    public static void pressable(View v, final float pressedScale) {
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View view, MotionEvent e) {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    view.animate().scaleX(pressedScale).scaleY(pressedScale)
                            .setDuration(120).setInterpolator(EMPH_DECEL).start();
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    view.animate().scaleX(1f).scaleY(1f)
                            .setDuration(420).setInterpolator(new OvershootInterpolator(3f)).start();
                }
                return false;
            }
        });
    }

    /** Aparece deslizando desde abajo con fundido. */
    public static void enter(View v, long delay, float dy) {
        v.animate().cancel();
        v.setAlpha(0f);
        v.setTranslationY(dp(v, dy));
        v.animate().alpha(1f).translationY(0f).setStartDelay(delay)
                .setDuration(560).setInterpolator(EMPH_DECEL).start();
    }

    /** Cuenta suavemente hasta el número indicado. */
    public static void countTo(final TextView tv, int to) {
        int from = 0;
        try {
            from = Integer.parseInt(tv.getText().toString());
        } catch (Exception e) {
            from = 0;
        }
        Object prev = tv.getTag(R.id.tag_count);
        if (prev instanceof Integer && (Integer) prev == to) return;
        if (prev instanceof ValueAnimator) ((ValueAnimator) prev).cancel();
        if (from == to) {
            tv.setText(String.valueOf(to));
            tv.setTag(R.id.tag_count, Integer.valueOf(to));
            return;
        }
        ValueAnimator a = ValueAnimator.ofInt(from, to);
        a.setDuration(650);
        a.setInterpolator(EMPH_DECEL);
        a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator va) {
                tv.setText(String.valueOf((Integer) va.getAnimatedValue()));
            }
        });
        tv.setTag(R.id.tag_count, Integer.valueOf(to));
        a.start();
    }

    public static void startPulse(View v) {
        if (v.getTag(R.id.tag_pulse) instanceof ObjectAnimator) return;
        ObjectAnimator a = ObjectAnimator.ofPropertyValuesHolder(v,
                PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.7f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.7f),
                PropertyValuesHolder.ofFloat(View.ALPHA, 1f, 0.35f));
        a.setDuration(800);
        a.setRepeatCount(ValueAnimator.INFINITE);
        a.setRepeatMode(ValueAnimator.REVERSE);
        a.setInterpolator(new AccelerateDecelerateInterpolator());
        v.setTag(R.id.tag_pulse, a);
        a.start();
    }

    public static void stopPulse(View v) {
        Object o = v.getTag(R.id.tag_pulse);
        if (o instanceof ObjectAnimator) ((ObjectAnimator) o).cancel();
        v.setTag(R.id.tag_pulse, null);
        v.setScaleX(1f);
        v.setScaleY(1f);
        v.setAlpha(1f);
    }

    /** Entra la pestaña nueva desde el lado de {@code dir} (1 = derecha, -1 = izquierda). */
    public static void slideIn(View v, int dir) {
        v.animate().cancel();
        v.setVisibility(View.VISIBLE);
        v.setAlpha(0f);
        v.setTranslationX(dir * dp(v, 28));
        v.animate().alpha(1f).translationX(0f).setStartDelay(60)
                .setDuration(400).setInterpolator(EMPH_DECEL).start();
    }

    /** Sale la pestaña anterior; {@code onEnd} solo corre si la animación termina normal. */
    public static void slideOut(final View v, int dir, final Runnable onEnd) {
        v.animate().cancel();
        v.animate().alpha(0f).translationX(dir * dp(v, 28)).setStartDelay(0)
                .setDuration(220).setInterpolator(EMPH)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        v.setAlpha(1f);
                        v.setTranslationX(0f);
                        if (onEnd != null) onEnd.run();
                    }
                }).start();
    }

    public static void fadeVisible(final View v, boolean show) {
        v.animate().cancel();
        if (show) {
            if (v.getVisibility() != View.VISIBLE) {
                v.setAlpha(0f);
                v.setVisibility(View.VISIBLE);
            }
            v.animate().alpha(1f).setStartDelay(0).setDuration(320).start();
        } else if (v.getVisibility() == View.VISIBLE) {
            v.animate().alpha(0f).setStartDelay(0).setDuration(200)
                    .withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            v.setVisibility(View.GONE);
                            v.setAlpha(1f);
                        }
                    }).start();
        }
    }
}
