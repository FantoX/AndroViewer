package org.androviewer.app;

import android.content.Context;
import android.graphics.Canvas;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** A small terminal window. It carries everything the app says while UltraViewer is not on show. */
final class Shell extends LinearLayout {
    private final TextView name, time;
    final LinearLayout body;

    Shell(Context c) {
        super(c);
        setOrientation(VERTICAL);
        setBackground(c.getDrawable(R.drawable.sheet));
        int edge = Ui.dp(c, 1);
        setPadding(edge, edge, edge, edge);

        LinearLayout bar = new LinearLayout(c);
        bar.setGravity(Gravity.CENTER_VERTICAL); bar.setPadding(Ui.dp(c, 14), 0, Ui.dp(c, 14), 0);
        bar.setBackgroundColor(c.getColor(R.color.line) & 0x66FFFFFF);
        name = Ui.text(c, "", 12, R.color.text);
        time = Ui.text(c, "", 12, R.color.quiet);
        bar.addView(name, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1)); bar.addView(time);
        addView(bar, new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(c, 32)));

        body = Ui.column(c);
        body.setPadding(Ui.dp(c, 16), Ui.dp(c, 16), Ui.dp(c, 16), Ui.dp(c, 18));
        addView(body, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    /** On a large screen it stays a small window. */
    @Override protected void onMeasure(int w, int h) { super.onMeasure(MeasureSpec.makeMeasureSpec(Math.min(MeasureSpec.getSize(w), Ui.dp(getContext(), 480)), MeasureSpec.EXACTLY), h); }

    void name(int what) { name.setText(getContext().getString(R.string.shell_name, getContext().getText(what))); time.setText(""); }
    void time(long ms) { String s = String.format(java.util.Locale.ROOT, "%02d:%02d", ms / 60000, ms / 1000 % 60); if (!s.contentEquals(time.getText())) time.setText(s); }

    /** The block with which a terminal waits for its user. */
    static final class Cursor extends View {
        private static final int BLINK_MS = 530;
        Cursor(Context c) { super(c); setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO); }
        static boolean on() { return android.os.SystemClock.uptimeMillis() / BLINK_MS % 2 == 0; }
        @Override protected void onDraw(Canvas c) {
            if (on()) c.drawColor(getContext().getColor(R.color.glow));
            if (isShown()) postInvalidateDelayed(BLINK_MS);
        }
        @Override public void onVisibilityAggregated(boolean visible) { super.onVisibilityAggregated(visible); if (visible) invalidate(); }
    }
}
