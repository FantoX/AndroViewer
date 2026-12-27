package org.androviewer.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

/**
 * The screen at rest: those fields of UltraViewer's wide window that a phone needs, one group under the other, each in a frame.
 * The fields stay UltraViewer's own. This class only says where they go, draws the frames and leads touches back.
 */
final class Board extends View {
    /** UltraViewer's window always has this size. If it ever has another, the whole window is shown instead. */
    static final int WIDTH = 703, HEIGHT = 516;
    // Places in that window: left, top, right, bottom, and where the left goes. The button is shown without its arrow, whose rare
    // choices are in the full window, so its right edge moves to where the arrow began.
    private static final int[][] CONTROL = {{386, 226, 682, 291, 386}, {386, 291, 628, 336, 386}, {643, 291, 644, 336, 628}}, PHONE = {{61, 226, 343, 290, 61}}, STATUS = {{62, 487, 372, 512, 62}};
    private static final int CONTROL_LEFT = 386, PHONE_LEFT = 58, SPAN = 296;
    /** What can be tapped there. A finger that lands beside one of them, or on its name, means it as well. */
    private static final int[][] TARGETS = {{486, 233, 672, 249}, {486, 265, 672, 281}, {462, 304, 626, 330}, {158, 233, 336, 249}, {158, 265, 336, 281}};
    static final int PARTNER = 0, PASSWORD = 1, CONNECT = 2;

    private final TextPaint paint = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
    private final float dp;
    private final List<float[]> found = new ArrayList<>();
    private final List<RectF> frames = new ArrayList<>(), covered = new ArrayList<>();
    private String[] titles = {};
    private Display.Window own;
    private float scale, left;
    /** For Display.pieces. */
    float[] pieces = {};
    /** How much room all of it needs, in pixels. */
    int needed;
    /** Which of the targets was touched last, or -1. */
    int target = -1;

    Board(Context c) { super(c); dp = getResources().getDisplayMetrics().density; paint.setTypeface(Ui.mono(c)); paint.setTextSize(Ui.sp(c, 14)); }

    /** Works out where everything goes on a view of this width. */
    void place(Display.Window client, int width) {
        own = client;
        scale = Math.min((width - 60 * dp) / SPAN, 1.7f * dp);
        left = (width - SPAN * scale) / 2;
        found.clear(); frames.clear(); covered.clear();
        titles = new String[] {getContext().getString(R.string.part_control), getContext().getString(R.string.part_phone)};
        float control = 34 * dp, y = group(CONTROL, CONTROL_LEFT, control), phone = y + 34 * dp;
        y = group(PHONE, PHONE_LEFT, phone) + 18 * dp;
        piece(STATUS[0], STATUS[0][0], STATUS[0][1], left - 14 * dp, y);
        y += (STATUS[0][3] - STATUS[0][1]) * scale + 12 * dp;
        // Lists and menus that UltraViewer opens lie over the rest, in the same place as in its window.
        for (Display.Window w : Display.windows.values()) {
            if (!w.pops() || found.size() > 7 || w.right <= own.left || w.left >= own.right || w.bottom <= own.top || w.top >= own.bottom) continue;
            boolean right = w.left - own.left > 350;
            int l = w.left - own.left, t = w.top - own.top;
            float x = left + (l - (right ? CONTROL_LEFT : PHONE_LEFT)) * scale, top = (right ? control : phone) + 22 * dp + (t - 226) * scale;
            x = Math.max(4 * dp, Math.min(width - w.width() * scale - 4 * dp, x));
            piece(new int[] {l, t, l + w.width(), t + w.height(), l}, l, t, x, top);
            covered.add(new RectF(x, top, x + w.width() * scale, top + w.height() * scale));
            y = Math.max(y, top + w.height() * scale + 8 * dp);
        }
        needed = Math.round(y);
        float[] now = new float[found.size() * 7];
        for (int i = 0; i < now.length; i++) now[i] = found.get(i / 7)[i % 7];
        pieces = now;
        invalidate();
    }

