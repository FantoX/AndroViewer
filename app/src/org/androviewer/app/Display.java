package org.androviewer.app;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Surface;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The picture and the input of the Windows programs. The native half is in app/native. */
final class Display {
    // Must match runtime/driver/protocol.h.
    static final int DESKTOP = 2, PLACE = 5, ORDER = 6, GONE = 7, TITLE = 8, ACTIVE = 9, LOOK = 11, INPUT = 12, TRAY = 13, CARET = 14, PEOPLE = 16, ALIVE = 17, COPIED = 18;
    static final int MOUSE = 101, KEY = 102, POST = 104, MOVE = 105, ASK_CARET = 106, ASK_PEOPLE = 107, ASK_ALIVE = 108;
    static final int IN_MOUSE = 1, IN_KEY = 2, IN_POINTER = 3;
    private static final int CAPTION = 0x00C00000, MINIMISED = 0x20000000;

    /** One window of a Windows program. Main thread only. */
    static final class Window {
        final int id;
        int left, top, right, bottom, style, exStyle, owner;
        boolean shown;
        String title = "", kind = "";
        Window(int id) { this.id = id; }
        int width() { return right - left; }
        int height() { return bottom - top; }
        /** On the desktop, though perhaps minimised. */
        boolean open() { return shown && width() > 1 && height() > 1; }
        boolean visible() { return open() && (style & MINIMISED) == 0; }
        boolean resizes() { return (style & 0x00050000) == 0x00050000; }
        /** What Windows draws around it: edges, and a title bar with buttons that make no sense on a phone. The app does not show them. */
        int edge() { return (style & CAPTION) != CAPTION ? 0 : resizes() ? 4 : 3; }
        int bar() { return (style & CAPTION) != CAPTION ? 0 : edge() + BAR; }
        boolean closes() { return (style & (CAPTION | 0x00080000)) == (CAPTION | 0x00080000); }
        /** A message, or another window with a title that keeps its size. */
        boolean small() { return visible() && (style & CAPTION) == CAPTION && !resizes() && width() > 60 && height() > 40; }
        /** A list or menu that has opened over another window. */
        boolean pops() { return visible() && (style & CAPTION) != CAPTION && !resizes() && width() > 20 && height() > 20; }
    }

    /** Somebody who is connected to this phone, as UltraViewer lists them. */
    static final class Person {
        final int key;
        final String name;
        Person(int key, String name) { this.key = key; this.name = name; }
        @Override public String toString() { return key + name; }
    }

    /** Answers whether a text field is waiting for typing. Called on the main thread. */
    interface Caret { void caret(boolean typing, int x, int y); }
    /** What Windows programs want from the phone. The first two arrive on the connection's thread. */
    interface Screen { void look(); void input(int kind, int a, int b, int c, int d); void copied(String text); }

    static final Map<Integer, Window> windows = new LinkedHashMap<>();
    static List<Person> people = new ArrayList<>();
    static int active, trayWindow, trayId, trayMessage;
    /** Windows has its desktop. */
    static boolean desktop;
    /** UltraViewer has answered since this was last set to false. */
    static boolean alive;
    /** The Windows desktop at rest and while the phone is shared: room for the phone's picture upright and on its side. */
    static final int WIDTH = 1600, HEIGHT = 1200;
    /** The height of a title bar. Our Windows always runs with its standard sizes. */
    static final int BAR = 26;
    /** Its size now. */
    static int width = WIDTH, height = HEIGHT;
    /** Called on the main thread after windows or people came, went or changed. */
    static Runnable watcher;
    static Caret caret;
    static volatile Screen screen;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Runnable changed = () -> { if (watcher != null) watcher.run(); };

    private Display() { }
    static { System.loadLibrary("androviewer"); }

    static native int start(String path, int width, int height);
    private static native void size(int width, int height);
    static native void surface(Surface s, int width, int height);
    /** Shows the desktop with its pointer. */
    static native void view(float x, float y, float scale, float pointerX, float pointerY, float pointerScale);
    /** Shows only pieces of the desktop. Each has seven numbers: left, top, width and height there, then x, y and scale in the view. */
    static native void pieces(float[] list);
    /** UltraViewer's window shows a green light and an ID: it is connected to its server. */
    static native boolean online(int window);
    static native void send(int type, int window, int a, int b, int c, int d, int e);
    static native void picture(ByteBuffer rgba, int width, int height, int stride, int around);
    static native int unpack(int fd, long offset, long length, String folder);
    /** How far that is, in percent. */
    static native int unpacked();

