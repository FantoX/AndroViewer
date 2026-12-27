package org.androviewer.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Collections;

/**
 * Keys that a phone's keyboard lacks, in a bar that hovers over the other computer's screen. The dots at its left end move it,
 * and so does a slide up or down on the keys. A slide sideways brings more of them. The arrow at its right end folds it up.
 */
final class KeyBar extends LinearLayout {
    private static final int[] VK = {0x1B, 0x09, 0, 1, 2, 0x5B, 0x25, 0x26, 0x28, 0x27, 0x0D, 0x2E, 0x24, 0x23, 0x21, 0x22};
    private static final String[] LABEL = {"Esc", "Tab", "Ctrl", "Alt", "Shift", "Win", "\u2190", "\u2191", "\u2193", "\u2192", "Enter", "Del", "Home", "End", "PgUp", "PgDn"};
    private static final String[] SAY = {"Escape", null, "Control", null, null, "Windows", "Left", "Up", "Down", "Right", null, "Delete", null, null, "Page up", "Page down"};
    /** The numbers 0 to 2 among the keys: they stay on until the next key. */
    private static final int[] LATCH_VK = {0x11, 0x12, 0x10};
    private static final float CENTRE = -1, BOTTOM = 1e6f;

    private final ScreenView screen;
    private final SharedPreferences place;
    private final GradientDrawable frame;
    private final ImageView grip, fold;
    private final LinearLayout keys;
    private final HorizontalScrollView all;
    private final TextView[] latch = new TextView[3];
    private final boolean[] latched = new boolean[3];
    private final float density;
    private final int gap;
    private int foot;       // the strip at the lower edge from which Android takes every slide for its own gesture
    private float x, y;     // where the user wants its right end and its top, in dp. The bar goes back there once the phone's keyboard makes room again
    private float downX, downY, fromX, fromY;
    private boolean held, folded;

    KeyBar(Context c, ScreenView screen) {
        super(c);
        this.screen = screen;
        density = getResources().getDisplayMetrics().density;
        gap = dp(6);
        place = c.getSharedPreferences("keys", Context.MODE_PRIVATE);
        x = place.getFloat("right", CENTRE); y = place.getFloat("y", BOTTOM);

        frame = (GradientDrawable) c.getDrawable(R.drawable.sheet).mutate();
        setBackground(frame); setClipToOutline(true); setElevation(dp(8));
        grip = new ImageView(c);
        grip.setImageResource(R.drawable.ic_grip); grip.setScaleType(ImageView.ScaleType.CENTER);
        grip.setContentDescription(c.getText(R.string.keys_move));
        // At the edge Android would take a slide for its own gesture to go back.
        if (Build.VERSION.SDK_INT >= 29) grip.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> v.setSystemGestureExclusionRects(Collections.singletonList(new Rect(0, 0, r - l, b - t))));
        addView(grip, new LayoutParams(dp(44), ViewGroup.LayoutParams.MATCH_PARENT));

        keys = new LinearLayout(c);
        for (int i = 0; i < VK.length; i++) add(VK[i], LABEL[i], SAY[i]);
        for (int i = 2; i <= 12; i++) add(0x6F + i, "F" + i, null);        // not F1: UltraViewer opens its chat with it and does not pass it on
        all = new HorizontalScrollView(c);
        all.setHorizontalScrollBarEnabled(false); all.setHorizontalFadingEdgeEnabled(true); all.setFadingEdgeLength(dp(28));
        all.setOverScrollMode(OVER_SCROLL_NEVER);       // at its end, the bounce would swallow the next tap
        all.addView(keys);
        addView(all, new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        fold = new ImageView(c);
        fold.setScaleType(ImageView.ScaleType.CENTER); fold.setImageTintList(ColorStateList.valueOf(c.getColor(R.color.text)));
        fold.setBackground(Ui.fill(c, android.R.color.transparent)); fold.setOnClickListener(v -> fold(!folded));
        addView(fold, new LayoutParams(dp(44), ViewGroup.LayoutParams.MATCH_PARENT));
        fold(false);
        light(false);
    }

    private int dp(float v) { return Ui.dp(getContext(), v); }

