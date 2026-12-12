package com.example.routerapp;

import android.content.Context;
import android.util.AttributeSet;

import androidx.appcompat.widget.AppCompatTextView;

/** TextView que anima el cambio de texto (sube y se desvanece al entrar). */
public class FadeTextView extends AppCompatTextView {

    public FadeTextView(Context c) {
        super(c);
    }

    public FadeTextView(Context c, AttributeSet a) {
        super(c, a);
    }

    public FadeTextView(Context c, AttributeSet a, int s) {
        super(c, a, s);
    }

    @Override
    public void setText(CharSequence text, BufferType type) {
        CharSequence old = getText();
        super.setText(text, type);
        if (!isAttachedToWindow() || old == null || text == null) return;
        if (old.toString().contentEquals(text)) return;
        animate().cancel();
        setAlpha(0f);
        setTranslationY(Anim.dp(this, 5));
        animate().alpha(1f).translationY(0f).setStartDelay(0).setDuration(280)
                .setInterpolator(Anim.EMPH_DECEL).start();
    }
}