    private static void event(int type, int window, int[] v, byte[] data) {
        if (type == LOOK || type == INPUT) {
            Screen s = screen;
            if (s == null) return;
            if (type == LOOK) s.look(); else s.input(v[0], v[1], v[2], v[3], v[4]);
            return;
        }
        main.post(() -> onMain(type, window, v, data));
    }

    static void resize(int w, int h) { if (w != width || h != height) size(width = w, height = h); }

    private static Window window(int id) {
        Window w = windows.get(id);
        if (w == null) windows.put(id, w = new Window(id));
        return w;
    }

    private static void onMain(int type, int id, int[] v, byte[] data) {
        switch (type) {
            case PLACE: {
                Window w = window(id);
                w.left = v[0]; w.top = v[1]; w.right = v[2]; w.bottom = v[3]; w.shown = v[4] != 0; w.style = v[5]; w.exStyle = v[6]; w.owner = v[7];
                break;
            }
            case TITLE: {
                String s = data == null ? "" : new String(data, StandardCharsets.UTF_16LE);
                if (v[0] == 1) window(id).kind = s; else window(id).title = s;
                break;
            }
            case GONE: windows.remove(id); if (trayWindow == id) trayWindow = 0; break;
            case PEOPLE: people(data == null ? "" : new String(data, StandardCharsets.UTF_16LE)); return;
            case ALIVE: alive = true; return;
            case COPIED: if (screen != null && data != null) screen.copied(new String(data, StandardCharsets.UTF_16LE)); return;
            case DESKTOP: desktop = true; break;
            case ACTIVE: active = id; break;
            case TRAY: if (v[0] == 2) trayWindow = 0; else if (v[2] != 0) { trayWindow = id; trayId = v[1]; trayMessage = v[2]; } break;
            case CARET: if (caret != null) caret.caret(v[0] != 0, v[1], v[2]); return;
            default: return;
        }
        tell();
    }

    private static void tell() { main.removeCallbacks(changed); main.post(changed); }
    /** The Windows side has ended. */
    static void forget() { windows.clear(); people = new ArrayList<>(); trayWindow = 0; desktop = false; alive = true; queue.clear(); keys.clear(); loose.clear(); buttons = 0; }

    // ---- Which window is which ----

    /** UltraViewer's own window, with the ID and password fields. */
    static Window client() {
        for (Window w : windows.values()) if (w.title.startsWith("UltraViewer ") && w.kind.startsWith("ThunderRT6Form") && (w.style & CAPTION) == CAPTION && !w.resizes()) return w;
        return null;
    }

    /** The window that shows another computer: the only kind UltraViewer lets people resize. */
    static Window viewer() {
        Window found = null;
        for (Window w : windows.values()) if (w.visible() && w.resizes() && w.kind.contains("Form") && w.width() > 300 && w.height() > 200) found = w;
        return found;
    }

    /** A message or other small window in front of the client, or null. A message box of one of UltraViewer's helpers can be there without being active. */
    static Window dialog() {
        Window a = windows.get(active);
        if (a != null && a != client() && a.small()) return a;
        a = null;
        for (Window w : windows.values()) if (w.kind.equals("#32770") && w.small()) a = w;
        return a;
    }

    /** UltraViewer's chat window, or null. It is open as long as there is a connection, in either direction. */
    private static Window chat() {
        for (Window w : windows.values()) if (w.title.endsWith("Chat Manager")) return w;
        return null;
    }
    static boolean connected() { Window w = chat(); return w != null && w.visible(); }

    /** What a window that shows another computer says about it. Its title is "NAME (ID) - UltraViewer". */
    static String name(Window viewer) { int i = viewer.title.lastIndexOf(" ("); return i > 0 ? viewer.title.substring(0, i) : viewer.title; }
    private static String id(Window viewer) { return viewer.title.substring(Math.max(0, viewer.title.lastIndexOf('('))).replaceAll("[^0-9]", ""); }

    // ---- People: the list in the chat window ----

    static void askPeople() { Window w = chat(); if (w != null) send(ASK_PEOPLE, w.id, 0, 0, 0, 0, 0); else people(""); }