    private float group(int[][] fields, int from, float top) {
        float y = top + 22 * dp;
        for (int[] f : fields) piece(f, from, fields[0][1], left, y);
        y += (fields[fields.length - 1][3] - fields[0][1]) * scale + 14 * dp;
        frames.add(new RectF(left - 14 * dp, top, left + SPAN * scale + 14 * dp, y));
        return y;
    }
    private void piece(int[] f, int fromX, int fromY, float x, float y) {
        found.add(new float[] {own.left + f[0], own.top + f[1], f[2] - f[0], f[3] - f[1], x + (f[4] - fromX) * scale, y + (f[1] - fromY) * scale, scale});
    }

    /** Frames one window instead: the first of these pieces. The others are menus over it. */
    void outline(float[] p, String title) {
        frames.clear(); covered.clear(); titles = new String[] {title};
        for (int i = 0; i < p.length; i += 7) {
            RectF r = new RectF(p[i + 4], p[i + 5], p[i + 4] + p[i + 2] * p[i + 6], p[i + 5] + p[i + 3] * p[i + 6]);
            if (i > 0) covered.add(r); else { r.inset(-6 * dp, -6 * dp); r.top -= 8 * dp; frames.add(r); }
        }
        invalidate();
    }

    /** Leads a touch to the piece under it. */
    void aim(Viewport port, float x, float y) {
        target = -1;
        for (int i = pieces.length - 7; i >= 0; i -= 7) {
            float l = pieces[i], t = pieces[i + 1], w = pieces[i + 2], h = pieces[i + 3], vx = pieces[i + 4], vy = pieces[i + 5];
            if (w < 2 || x < vx || y < vy || x >= vx + w * scale || y >= vy + h * scale) continue;
            float rx = l + (x - vx) / scale, ry = t + (y - vy) / scale, sx = rx, sy = ry, near = 14;
            if (i / 7 < CONTROL.length + PHONE.length) for (int n = 0; n < TARGETS.length; n++) {
                int[] a = TARGETS[n];
                float cx = Math.max(own.left + a[0], Math.min(own.left + a[2], rx)), cy = Math.max(own.top + a[1], Math.min(own.top + a[3], ry)), off = Math.abs(cy - ry);
                if (cx >= l && cx < l + w && cy >= t && cy < t + h && off < near) { near = off; sx = cx; sy = cy; target = n; }
            }
            port.pin(l, t, w, h, x - (sx - l) * scale, y - (sy - t) * scale, scale);
            return;
        }
        port.pin(0, 0, 0, 0, 0, 0, 1);      // beside all of them
    }
    /** Touches the middle of a target without a finger. */
    void aim(Viewport port, int n) {
        int[] a = TARGETS[target = n];
        port.pin(own.left + a[0], own.top + a[1], a[2] - a[0], a[3] - a[1], 0, 0, 1);
    }

    @Override protected void onDraw(Canvas c) {
        for (RectF r : covered) c.clipOutRect(r);
        for (int i = 0; i < frames.size(); i++) {
            RectF r = frames.get(i);
            String name = TextUtils.ellipsize(titles[i], paint, r.width() - 40 * dp, TextUtils.TruncateAt.END).toString();
            float x = r.left + 14 * dp, gap = name.isEmpty() ? 0 : 7 * dp, wide = paint.measureText(name);
            paint.setColor(getContext().getColor(R.color.line)); paint.setStrokeWidth(dp);
            c.drawLine(r.left, r.top, x - gap, r.top, paint); c.drawLine(x + wide + gap, r.top, r.right, r.top, paint);
            c.drawLine(r.left, r.top, r.left, r.bottom, paint); c.drawLine(r.right, r.top, r.right, r.bottom, paint); c.drawLine(r.left, r.bottom, r.right, r.bottom, paint);
            paint.setColor(getContext().getColor(R.color.glow));
            c.drawText(name, x, r.top - (paint.ascent() + paint.descent()) / 2, paint);
        }
    }
}
