package org.androviewer.app;

/** Where the Windows desktop sits inside the phone view: view = offset + desktop * scale. */
final class Viewport {
    private float left, top, width = 1, height = 1;     // the part of the desktop worth showing
    private int sw = 1, sh = 1, vw = 1, vh = 1, baseH = 1;
    private boolean pinned;
    private float above, below;     // hidden behind the key bar at the upper and at the lower edge of the view
    /** The room to leave at the sides when a part is made to fit, and the largest scale for that. */
    float margin, most = 100;
    float scale = 1, x, y;

    /** The size of the whole desktop. */
    void setScreen(int w, int h) { sw = Math.max(1, w); sh = Math.max(1, h); }

    /** The part to fill the view with. Keeps the zoom if only its position changed. */
    void setPart(float l, float t, float w, float h) {
        if (!pinned && l == left && t == top && w == width && h == height) return;
        boolean sized = pinned || w != width || h != height;
        pinned = false;
        x += (left - l) * scale; y += (top - t) * scale;
        left = l; top = t; width = Math.max(1, w); height = Math.max(1, h);
        if (sized) fit(); else clamp();
    }

    /** The keyboard shrinks the height only. Zoom is kept then, so text does not become tiny while typing. The same size again, as Android reports it for the surface, moves nothing. */
    void setView(int w, int h) {
        if (w < 1 || h < 1 || w == vw && h == vh) return;
        boolean turned = w != vw, wasFit = scale <= fitScale() * 1.001f;
        baseH = turned ? h : Math.max(baseH, h);
        vw = w; vh = h;
        if (pinned) return;
        if (turned || wasFit) fit(); else clamp();
    }

    /** True while the phone's keyboard takes room. */
    boolean low() { return vh < baseH; }

    /** What is behind the key bar can be moved out from under it. False if nothing changed. */
    boolean cover(float top, float bottom) {
        if (top == above && bottom == below) return false;
        above = top; below = bottom;
        if (!pinned) clamp();
        return true;
    }

    /** The nearest place in the part on show. Nothing beside it can be pointed at. */
    float nearX(float rx) { return Math.max(Math.max(0, left), Math.min(Math.min(sw, left + width) - 1, rx)); }
    float nearY(float ry) { return Math.max(Math.max(0, top), Math.min(Math.min(sh, top + height) - 1, ry)); }
    float middleX() { return left + width / 2; }
    float middleY() { return top + height / 2; }
    float fitScale() { return Math.min(most, Math.min((vw - 2 * margin) / width, (baseH - 2 * margin) / height)); }
    void fit() { scale = fitScale(); x = -left * scale; y = -top * scale; clamp(); }

    /** Ties a piece of the desktop to a place in the view, given for its upper left corner. Nothing moves it from there. */
    void pin(float l, float t, float w, float h, float vx, float vy, float s) { left = l; top = t; width = w; height = h; x = vx - l * s; y = vy - t * s; scale = s; pinned = true; }

    /** The part as Display.pieces wants it, or another piece of the desktop under the same transform. */
    float[] piece() { return piece(left, top, width, height); }
    float[] piece(float l, float t, float w, float h) { return new float[] {l, t, w, h, x + l * scale, y + t * scale, scale}; }

    void zoom(float by, float fx, float fy) {
        if (pinned) return;
        float s = Math.max(fitScale(), Math.min(Math.max(4, fitScale() * 4), scale * by)), k = s / scale;
        x = fx - (fx - x) * k; y = fy - (fy - y) * k; scale = s;
        clamp();
    }

    void pan(float dx, float dy) { if (pinned) return; x += dx; y += dy; clamp(); }

    private void clamp() {
        x = clamp(x + left * scale, width * scale, 0, vw) - left * scale;
        y = clamp(y + top * scale, height * scale, above, vh - below) - top * scale;
    }
    /** Centres what fits between a and b. Anything larger can move, but leaves no gap there. */
    private static float clamp(float o, float size, float a, float b) { return size <= b - a ? (a + b - size) / 2 : Math.min(a, Math.max(b - size, o)); }

    float remoteX(float viewX) { return (viewX - x) / scale; }
    float remoteY(float viewY) { return (viewY - y) / scale; }
    boolean contains(float viewX, float viewY) {
        float rx = remoteX(viewX), ry = remoteY(viewY);
        return rx >= Math.max(0, left) && ry >= Math.max(0, top) && rx < Math.min(sw, left + width) && ry < Math.min(sh, top + height);
    }

    /** Pans just enough to keep a desktop point on show. */
    void reveal(float rx, float ry, float margin) {
        float mx = Math.min(margin, vw / 3f) / scale, my = Math.min(margin, (vh - above - below) / 3) / scale;
        reveal(rx - mx, ry - my, rx + mx, ry + my);
    }

    /** The same for a piece of the desktop. If it is too large, its upper left corner counts. */
    void reveal(float l, float t, float r, float b) {
        pan(Math.min(0, vw - x - r * scale), Math.min(0, vh - below - y - b * scale));
        pan(Math.max(0, -x - l * scale), Math.max(0, above - y - t * scale));
    }
}