    /** Reads a line for each person: key, tab, ID, tab, name. The list also has the computers this phone controls. */
    private static void people(String list) {
        Set<String> controlled = new HashSet<>(), names = new HashSet<>(), twice = new HashSet<>();
        for (Window w : windows.values()) if (w.resizes() && w.kind.contains("Form")) controlled.add(id(w));
        List<String[]> rows = new ArrayList<>();
        for (String line : list.split("\n")) {
            String[] p = line.split("\t", 3);
            if (p.length < 3) continue;
            p[1] = p[1].replaceAll("[^0-9]", "");
            if (controlled.contains(p[1])) continue;
            if (p[2].isEmpty()) p[2] = p[1];
            if (!names.add(p[2])) twice.add(p[2]);
            rows.add(p);
        }
        List<Person> now = new ArrayList<>();
        for (String[] p : rows) now.add(new Person(Integer.parseUnsignedInt(p[0]), !twice.contains(p[2]) ? p[2] : p[2] + " \u2026" + p[1].substring(Math.max(0, p[1].length() - 3))));
        if (now.toString().equals(people.toString())) return;
        people = now;
        tell();
    }

    /** Presses the button in UltraViewer's list that ends this person's connection. UltraViewer then asks whether that is meant. */
    static void leave(int key) { Window w = chat(); if (w != null) send(ASK_PEOPLE, w.id, key, 0, 0, 0, 0); }

    private static final Set<Integer> before = new HashSet<>();
    /** Windows that are open already cannot be that question. */
    static void expectQuestion() { before.clear(); for (Window w : windows.values()) if (w.visible()) before.add(w.id); }
    /** Presses Ok in the question once it is there. The button sits at a fixed distance from the lower right corner. */
    static boolean confirmLeave() {
        for (Window w : windows.values()) {
            if (before.contains(w.id) || !w.visible() || w.width() < 300 || w.height() < 100 || !w.title.equals("UltraViewer") || !w.kind.startsWith("ThunderRT6Form")) continue;
            mouse(w.right - 158, w.bottom - 24, 0x8003, 0);
            mouse(w.right - 158, w.bottom - 24, 0x8005, 0);
            return true;
        }
        return false;
    }

    static void askAlive() { Window w = client(); if (w != null) send(ASK_ALIVE, w.id, 0, 0, 0, 0, 0); else alive = true; }

    /** Brings back a client that was minimised or went to the notification area. */
    static void showClient() {
        Window own = client();
        if (own != null && own.shown && (own.style & MINIMISED) != 0) send(POST, own.id, 0x112, 0xF120, 0, 0, 0);
        else if (trayWindow != 0) for (int m : new int[] {0x201, 0x202, 0x203, 0x202}) send(POST, trayWindow, trayMessage, trayId, m, 0, 0);
    }

    /** The active window may have got its place on a larger desktop, and be outside now. Brings it back. */
    static void reach() {
        Window w = windows.get(active);
        if (w == null || !w.visible() || w.resizes()) return;
        int x = Math.max(0, Math.min(w.left, width - w.width())), y = Math.max(0, Math.min(w.top, height - w.height()));
        if (x != w.left || y != w.top) send(MOVE, w.id, x, y, 0, 0, 0);
    }

    // ---- Input ----

    /** UltraViewer collects mouse events for a moment and passes them on together. In such a bundle a click can move to where the
     *  pointer went afterwards, and two clicks can get mixed up. So whatever follows a click or a key waits, as with a hand. */
    private static final int KEY_MS = 25, PRESS_MS = 120, RELEASE_MS = 180, PRESS = 0x2A, RELEASE = 0x54;
    private static final ArrayDeque<int[]> queue = new ArrayDeque<>();
    private static final Runnable next = Display::next;
    private static long free;
    private static boolean pressed;     // the last thing sent was the press of a button

    private static boolean moves(int[] e) { return e != null && e[0] == MOUSE && (e[3] & ~0x8000) == 1; }

    private static void input(int... e) {
        if (moves(e) && moves(queue.peekLast())) queue.pollLast();      // only the newest place counts
        queue.add(e);
        next();
    }

