package org.androviewer.app;

import android.content.Context;
import android.text.InputType;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import java.util.ArrayList;
import java.util.List;

/** Shows the Windows picture, and turns touches and typing into mouse and keyboard input for it. */
final class ScreenView extends SurfaceView implements SurfaceHolder.Callback, Gestures.Out {
    interface Typing { void typed(); void clicked(float viewX, float viewY); }

    // Windows mouse flags: move with absolute coordinates, then one per button.
    private static final int MOVE = 0x8001, WHEEL = 0x0800, WHEEL_X = 0x1000;
    private static final int[] DOWN = {0x0002, 0x0008, 0x0020}, UP = {0x0004, 0x0010, 0x0040};

    final Viewport port = new Viewport();
    final Gestures gestures;
    /** True while another computer is on show: then the pointer is drawn, and it follows the fingers. */
    boolean pointer;
    /** Lies over the picture and knows where the fields of the client go. They are on show, or else a whole window is. */
    private final Board board;
    boolean fields;
    String title = "";
    private final Typing typing;
    private final float dp;
    private final Runnable hold = this::checkHold;
    private int buttons;

    ScreenView(Context c, Board board, Typing typing) {
        super(c);
        this.board = board;
        this.typing = typing;
        dp = getResources().getDisplayMetrics().density;
        gestures = new Gestures(port, dp, this);
        setFocusable(true); setFocusableInTouchMode(true); setDefaultFocusHighlightEnabled(false);
        getHolder().addCallback(this);
    }

    // ---- Picture ----

