package com.example.routerapp;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.OvershootInterpolator;

import androidx.core.content.ContextCompat;

/** Interruptor tipo píldora con pulgar "líquido" que se estira al moverse. */
public class ToggleSwitchView extends View {

    public interface OnToggleListener {
        void onToggle(boolean checked);
    }

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final int onColor;
    private final int offColor;
    private boolean checked = false;
    private float progress = 0f;
    private ValueAnimator animator;
    private OnToggleListener listener;

    public ToggleSwitchView(Context c) {
        this(c, null);
    }

    public ToggleSwitchView(Context c, AttributeSet a) {
        this(c, a, 0);
    }

    public ToggleSwitchView(Context c, AttributeSet a, int d) {
        super(c, a, d);
        onColor = ContextCompat.getColor(c, R.color.cyan);
        offColor = ContextCompat.getColor(c, R.color.track_off);
        thumbPaint.setColor(Color.WHITE);
        shadowPaint.setColor(0x26000000);
        setClickable(true);
        setFocusable(true);
    }

    public void setOnToggleListener(OnToggleListener l) {
        this.listener = l;
    }

    public boolean isChecked() {
        return checked;
    }

    public void setChecked(boolean c, boolean animate) {
        float target = c ? 1f : 0f;
        if (c == checked && (animator != null || progress == target)) return;
        if (animator != null) animator.cancel();
        checked = c;
        if (!animate || !isAttachedToWindow()) {
            progress = target;
            invalidate();
            return;
        }
        animator = ValueAnimator.ofFloat(progress, target);
        animator.setDuration(380);
        animator.setInterpolator(new OvershootInterpolator(1.3f));
        animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator va) {
                progress = (Float) va.getAnimatedValue();
                invalidate();
            }
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator a) {
                animator = null;
            }
        });
        animator.start();
    }

    @Override
    public boolean performClick() {
        setChecked(!checked, true);
        if (listener != null) listener.onToggle(checked);
        return super.performClick();
    }

    @Override
    protected void onMeasure(int wms, int hms) {
        setMeasuredDimension(
                resolveSize((int) Anim.dp(this, 52), wms),
                resolveSize((int) Anim.dp(this, 30), hms));
    }

    @Override
    protected void drawableStateChanged() {
        super.drawableStateChanged();
        invalidate();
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
        float p = Math.max(0f, Math.min(1f, progress));
        trackPaint.setColor(Anim.lerpColor(offColor, onColor, p));
        rect.set(0, 0, w, h);
        canvas.drawRoundRect(rect, h / 2f, h / 2f, trackPaint);

        float pad = h * 0.14f;
        float d = h - 2f * pad;
        float travel = w - 2f * pad - d;
        float stretch = (float) Math.sin(Math.PI * p) * d * 0.30f + (isPressed() ? d * 0.12f : 0f);
        float cx = pad + d / 2f + travel * Math.max(-0.08f, Math.min(1.08f, progress));
        float half = d / 2f + stretch / 2f;
        float l = Math.max(pad * 0.5f, cx - half);
        float r = Math.min(w - pad * 0.5f, cx + half);
        float off = Anim.dp(this, 1.5f);
        rect.set(l, pad + off, r, h - pad + off);
        canvas.drawRoundRect(rect, d / 2f, d / 2f, shadowPaint);
        rect.set(l, pad, r, h - pad);
        canvas.drawRoundRect(rect, d / 2f, d / 2f, thumbPaint);
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName("android.widget.Switch");
        info.setCheckable(true);
        info.setChecked(checked);
    }
}
