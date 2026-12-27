package org.androviewer.app;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;
import java.util.Collections;

/**
 * A small tab at the edge of the screen, there while a connection is open and the app is not. A tap leads straight back to the
 * computer on show. If others are connected to this phone, it opens a card to disconnect them. It needs Android's permission
 * to show something over other apps, nothing else.
 */
final class SideTab {
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private final Context c;
    private final WindowManager windows;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SharedPreferences place;
    private LinearLayout box, list;
    private ScrollView card;        // this and the box are null while they are not on show
    private ImageView grip;
    private WindowManager.LayoutParams at;
    private String listed = "";
    private float downX, downY;
    private int downAt;
    private boolean dragged, opening;

    SideTab(Context c) {
        this.c = c;
        windows = c.getSystemService(WindowManager.class);
        place = c.getSharedPreferences("tab", Context.MODE_PRIVATE);
    }

    static boolean allowed(Context c) { return Settings.canDrawOverlays(c); }
    static void allow(Context c) { c.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + c.getPackageName()))); }

    void update() {
        if (MainActivity.open) opening = false;
        boolean others = Share.get(c).state() != Share.State.OFF;
        if (MainActivity.open || !others && Display.viewer() == null || !allowed(c)) { hide(); return; }
        if (box == null) show();
        if (card != null) if (others) fill(); else close();
    }

    void hide() {
        if (box == null) return;
        windows.removeView(box);
        box = null; card = null;
    }

    private void show() {
        box = new LinearLayout(c);
        box.setOnTouchListener((v, e) -> { if (e.getAction() == MotionEvent.ACTION_OUTSIDE) close(); return false; });
        grip = new ImageView(c);
        grip.setImageResource(R.drawable.logo);
        grip.setPadding(dp(2), 0, dp(2), 0);
        grip.setContentDescription(c.getText(R.string.app_name));
        grip.setOnClickListener(v -> tapped());
        grip.setOnTouchListener(this::touch);
        // At the edge Android would take a slide for its own gesture to go back.
        if (Build.VERSION.SDK_INT >= 29) grip.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> v.setSystemGestureExclusionRects(Collections.singletonList(new Rect(0, 0, r - l, b - t))));
        at = new WindowManager.LayoutParams(WRAP, WRAP, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH, PixelFormat.TRANSLUCENT);
        at.setTitle("AndroViewer");
        arrange(place.getBoolean("left", false));
        at.y = Math.round(place.getFloat("height", 0.32f) * height());
        try { windows.addView(box, at); }
        catch (WindowManager.BadTokenException e) { box = null; return; }       // the permission has just been taken away
        grip.setTranslationX(left() ? -dp(40) : dp(40));
        grip.animate().translationX(0).setDuration(200);
    }

    private int dp(float v) { return Ui.dp(c, v); }
    private int width() { return c.getResources().getDisplayMetrics().widthPixels; }
    private int height() { return c.getResources().getDisplayMetrics().heightPixels; }
    private boolean left() { return (at.gravity & Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.LEFT; }

    /** Puts everything at one edge: the round corners look into the screen, and the card opens on that side. */
    private void arrange(boolean left) {
        at.gravity = Gravity.TOP | (left ? Gravity.LEFT : Gravity.RIGHT);
        float r = dp(8);
        GradientDrawable g = new GradientDrawable();
        g.setColor(c.getColor(R.color.black));
        g.setStroke(dp(1), c.getColor(R.color.glow));
        g.setCornerRadii(left ? new float[] {0, 0, r, r, r, r, 0, 0} : new float[] {r, r, 0, 0, 0, 0, r, r});
        grip.setBackground(g);
        for (int i = box.getChildCount(); i-- > 0; ) if (box.getChildAt(i) != grip) box.removeViewAt(i);        // the tab stays: a finger may be on it
        if (grip.getParent() == null) box.addView(grip, new LinearLayout.LayoutParams(dp(36), dp(76)));
        if (card != null) box.addView(card, left ? 1 : 0, new LinearLayout.LayoutParams(dp(312), WRAP));
    }

    /** A tap opens. Sliding takes the tab along, and it stays at the nearer edge. */
    private boolean touch(View v, MotionEvent e) {
        float x = e.getRawX(), y = e.getRawY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: downX = x; downY = y; downAt = at.y; dragged = false; return true;
            case MotionEvent.ACTION_MOVE:
                if (!dragged && Math.hypot(x - downX, y - downY) < ViewConfiguration.get(c).getScaledTouchSlop()) return true;
                if (!dragged) { dragged = true; close(); }
                at.y = Math.max(0, Math.min(height() - dp(76), Math.round(downAt + y - downY)));
                at.x = Math.max(0, Math.round(left() ? x : width() - x) - dp(18));
                windows.updateViewLayout(box, at);
                return true;
            case MotionEvent.ACTION_UP: if (!dragged) v.performClick();      // and then as below
            default:
                if (!dragged || box == null) return true;
                at.x = 0;
                arrange(x < width() / 2f);
                windows.updateViewLayout(box, at);
                place.edit().putBoolean("left", left()).putFloat("height", (float) at.y / height()).apply();
                return true;
        }
    }

    /** The phone was turned. */
    void turned() { if (box != null) { at.y = Math.round(place.getFloat("height", 0.32f) * height()); windows.updateViewLayout(box, at); } }

    private void tapped() {
        Share.State s = Share.get(c).state();
        if (s == Share.State.OFF || s == Share.State.ASKING) open(); else if (card != null) close(); else card();
    }

    private void open() { open(new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)); }
    private void open(Intent what) {
        opening = true;
        c.startActivity(what);
        hide();
        // Android allows this with the permission for the tab, but some makers block it in their own way.
        main.postDelayed(() -> { if (opening) for (ActivityManager.AppTask t : c.getSystemService(ActivityManager.class).getAppTasks()) t.moveToFront(); }, 700);
        main.postDelayed(() -> {
            if (opening) Toast.makeText(c, R.string.tab_blocked, Toast.LENGTH_LONG).show();
            opening = false;
            update();       // the tab stays away once the app is open
        }, 2000);
    }

    // ---- The card: who is connected to this phone ----

    private void card() {
        list = Ui.column(c);
        list.setPadding(dp(16), dp(14), dp(16), dp(16));
        card = new ScrollView(c);
        card.addView(list);
        card.setBackground(c.getDrawable(R.drawable.sheet));
        listed = "";
        fill();
        arrange(left());
    }
    private void close() { if (card != null) { card = null; arrange(left()); } }

    private void fill() {
        Share share = Share.get(c);
        Display.Window pc = Display.viewer();
        boolean watches = share.state() == Share.State.ON && Control.running() == null;
        StringBuilder now = new StringBuilder(share.state().toString()).append(watches);
        for (Display.Person p : share.people()) now.append(p).append(share.leaving(p));
        if (pc != null) now.append(pc.title);
        if (now.toString().equals(listed)) return;
        listed = now.toString();
        list.removeAllViews();
        list.addView(Ui.heading(c, c.getText(R.string.tab_people), 15, R.color.glow));
        Ui.people(c, list);
        if (watches) list.addView(Ui.button(c, R.string.access_title, R.color.glow, v -> open(MainActivity.access(c))), Ui.wide(c, 12));
        list.addView(Ui.button(c, pc != null ? c.getString(R.string.tab_back, Display.name(pc)) : c.getText(R.string.open_app), R.color.text, v -> open()), Ui.wide(c, 12));
    }
}