    private void add(int vk, String label, String say) {
        TextView t = Ui.text(getContext(), label, 13, R.color.text);
        t.setGravity(Gravity.CENTER); t.setMinWidth(dp(48)); t.setPadding(dp(7), 0, dp(7), 0);
        t.setBackground(Ui.fill(getContext(), android.R.color.transparent)); t.setFocusable(false);
        if (say != null) t.setContentDescription(say);
        if (vk < 3) { latch[vk] = t; t.setOnClickListener(v -> latch(vk, !latched[vk])); } else t.setOnClickListener(v -> screen.key(vk));
        keys.addView(t, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    // ---- Ctrl, Alt and Shift ----

    private void latch(int i, boolean on) {
        if (latched[i] == on) return;
        latched[i] = on;
        screen.hold(LATCH_VK[i], on);
        latch[i].setBackground(Ui.fill(getContext(), on ? R.color.glow : android.R.color.transparent)); latch[i].setTextColor(getContext().getColor(on ? R.color.black : R.color.text));
        if (Build.VERSION.SDK_INT >= 30) latch[i].setStateDescription(getContext().getText(on ? R.string.on : R.string.off));
    }
    void unlatch() { for (int i = 0; i < 3; i++) latch(i, false); }

    /** Nothing may stay pressed that nobody can see. */
    void show(boolean on) { if (!on) { unlatch(); fold(false); } setVisibility(on ? VISIBLE : GONE); }

    /** Only the dots and the arrow remain. The arrow stays where it is, so that another tap brings the keys back. */
    private void fold(boolean on) {
        if (on) unlatch();
        folded = on;
        all.setVisibility(on ? GONE : VISIBLE);
        fold.setImageResource(on ? R.drawable.ic_unfold : R.drawable.ic_fold);
        fold.setContentDescription(getContext().getText(on ? R.string.keys_unfold : R.string.keys_fold));
    }

    // ---- Its place ----

    /** As wide as Esc to Enter. Half of the next key shows that there are more. */
    private int full(int room) { return Math.min(room - 2 * gap, dp(656)); }
    @Override protected void onMeasure(int w, int h) { super.onMeasure(MeasureSpec.makeMeasureSpec(folded ? dp(88) : full(MeasureSpec.getSize(w)), MeasureSpec.EXACTLY), h); }

    void foot(int height) { if (height != foot) { foot = height; requestLayout(); } }

    private int wide() { return ((View) getParent()).getWidth(); }
    private int high() { return ((View) getParent()).getHeight(); }
    private float farX() { return wide() - getWidth() - gap; }
    private float farY() { return high() - getHeight() - Math.max(gap, foot); }
    private float within(float at, float far) { return Math.max(gap, Math.min(far, at)); }

    /** Puts the bar where the user wants it, or as near as there is room. To be called whenever that room changes. */
    void settle() { settle(false); }
    private void settle(boolean slide) {
        if (held) return;
        float tx = within((x == CENTRE ? (wide() + full(wide())) / 2f : x * density) - getWidth(), farX()), ty = within(y * density, farY());
        animate().cancel();
        if (slide) animate().translationX(tx).translationY(ty).setDuration(120); else { setTranslationX(tx); setTranslationY(ty); }
        // At an edge the picture may move out from under it, unless hardly anything of it would be left.
        boolean covers = getVisibility() == VISIBLE && !folded && farY() > 2 * getHeight();
        screen.cover(covers && ty <= gap ? ty + getHeight() : 0, covers && ty >= farY() ? high() - ty : 0);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { downX = e.getRawX(); downY = e.getRawY(); return e.getX() < grip.getRight(); }
        float up = Math.abs(e.getRawY() - downY);
        if (e.getActionMasked() != MotionEvent.ACTION_MOVE || up < dp(24) || up < 2 * Math.abs(e.getRawX() - downX)) return false;
        take(e);
        return true;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) take(e);
        else if (a != MotionEvent.ACTION_MOVE) drop(e);
        else if (held) { setTranslationX(within(fromX + e.getRawX(), farX())); setTranslationY(within(fromY + e.getRawY(), farY())); }
        return true;
    }

    private void take(MotionEvent e) {
        animate().cancel();
        held = true;
        fromX = getTranslationX() - e.getRawX(); fromY = getTranslationY() - e.getRawY();
        light(true);
    }

    /** Close to the upper or lower edge it goes all the way there. */
    private void drop(MotionEvent e) {
        if (!held) return;
        held = false;
        light(false);
        if (Math.hypot(e.getRawX() - downX, e.getRawY() - downY) > dp(4)) {
            float ty = getTranslationY();
            x = (getTranslationX() + getWidth()) / density;
            y = ty > farY() - dp(20) ? BOTTOM : ty < gap + dp(20) ? 0 : ty / density;
            place.edit().putFloat("right", x).putFloat("y", y).apply();
        }
        settle(true);
    }

    private void light(boolean on) {
        frame.setStroke(dp(1), getContext().getColor(on ? R.color.glow : R.color.line));
        grip.setImageTintList(ColorStateList.valueOf(getContext().getColor(on ? R.color.glow : R.color.quiet)));
    }
}
