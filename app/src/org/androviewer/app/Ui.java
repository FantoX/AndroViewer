package org.androviewer.app;

import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.icu.text.ListFormatter;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** The few building blocks every screen shares. */
final class Ui {
    private static Typeface mono;

    private Ui() { }
    static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }
    static float sp(Context c, float v) { return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, c.getResources().getDisplayMetrics()); }

    /** The app brings its typeface along. People can give their phone any other, and in most of them a terminal falls apart. */
    static Typeface mono(Context c) { if (mono == null) mono = c.getResources().getFont(R.font.mono); return mono; }
    static Typeface bold(Context c) { return Typeface.create(mono(c), Typeface.BOLD); }

    static TextView text(Context c, CharSequence s, float sp, int color) {
        TextView t = new TextView(c);
        t.setText(s); t.setTextSize(sp); t.setTextColor(c.getColor(color)); t.setTypeface(mono(c)); t.setLineSpacing(0, 1.2f);
        return t;
    }

    static TextView heading(Context c, CharSequence s, float sp, int color) {
        TextView t = text(c, s, sp, color);
        t.setTypeface(bold(c)); if (android.os.Build.VERSION.SDK_INT >= 28) t.setAccessibilityHeading(true);
        return t;
    }

    private static GradientDrawable shape(Context c, int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(c.getColor(color)); g.setCornerRadius(dp(c, 3));
        return g;
    }
    static RippleDrawable fill(Context c, int color) { return new RippleDrawable(ColorStateList.valueOf(0x50FFFFFF), shape(c, color), shape(c, R.color.text)); }

    /** The main action of a screen is filled. Any other has an outline. */
    static TextView button(Context c, int label, int color, View.OnClickListener l) { return button(c, c.getText(label), color, l); }
    static TextView button(Context c, CharSequence label, int color, View.OnClickListener l) {
        boolean main = color == R.color.glow;
        TextView t = text(c, label, 14, main ? R.color.black : color);
        if (main) t.setTypeface(bold(c));
        t.setGravity(Gravity.CENTER); t.setMinHeight(dp(c, 48)); t.setPadding(dp(c, 12), dp(c, 6), dp(c, 12), dp(c, 6));
        RippleDrawable r = fill(c, main ? R.color.glow : R.color.black);
        if (!main) ((GradientDrawable) r.getDrawable(0)).setStroke(dp(c, 1), c.getColor(color == R.color.alert ? R.color.alert : R.color.line));
        t.setBackground(r);
        t.setFocusable(true); t.setOnClickListener(l);
        t.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View v, AccessibilityNodeInfo i) { super.onInitializeAccessibilityNodeInfo(v, i); i.setClassName("android.widget.Button"); }
        });
        return t;
    }

    static LinearLayout column(Context c) { LinearLayout l = new LinearLayout(c); l.setOrientation(LinearLayout.VERTICAL); return l; }

    static LinearLayout.LayoutParams wide(Context c, float top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(c, top);
        return p;
    }

    /** Shows a message in the app's typeface. */
    static void show(AlertDialog.Builder b) { dress(b.show().getWindow().getDecorView(), b.getContext()); }
    private static void dress(View v, Context c) {
        if (v instanceof TextView) { TextView t = (TextView) v; t.setAllCaps(false); t.setTypeface(mono(c), t.getTypeface() == null ? 0 : t.getTypeface().getStyle()); }
        else if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) dress(((ViewGroup) v).getChildAt(i), c);
    }

    /** A list of choices that opens under a button, or beside it. */
    static final class Choices {
        private final Context c;
        private final LinearLayout list;
        private final PopupWindow window;

        Choices(Context c) {
            this.c = c;
            list = column(c);
            list.setMinimumWidth(dp(c, 216)); list.setPadding(0, dp(c, 6), 0, dp(c, 6));
            ScrollView s = new ScrollView(c);
            s.addView(list);
            window = new PopupWindow(s, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true);
            window.setBackgroundDrawable(c.getDrawable(R.drawable.sheet));
        }
        void add(int label, Runnable what) { add(c.getText(label), what); }
        void add(CharSequence label, Runnable what) {
            TextView t = text(c, label, 14, R.color.text);
            t.setGravity(Gravity.CENTER_VERTICAL); t.setMinHeight(dp(c, 48)); t.setPadding(dp(c, 18), dp(c, 4), dp(c, 18), dp(c, 4));
            t.setBackground(fill(c, android.R.color.transparent)); t.setFocusable(true);
            t.setOnClickListener(v -> { window.dismiss(); what.run(); });
            list.addView(t, wide(c, 0));
        }
        void under(View at) { window.showAsDropDown(at, -dp(c, 12), 0, Gravity.END); }
        void beside(View at) {
            int[] place = new int[2];
            at.getLocationInWindow(place);
            window.showAtLocation(at, Gravity.RIGHT | Gravity.CENTER_VERTICAL, at.getRootView().getWidth() - place[0] + dp(c, 8), 0);
        }
    }

    // ---- People connected to this phone ----

    static String names(List<Display.Person> people) {
        List<String> l = new ArrayList<>();
        for (Display.Person p : people) l.add(p.name);
        return ListFormatter.getInstance().format(l);
    }

    /** "NAME wants to see this phone" */
    static CharSequence question(Context c) {
        List<Display.Person> who = Share.get(c).strangers();
        if (Share.get(c).lost()) return c.getText(Share.get(c).rival() ? R.string.cut_title : R.string.lost_title);
        return who.isEmpty() ? c.getText(R.string.ask_title) : c.getResources().getQuantityString(R.plurals.ask_names, who.size(), names(who));
    }

    /** Lists everybody, each with a button that ends the connection. */
    static void people(Context c, LinearLayout to) {
        Share share = Share.get(c);
        List<Display.Person> all = share.people();
        boolean more = all.isEmpty();       // somebody is left whom a button for everybody would disconnect
        for (Display.Person p : all) {
            LinearLayout row = new LinearLayout(c);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView name = text(c, p.name, 14, R.color.text);
            name.setMaxLines(2);
            row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            boolean goes = share.leaving(p);
            more |= !goes;
            TextView end = button(c, goes ? R.string.disconnecting : R.string.disconnect, goes ? R.color.quiet : R.color.alert, v -> share.disconnect(p));
            end.setEnabled(!goes);
            LinearLayout.LayoutParams side = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            side.leftMargin = dp(c, 12);
            row.addView(end, side);
            to.addView(row, wide(c, 12));
        }
        if (all.size() == 1 || !more) return;
        to.addView(button(c, all.isEmpty() ? R.string.disconnect : R.string.disconnect_all, R.color.alert, v -> share.disconnect(null)), wide(c, 12));
    }
}
