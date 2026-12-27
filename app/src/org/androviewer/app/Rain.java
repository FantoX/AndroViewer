package org.androviewer.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.View;
import java.util.Random;

/** Characters that fall slowly behind the terminal. They stand still on a phone that has animations turned off. */
final class Rain extends View {
    private static final String SIGNS = "0123456789ABCDEF<>/\\|=+*:;$#";
    private static final int STEP_MS = 90, TAIL = 16;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Random random = new Random();
    private final float strength, cell, line;
    private final int glow, bright;
    private char[] sign = {};
    private float[] head = {}, pace = {};
    private int rows;
    private long last;

    /** The strength goes from 0, invisible, to 1. */
    Rain(Context c, float strength) {
        super(c);
        this.strength = strength;
        cell = Ui.dp(c, 18); line = Ui.dp(c, 17);
        glow = c.getColor(R.color.glow); bright = c.getColor(R.color.text);
        paint.setTypeface(Ui.mono(c)); paint.setTextSize(Ui.dp(c, 13));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        int columns = Math.max(1, (int) (w / cell));
        rows = (int) (h / line) + 1;
        head = new float[columns]; pace = new float[columns]; sign = new char[columns * rows];
        for (int i = 0; i < sign.length; i++) sign[i] = any();
        for (int i = 0; i < columns; i++) { head[i] = random.nextInt(rows + TAIL); pace[i] = pace(); }
    }
    private char any() { return SIGNS.charAt(random.nextInt(SIGNS.length())); }
    private float pace() { return 0.25f + random.nextFloat() * 0.6f; }

    private void step() {
        for (int i = 0; i < head.length; i++) {
            head[i] += pace[i];
            if (head[i] - TAIL > rows) { head[i] = -random.nextInt(TAIL); pace[i] = pace(); }
        }
        for (int i = 0; i < sign.length / 40; i++) sign[random.nextInt(sign.length)] = any();
    }

    @Override protected void onDraw(Canvas c) {
        long now = SystemClock.uptimeMillis();
        if (now - last >= STEP_MS) { step(); last = now; }
        for (int i = 0; i < head.length; i++)
            for (int k = 0; k < TAIL; k++) {
                int row = (int) head[i] - k;
                if (row < 0 || row >= rows) continue;
                paint.setColor(k == 0 ? bright : glow);
                paint.setAlpha((int) (255 * strength * (k == 0 ? 1 : 0.7f * (TAIL - k) / TAIL) * Math.min(1, row / 6f)));      // the first rows fade in
                c.drawText(sign, i * rows + row, 1, (i + 0.25f) * cell, (row + 1) * line, paint);
            }
        if (ValueAnimator.areAnimatorsEnabled() && isShown()) postInvalidateDelayed(STEP_MS);
    }
    @Override public void onVisibilityAggregated(boolean visible) { super.onVisibilityAggregated(visible); if (visible) invalidate(); }
}
