package org.androviewer.app;

/** Turns finger movement into mouse actions. Times are passed in, so it can be tested without a phone. */
final class Gestures {
    interface Out {
        void move(int x, int y);
        void button(int button, boolean down);
        void wheel(int dx, int dy);
        void held();
        void viewChanged();
    }

    static final int DOWN = 0, MORE = 1, MOVE = 2, FEWER = 3, UP = 4, CANCEL = 5;
    static final int LEFT = 0, RIGHT = 1, MIDDLE = 2;
    static final int HOLD_MS = 450, TAP_MS = 300, NOTCH = 120, STEP = 30;
    private enum S { IDLE, ONE, HELD, GLIDE, DRAG, PAN, TWO, THREE, SCROLL, ZOOM, DONE }

    private final Viewport view; private final Out out; private final float dp;
    private S state = S.IDLE;
    /** True: a finger moves the pointer from wherever it is, and a tap clicks there. False: a tap clicks what it touches. */
    boolean mouse;
    /** True: one finger moves the view instead of dragging with the mouse. */
    boolean pans;
    float px, py;
    private float x0, y0, lx, ly, gap0, gap, scrollX, scrollY, tapX, tapY, tapPx, tapPy;
    private long t0, lt, tapAt = -10000;
    private boolean vertical;

    Gestures(Viewport view, float density, Out out) { this.view = view; this.dp = density; this.out = out; }

    /** When tick() should next be called, or 0. */
    long deadline() { return state == S.ONE ? t0 + HOLD_MS : 0; }
    void tick(long t) { if (state == S.ONE && t >= t0 + HOLD_MS) { state = S.HELD; out.held(); } }

    private void point(float rx, float ry) {
        px = view.nearX(rx); py = view.nearY(ry);
        out.move((int) px, (int) py);
    }
    private void pointAt(float vx, float vy) { point(view.remoteX(vx), view.remoteY(vy)); }
    private void click(int b) { out.button(b, true); out.button(b, false); }
    /** Clicks where the pointer is, or for direct touch where the fingers came down. */
    private void click(int b, float vx, float vy) {
        if (!mouse) { if (!view.contains(vx, vy)) return; pointAt(vx, vy); }
        click(b);
    }

    /** Slow fingers move the pointer precisely, quick ones carry it across the screen. */
    private void glide(float x, float y, long t) {
        float dx = x - lx, dy = y - ly, speed = (float) Math.hypot(dx, dy) / dp / Math.max(1, t - lt);
        float gain = Math.max(0.8f, Math.min(3f, 0.7f + speed)) / view.scale;
        point(px + dx * gain, py + dy * gain);
        view.reveal(px, py, 48 * dp);
        out.viewChanged();
    }

    /** x1/y1 are the second finger and only matter when two are down. */
    void touch(int action, int fingers, float x, float y, float x1, float y1, long t) {
        tick(t);
        float slop = 8 * dp;
        switch (action) {
            case DOWN:
                state = S.ONE; x0 = lx = x; y0 = ly = y; t0 = lt = t;
                break;
            case MORE:
                if (state == S.DRAG) { out.button(LEFT, false); state = S.DONE; }
                else if (fingers == 2 && state != S.DONE) state = S.TWO;
                else if (fingers == 3 && state == S.TWO) state = S.THREE;
                else state = S.DONE;
                if (fingers == 2) t0 = t;
                x0 = lx = (x + x1) / 2; y0 = ly = (y + y1) / 2; gap0 = gap = (float) Math.hypot(x - x1, y - y1);
                break;
            case MOVE:
                if (state == S.TWO || state == S.THREE || state == S.SCROLL || state == S.ZOOM) {
                    if (fingers >= 2) several((x + x1) / 2, (y + y1) / 2, (float) Math.hypot(x - x1, y - y1), slop);
                    break;
                }
                if ((state == S.ONE || state == S.HELD) && Math.hypot(x - x0, y - y0) > slop) {
                    boolean again = t0 - tapAt < TAP_MS;
                    if (pans && state == S.ONE) state = S.PAN;
                    else if (!mouse) {
                        if (!view.contains(x0, y0)) { state = S.DONE; break; }
                        pointAt(x0, y0); out.button(LEFT, true); state = S.DRAG;
                    } else if (state == S.HELD || again) { out.button(LEFT, true); state = S.DRAG; }
                    else state = S.GLIDE;
                }
                if (state == S.PAN) { view.pan(x - lx, y - ly); lx = x; ly = y; out.viewChanged(); }
                if (state == S.GLIDE || state == S.DRAG) {
                    if (mouse) glide(x, y, t); else pointAt(x, y);
                    lx = x; ly = y; lt = t;
                }
                break;
            case FEWER:
                if ((state == S.TWO || state == S.THREE) && t - t0 < TAP_MS) click(state == S.TWO ? RIGHT : MIDDLE, x0, y0);
                if (state == S.DRAG) out.button(LEFT, false);
                state = S.DONE;
                break;
            case UP:
                if (state == S.DRAG) out.button(LEFT, false);
                else if (state == S.HELD) click(RIGHT, x0, y0);
                else if (state == S.ONE) tap(t);
                state = S.IDLE;
                break;
            default:
                if (state == S.DRAG) out.button(LEFT, false);
                state = S.IDLE;
        }
    }

    private void tap(long t) {
        if (!mouse) {
            if (!view.contains(x0, y0)) return;
            // Windows only counts a double-click when both land on the same spot.
            if (t0 - tapAt < TAP_MS + 100 && Math.hypot(x0 - tapX, y0 - tapY) < 28 * dp) point(tapPx, tapPy); else pointAt(x0, y0);
        }
        click(LEFT);
        tapAt = t; tapX = x0; tapY = y0; tapPx = px; tapPy = py;
    }

    /** Two fingers pinch or scroll, three only scroll. */
    private void several(float cx, float cy, float g, float slop) {
        if (state == S.TWO || state == S.THREE) {
            float travel = (float) Math.hypot(cx - x0, cy - y0);
            if (state == S.TWO && Math.abs(g - gap0) > slop * 1.5f && Math.abs(g - gap0) > travel) state = S.ZOOM;
            else if (travel > slop) {
                state = S.SCROLL; vertical = Math.abs(cy - y0) >= Math.abs(cx - x0); scrollX = scrollY = 0;
                if (!mouse && view.contains(x0, y0)) pointAt(x0, y0); // the wheel acts on whatever is under the pointer
            } else return;
        }
        if (state == S.ZOOM) {
            view.pan(cx - lx, cy - ly);
            if (gap > 0) view.zoom(g / gap, cx, cy);
            out.viewChanged();
        } else {
            float k = NOTCH / (36 * dp);
            if (vertical) scrollY += (cy - ly) * k; else scrollX -= (cx - lx) * k;
            int sx = (int) (scrollX / STEP) * STEP, sy = (int) (scrollY / STEP) * STEP;
            if (sx != 0 || sy != 0) { scrollX -= sx; scrollY -= sy; out.wheel(sx, sy); }
        }
        lx = cx; ly = cy; gap = g;
    }
}