    private static void next() {
        main.removeCallbacks(next);
        for (int[] e; (e = queue.peek()) != null; queue.poll()) {
            long now = SystemClock.uptimeMillis();
            boolean lifts = e[0] == MOUSE && (e[3] & RELEASE) != 0;
            if (now < free && !(lifts && pressed && viewer() != null)) { main.postAtTime(next, free); return; }     // a tap goes out in one piece, see again
            if (e[0] == POST) send(POST, e[1], e[2], 0, 0, 0, 0); else send(e[0], 0, e[1], e[2], e[3], e[4], 0);
            pressed = e[0] == MOUSE && (e[3] & PRESS) != 0;
            free = now + (e[0] == KEY ? KEY_MS : pressed ? PRESS_MS : lifts ? RELEASE_MS : 0);
        }
    }

    static void mouse(int x, int y, int flags, int data) {
        input(MOUSE, x, y, flags, data);
        lastX = x; lastY = y;
        buttons = (buttons | flags & PRESS) & ~((flags & RELEASE) >> 1);
        if ((flags & PRESS) != 0) main.removeCallbacks(again);
        if ((flags & 2) != 0) clicked = viewer() != null;
        if ((flags & 4) != 0) repeat(700);
    }
    /** UltraViewer obeys the mouse of the other side only after it has seen this side's mouse once. Moves it in an empty corner. */
    static void nudge() { for (int i = 3; i > 1; i--) mouse(width - i, height - i, 0x8001, 0); }
    static void key(int vk, boolean down) {
        press(vk, down);
        if (vk == 9 || vk >= 0x25 && vk <= 0x28) loose.add(vk);
        if (!loose.isEmpty()) { main.removeCallbacks(tidy); main.postDelayed(tidy, 500); }
    }
    private static void press(int vk, boolean down) {
        input(KEY, vk, Keys.scan(vk), (down ? 0 : 2) | (Keys.extended(vk) ? 1 : 0), 0);
        if (down) keys.add(vk); else keys.remove(vk);
    }

    // ---- Letting go: what stays pressed on another computer gets in the way of the person there, even after the session ----

    private static final Set<Integer> keys = new LinkedHashSet<>(), loose = new LinkedHashSet<>();
    private static final Runnable again = Display::again, tidy = Display::tidy;
    private static int lastX, lastY, buttons;
    private static boolean last, clicked;

    /** While somebody moves that computer's own mouse, and half a second longer, UltraViewer there ignores ours. If that swallows the
     *  release of the left button, the button stays down. A release too many does nothing, so it goes out twice more. The right button
     *  would open its menu again. */
    private static void repeat(int ms) { last = ms > 1000; main.removeCallbacks(again); main.postDelayed(again, ms); }
    private static void again() {
        if (viewer() == null || (buttons & 2) != 0) return;
        input(MOUSE, lastX, lastY, 0x8005, 0);
        if (!last) repeat(1100);
    }

    /** UltraViewer keeps the release of Tab and the arrows for itself, unless Ctrl, Alt or Shift is down. */
    private static void tidy() {
        if (viewer() == null) { loose.clear(); return; }
        boolean helped = false;
        for (int k : keys) if (k >= 0x10 && k <= 0x12 || k >= 0xA0 && k <= 0xA5) helped = true; else { main.postDelayed(tidy, 500); return; }
        if (!helped) press(0x11, true);
        for (int k : loose) press(k, false);
        if (!helped) press(0x11, false);
        loose.clear();
    }

    /** Lets go of everything. */
    static void release() {
        for (int k : new ArrayList<>(keys)) press(k, false);
        if (!loose.isEmpty()) { main.removeCallbacks(tidy); tidy(); }
        for (int b = 2; b <= 32; b <<= 2) if ((buttons & b) != 0) mouse(lastX, lastY, 0x8001 | b << 1, 0);
        if (clicked && viewer() != null) input(MOUSE, lastX, lastY, 0x8005, 0);
    }

    static final int END_MS = 600;
    /** Ends the session that this window shows, a moment after everything has been let go. */
    static void end(int window) {
        release();
        main.postDelayed(() -> { if (windows.containsKey(window)) { release(); input(POST, window, 0x10, 0, 0); } }, END_MS);
    }

    /** For characters without a key of their own. */
    static void letter(char c) { input(KEY, 0, c, 4, 0); input(KEY, 0, c, 6, 0); }
}