    @Override public void surfaceCreated(SurfaceHolder h) { }
    @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int height) { port.setView(w, height); Display.surface(h.getSurface(), w, height); show(); }
    @Override public void surfaceDestroyed(SurfaceHolder h) { Display.surface(null, 1, 1); }

    /** Tells the drawing thread where the picture goes now. */
    void show() {
        if (pointer) Display.view(port.x, port.y, port.scale, gestures.px, gestures.py, Math.max(port.scale, 36 * dp / 32));
        else if (fields) Display.pieces(board.pieces);
        else { float[] all = cut(); Display.pieces(all); board.outline(all, title); }
    }

    /** Only the window on show, and menus that opened over it. The rest of the Windows desktop stays away. */
    private float[] cut() {
        List<float[]> l = new ArrayList<>();
        l.add(port.piece());
        for (Display.Window w : Display.windows.values()) if (w.pops() && l.size() < 8) l.add(port.piece(w.left, w.top, w.width(), w.height()));
        float[] all = new float[l.size() * 7];
        for (int i = 0; i < all.length; i++) all[i] = l.get(i / 7)[i % 7];
        return all;
    }

    /** Puts the pointer in the middle. The other computer hears of it with the first click or move. */
    void centre() { gestures.px = port.middleX(); gestures.py = port.middleY(); show(); }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        port.setView(w, h);
        if (port.low() && !gestures.pans) reveal();
        show();
    }

    /** Keeps the place of typing on show: a small window in front, such as the chat, or else where the pointer is. */
    void reveal() {
        Display.Window d = Display.dialog();
        if (d != null) port.reveal(d.left, d.top, d.right, d.bottom); else port.reveal(gestures.px, gestures.py, 72 * dp);
    }

    /** The key bar lies over an edge now, or no longer. The place of typing and the pointer come out from under it. */
    void cover(float top, float bottom) {
        float x = port.x + gestures.px * port.scale, y = port.y + gestures.py * port.scale;
        if (!port.cover(top, bottom)) return;
        if (Display.dialog() != null || (port.low() || gestures.mouse) && x >= 0 && y >= 0 && x <= getWidth() && y <= getHeight()) reveal();
        show();
    }

    // ---- Touch and mouse ----

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (e.isFromSource(InputDevice.SOURCE_MOUSE)) return mouse(e);
        if (fields && e.getActionMasked() == MotionEvent.ACTION_DOWN) board.aim(port, e.getX(), e.getY());
        int a, n = e.getPointerCount();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: a = Gestures.DOWN; break;
            case MotionEvent.ACTION_POINTER_DOWN: a = Gestures.MORE; break;
            case MotionEvent.ACTION_MOVE: a = Gestures.MOVE; break;
            case MotionEvent.ACTION_POINTER_UP: a = Gestures.FEWER; break;
            case MotionEvent.ACTION_UP: a = Gestures.UP; break;
            default: a = Gestures.CANCEL;
        }
        gestures.touch(a, n, e.getX(0), e.getY(0), n > 1 ? e.getX(1) : 0, n > 1 ? e.getY(1) : 0, e.getEventTime());
        removeCallbacks(hold);
        long d = gestures.deadline();
        if (d > 0) postDelayed(hold, Math.max(0, d - android.os.SystemClock.uptimeMillis()));
        if (a == Gestures.UP) performClick();
        return true;
    }

    /** A real mouse, connected to the phone. */
    private boolean mouse(MotionEvent e) {
        if (fields && buttons == 0) board.aim(port, e.getX(), e.getY());
        gestures.px = port.nearX(port.remoteX(e.getX())); gestures.py = port.nearY(port.remoteY(e.getY()));
        move((int) gestures.px, (int) gestures.py);
        int now = e.getActionMasked() == MotionEvent.ACTION_CANCEL ? 0 : e.getButtonState();
        int[] mask = {MotionEvent.BUTTON_PRIMARY, MotionEvent.BUTTON_SECONDARY, MotionEvent.BUTTON_TERTIARY};
        for (int i = 0; i < 3; i++) if (((now ^ buttons) & mask[i]) != 0) button(i, (now & mask[i]) != 0);
        buttons = now;
        if (e.getActionMasked() == MotionEvent.ACTION_SCROLL) wheel((int) (e.getAxisValue(MotionEvent.AXIS_HSCROLL) * 120), (int) (e.getAxisValue(MotionEvent.AXIS_VSCROLL) * 120));
        return true;
    }

    @Override public boolean onGenericMotionEvent(MotionEvent e) { return e.isFromSource(InputDevice.SOURCE_MOUSE) ? mouse(e) : super.onGenericMotionEvent(e); }
    private void checkHold() { gestures.tick(android.os.SystemClock.uptimeMillis()); }
    @Override public boolean performClick() { return super.performClick(); }

    @Override public void move(int x, int y) { Display.mouse(x, y, MOVE, 0); show(); }
    @Override public void button(int b, boolean down) {
        Display.mouse((int) gestures.px, (int) gestures.py, MOVE | (down ? DOWN : UP)[b], 0);
        if (!down) typing.clicked(port.x + gestures.px * port.scale, port.y + gestures.py * port.scale);
    }
    @Override public void wheel(int dx, int dy) {
        if (dy != 0) Display.mouse((int) gestures.px, (int) gestures.py, MOVE | WHEEL, dy);
        if (dx != 0) Display.mouse((int) gestures.px, (int) gestures.py, MOVE | WHEEL_X, dx);
    }
    @Override public void held() { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); }
    @Override public void viewChanged() { show(); }

    // ---- Typing ----

    void text(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\n') { key(0x0D); continue; }
            int k = Keys.forChar(c);
            if (k != 0) {
                boolean shift = (k & 0x100) != 0;
                if (shift) hold(0xA0, true);
                key(k & 0xFF);
                if (shift) hold(0xA0, false);
            } else Display.letter(c);
        }
        typing.typed();
    }
    void key(int vk) { hold(vk, true); hold(vk, false); typing.typed(); }
    void hold(int vk, boolean down) { Display.key(vk, down); }

    private int asked = -1;
    /** Another field needs another keyboard. */
    boolean changed() { return asked != next(); }
    /** What comes after the field that is being filled in: the password after the partner's ID, and then the Connect button. */
    private int next() { return !fields || board.target != Board.PARTNER && board.target != Board.PASSWORD ? -1 : board.target + 1; }

    @Override public boolean onCheckIsTextEditor() { return true; }

    @Override public InputConnection onCreateInputConnection(EditorInfo i) {
        // An ID has only digits. Not one of the password types for the rest: some phones then black out the whole screen, also for someone this phone is shared with.
        int next = asked = next();
        i.inputType = next == Board.PASSWORD ? InputType.TYPE_CLASS_NUMBER : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        i.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            | (next == Board.PASSWORD ? EditorInfo.IME_ACTION_NEXT : next == Board.CONNECT ? EditorInfo.IME_ACTION_GO : EditorInfo.IME_ACTION_NONE | EditorInfo.IME_FLAG_NO_ENTER_ACTION);
        return new BaseInputConnection(this, false) {
            private String composing = "";
            /** Sends only what changed since the last suggestion the keyboard showed. */
            private void replace(String now) {
                int same = 0, max = Math.min(now.length(), composing.length());
                while (same < max && now.charAt(same) == composing.charAt(same)) same++;
                if (same > 0 && Character.isHighSurrogate(now.charAt(same - 1))) same--;
                for (int n = composing.codePointCount(same, composing.length()); n > 0; n--) key(0x08);
                if (same < now.length()) text(now.substring(same));
            }
            @Override public boolean setComposingText(CharSequence s, int at) { replace(s.toString()); composing = s.toString(); return true; }
            @Override public boolean commitText(CharSequence s, int at) { replace(s.toString()); composing = ""; return true; }
            @Override public boolean finishComposingText() { composing = ""; return true; }
            @Override public boolean setComposingRegion(int a, int b) { return true; }
            @Override public boolean deleteSurroundingText(int before, int after) { for (; before > 0; before--) key(0x08); for (; after > 0; after--) key(0x2E); return true; }
            @Override public boolean performEditorAction(int a) {
                if (next < 0) key(0x0D); else { board.aim(port, next); centre(); button(0, true); button(0, false); }
                return true;
            }
        };
    }

    @Override public boolean onKeyDown(int code, KeyEvent e) {
        int vk = Keys.forCode(code);
        if (screenShift(vk, e)) return true;
        if (vk > 0) { hold(vk, true); return true; }
        int c = e.getUnicodeChar(e.getMetaState() & ~(KeyEvent.META_CTRL_MASK | KeyEvent.META_ALT_MASK));
        if (c == 0 || (c & KeyCharacterMap.COMBINING_ACCENT) != 0) return super.onKeyDown(code, e);
        int k = Keys.forChar((char) c);
        if (k != 0 && e.isShiftPressed() == ((k & 0x100) != 0)) { key(k & 0xFF); return true; }
        if (e.isShiftPressed()) hold(0xA0, false);      // text() presses Shift itself
        text(new String(Character.toChars(c)));
        if (e.isShiftPressed()) hold(0xA0, true);
        return true;
    }
    /** The Shift key of a keyboard on the screen only changes its own letters. */
    private static boolean screenShift(int vk, KeyEvent e) { return (vk == 0xA0 || vk == 0xA1) && (e.getFlags() & KeyEvent.FLAG_SOFT_KEYBOARD) != 0; }

    @Override public boolean onKeyUp(int code, KeyEvent e) {
        int vk = Keys.forCode(code);
        if (vk == 0) return super.onKeyUp(code, e);
        if (screenShift(vk, e)) return true;
        hold(vk, false);
        if (vk < 0xA0) typing.typed();
        return true;
    }
}
