package org.androviewer.app;

import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * The start, the way a terminal prints it: a line for each step, and under it a bar that fills while the step runs. The steps
 * are real, and each ends when it is really over. If nobody knows how far one is, its bar goes by how long it took last time.
 */
final class Boot extends TextView {
    private static final int FRAME_MS = 70, LETTER_MS = 12, KEY_MS = 45, INTRO_MS = 750, END_MS = 650;

    private static final class Step {
        final int label; final String text; final long since;
        int percent; boolean done;
        Step(int label, String text, int percent) { this.label = label; this.text = text; this.percent = percent; since = SystemClock.uptimeMillis(); }
    }

    private final List<Step> steps = new ArrayList<>();
    private final SharedPreferences times;
    private final Shell shell;
    private final Engine engine;
    private final Runnable frame = this::frame;
    private final int text, quiet, glow, line;
    private String command = "", facts = "", result = "";
    private long began, ended;
    private Runnable then;

    Boot(Context c, Shell shell) {
        super(c);
        this.shell = shell;
        engine = Engine.get(c);
        times = c.getSharedPreferences("steps", Context.MODE_PRIVATE);
        text = c.getColor(R.color.text); quiet = c.getColor(R.color.quiet); glow = c.getColor(R.color.glow); line = c.getColor(R.color.line);
        setTypeface(Ui.mono(c)); setTextSize(12.5f); setTextColor(text); setLineSpacing(0, 1.25f); setMinLines(12);
        setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
    }

    void begin(int what) {
        command = getContext().getString(what);
        ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
        getContext().getSystemService(ActivityManager.class).getMemoryInfo(m);
        facts = getContext().getString(R.string.boot_facts, Build.SUPPORTED_ABIS[0], Runtime.getRuntime().availableProcessors(), Math.round(m.totalMem / 1e9), Build.VERSION.RELEASE);
        steps.clear();
        began = SystemClock.uptimeMillis(); ended = 0; then = null;
        frame();
    }

    /** What is being done now. Percent is -1 if nobody knows. */
    private void step(int label, int percent) {
        if (label == 0) return;
        Step now = steps.isEmpty() ? null : steps.get(steps.size() - 1);
        if (now == null || now.label != label) {
            finish(now);
            steps.add(now = new Step(label, getContext().getString(label), percent));
            setContentDescription(now.text);
        }
        now.percent = percent;
    }

    private void finish(Step s) {
        if (s == null || s.done) return;
        s.done = true;
        String name = getResources().getResourceEntryName(s.label);
        long took = SystemClock.uptimeMillis() - s.since, before = times.getLong(name, took);
        times.edit().putLong(name, (took + before) / 2).apply();
    }

    /** UltraViewer is up. Says how it went, and goes on a moment later. */
    void end(int how, Runnable next) {
        if (ended != 0) return;
        result = getContext().getString(how);
        if (!steps.isEmpty()) finish(steps.get(steps.size() - 1));
        ended = SystemClock.uptimeMillis(); then = next;
    }

    private float part(Step s, long now) {
        if (s.done) return 1;
        if (s.percent >= 0) return s.percent / 100f;
        float usual = times.getLong(getResources().getResourceEntryName(s.label), engine.state() == Engine.State.SETTING_UP ? 90000 : 12000), t = (now - s.since) / Math.max(1000, usual);
        return t < 1 ? 0.9f * t : 0.9f + 0.09f * (1 - 1 / t);       // never full before it is true
    }

    private void frame() {
        removeCallbacks(frame);
        if (began == 0 || !isAttachedToWindow()) return;
        long now = SystemClock.uptimeMillis(), run = now - began;
        if (ended == 0) step(engine.step(), engine.percent());
        SpannableStringBuilder s = new SpannableStringBuilder();
        add(s, getContext().getText(R.string.prompt) + " ", quiet);
        add(s, typed(command, run, KEY_MS), glow);
        if (run > INTRO_MS - 200) add(s, "\n" + facts + "\n", quiet);
        if (run > INTRO_MS) for (Step x : steps) {
            long since = now - Math.max(x.since, began + INTRO_MS);
            add(s, "\n" + typed(x.text, since, LETTER_MS), text);
            if (since > x.text.length() * LETTER_MS) bar(s, part(x, now));
        }
        if (ended != 0) add(s, "\n\n" + typed(result, now - ended, LETTER_MS) + " ", glow); else add(s, run > INTRO_MS ? "\n" : "", glow);
        if (Shell.Cursor.on()) add(s, "\u2588", glow);
        setText(s);
        shell.time(run);
        if (ended != 0 && now - ended > END_MS) { Runnable next = then; then = null; if (next != null) next.run(); return; }
        postDelayed(frame, FRAME_MS);
    }
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); frame(); }

    private void bar(SpannableStringBuilder s, float part) {
        int room = getWidth() - getPaddingLeft() - getPaddingRight(), cells = Math.max(10, (int) (room / getPaint().measureText("M")) - 7), full = Math.round(cells * part);
        add(s, "\n[", quiet); add(s, repeat('\u2588', full), glow); add(s, repeat('\u2591', cells - full), line); add(s, "]" + String.format(java.util.Locale.ROOT, "%4d%%", (int) (part * 100)), quiet);
    }
    private static String repeat(char c, int n) { char[] a = new char[Math.max(0, n)]; java.util.Arrays.fill(a, c); return new String(a); }
    private static String typed(String s, long ms, int each) { return s.substring(0, (int) Math.max(0, Math.min(s.length(), ms / each))); }
    private static void add(SpannableStringBuilder s, String what, int color) { int at = s.length(); s.append(what); if (!what.isEmpty()) s.setSpan(new ForegroundColorSpan(color), at, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); }
}
