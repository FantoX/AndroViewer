package org.androviewer.app;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.accessibilityservice.InputMethod;
import android.annotation.TargetApi;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayDeque;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Carries out clicks and keys from the other side while sharing is on. If Android stops mirroring the screen, it also takes the pictures. */
public final class Control extends AccessibilityService {
    private static volatile Control instance;
    static Control running() { return instance; }

    private static final int LEFT_DOWN = 0x0002, LEFT_UP = 0x0004, RIGHT_UP = 0x0010, MIDDLE_UP = 0x0040, WHEEL = 0x0800;
    /** Somebody clicks or presses a key, and does not only move the mouse. */
    static boolean acts(int kind, int c, int d) { return kind == Display.IN_KEY ? (c & 2) == 0 : kind == Display.IN_MOUSE && (d & 0x2A) != 0; }
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override protected void onServiceConnected() { instance = this; Share.get(this).helped(); MainActivity.controls(this); }
    @Override public boolean onUnbind(android.content.Intent i) { instance = null; return super.onUnbind(i); }
    @Override public void onDestroy() { instance = null; super.onDestroy(); }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) { }
    @Override public void onInterrupt() { }

    /** Called on the connection's thread. */
    void input(int kind, int a, int b, int c, int d) {
        main.post(() -> {
            Share s = Share.get(this);
            if (s.state() != Share.State.ON || s.width() == 0) return;
            if (kind == Display.IN_KEY) { key(a, b, c); return; }
            DisplayMetrics m = new DisplayMetrics();
            getSystemService(WindowManager.class).getDefaultDisplay().getRealMetrics(m);
            float x = (a + 0.5f - s.x()) * m.widthPixels / s.width(), y = (b + 0.5f - s.y()) * m.heightPixels / s.height();
            boolean beside = x < 0 || y < 0 || x >= m.widthPixels || y >= m.heightPixels;       // on the empty desktop around the picture
            x = clamp(x, m.widthPixels); y = clamp(y, m.heightPixels);
            if (kind == Display.IN_POINTER) { point(x, y); return; }
            point(x, y);
            if ((d & LEFT_DOWN) != 0 && !beside) press(x, y);
            if ((d & LEFT_UP) != 0) lift(x, y);
            if ((d & RIGHT_UP) != 0) performGlobalAction(GLOBAL_ACTION_BACK);
            if ((d & MIDDLE_UP) != 0) performGlobalAction(GLOBAL_ACTION_RECENTS);
            if ((d & WHEEL) != 0 && !beside) wheel(x, y, c, m.heightPixels);
        });
    }

    /** One picture of the screen, or null. */
    @TargetApi(30) void picture(Executor on, Consumer<Bitmap> to) {
        takeScreenshot(android.view.Display.DEFAULT_DISPLAY, on, new TakeScreenshotCallback() {
            @Override public void onSuccess(ScreenshotResult r) {
                try (HardwareBuffer b = r.getHardwareBuffer()) {
                    Bitmap picture = Bitmap.wrapHardwareBuffer(b, r.getColorSpace());
                    to.accept(picture == null ? null : picture.copy(Bitmap.Config.ARGB_8888, false));
                }
            }
            @Override public void onFailure(int code) { to.accept(null); }
        });
    }

    private static float clamp(float v, int size) { return Math.max(0, Math.min(size - 1, v)); }

    // ---- Finger: one stroke that keeps going while the button is down ----

    private static final int DOWN = 0, MOVE = 1, UP = 2;
    private static final class Step { final int what; final float x, y; Step(int w, float x, float y) { what = w; this.x = x; this.y = y; } }
    private final ArrayDeque<Step> steps = new ArrayDeque<>();
    private GestureDescription.StrokeDescription stroke;
    private boolean pressed, busy;
    private float atX, atY;

    private void press(float x, float y) { pressed = true; steps.add(new Step(DOWN, x, y)); next(); }
    private void point(float x, float y) { if (pressed) { steps.add(new Step(MOVE, x, y)); next(); } }
    private void lift(float x, float y) { if (pressed) { pressed = false; steps.add(new Step(UP, x, y)); next(); } }
    void release() { main.post(() -> { if (pressed) lift(atX, atY); held(0xA0, false); }); }

    private void next() {
        if (busy || steps.isEmpty()) return;
        Path p = new Path();
        boolean starts = steps.peek().what == DOWN, ends = false, moved = false;
        if (starts) { Step s = steps.poll(); atX = s.x; atY = s.y; stroke = null; }
        else if (stroke == null) { steps.poll(); next(); return; }
        p.moveTo(atX, atY);
        while (!steps.isEmpty() && steps.peek().what != DOWN) {
            Step s = steps.poll();
            if (s.x != atX || s.y != atY) { p.lineTo(s.x, s.y); atX = s.x; atY = s.y; moved = true; }
            if (s.what == UP) { ends = true; break; }
        }
        if (!starts && !moved && !ends) { next(); return; }     // Android cancels a stroke in which nothing happens
        if (!moved) p.lineTo(atX, atY);
        long time = moved ? 40 : ends && starts ? 60 : 10;
        stroke = stroke == null ? new GestureDescription.StrokeDescription(p, 0, time, !ends) : stroke.continueStroke(p, 0, time, !ends);
        send(stroke, ends);
    }

    private void send(GestureDescription.StrokeDescription s, boolean last) {
        busy = true;
        boolean ok = dispatchGesture(new GestureDescription.Builder().addStroke(s).build(), new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription g) { finished(last); }
            @Override public void onCancelled(GestureDescription g) { finished(true); }
        }, main);
        if (!ok) finished(true);
    }
    private void finished(boolean last) { busy = false; if (last) stroke = null; next(); }

    private void wheel(float x, float y, int amount, int height) {
        if (busy || pressed) return;
        float by = Math.max(-height * 0.35f, Math.min(height * 0.35f, amount / 120f * height * 0.12f));
        Path p = new Path();
        p.moveTo(x, y); p.lineTo(x, clamp(y + by, height));
        send(new GestureDescription.StrokeDescription(p, 0, 120), true);
    }

    // ---- Keys ----

    private boolean shift, ctrl;
    private void held(int vk, boolean down) { if (vk == 0x10 || vk == 0xA0 || vk == 0xA1) shift = down; else ctrl = down; }

    private void key(int vk, int scan, int flags) {
        boolean down = (flags & 2) == 0;
        if ((flags & 4) != 0) { if (down) text(String.valueOf((char) scan)); return; }
        if (vk == 0x10 || vk == 0x11 || vk >= 0xA0 && vk <= 0xA3) { held(vk, down); return; }
        if (!down) return;
        switch (vk) {
            case 0x1B: performGlobalAction(GLOBAL_ACTION_BACK); return;
            case 0x5B: case 0x5C: performGlobalAction(GLOBAL_ACTION_HOME); return;
            case 0x2C: return;
            case 0x08: press(KeyEvent.KEYCODE_DEL); return;
            case 0x2E: press(KeyEvent.KEYCODE_FORWARD_DEL); return;
            case 0x0D: press(KeyEvent.KEYCODE_ENTER); return;
            case 0x09: press(KeyEvent.KEYCODE_TAB); return;
            case 0x25: press(KeyEvent.KEYCODE_DPAD_LEFT); return;
            case 0x26: press(KeyEvent.KEYCODE_DPAD_UP); return;
            case 0x27: press(KeyEvent.KEYCODE_DPAD_RIGHT); return;
            case 0x28: press(KeyEvent.KEYCODE_DPAD_DOWN); return;
            case 0x24: press(KeyEvent.KEYCODE_MOVE_HOME); return;
            case 0x23: press(KeyEvent.KEYCODE_MOVE_END); return;
            default:
        }
        if (ctrl) {
            int id = vk == 'C' ? android.R.id.copy : vk == 'V' ? android.R.id.paste : vk == 'X' ? android.R.id.cut : vk == 'A' ? android.R.id.selectAll : 0;
            if (id != 0 && Build.VERSION.SDK_INT >= 33) { InputMethod.AccessibilityInputConnection to = connection(); if (to != null) to.performContextMenuAction(id); }
            return;
        }
        char c = Keys.toChar(vk, shift);
        if (c != 0) text(String.valueOf(c));
    }

    private InputMethod.AccessibilityInputConnection connection() {
        InputMethod m = Build.VERSION.SDK_INT >= 33 ? getInputMethod() : null;
        return m == null ? null : m.getCurrentInputConnection();
    }

    private void text(String s) {
        if (Build.VERSION.SDK_INT >= 33) {
            InputMethod.AccessibilityInputConnection to = connection();
            if (to != null) { to.commitText(s, 1, null); return; }
        }
        edit(s, 0);
    }

    private void press(int code) {
        if (Build.VERSION.SDK_INT >= 33) {
            InputMethod.AccessibilityInputConnection to = connection();
            if (to != null) {
                long t = android.os.SystemClock.uptimeMillis();
                to.sendKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0));
                to.sendKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0));
                return;
            }
        }
        if (code == KeyEvent.KEYCODE_DEL) edit("", 1);
    }

    /** Older Android versions: rewrite the text of the focused field. */
    private void edit(String add, int remove) {
        AccessibilityNodeInfo f = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (f == null || !f.isEditable()) return;
        CharSequence old = f.isShowingHintText() || f.getText() == null ? "" : f.getText();
        int end = Math.max(0, old.length() - remove);
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, old.subSequence(0, end) + add);
        f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
    }
}
