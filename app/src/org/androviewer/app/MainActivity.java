package org.androviewer.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * The app's screen. At rest it shows those fields of UltraViewer's own window that a phone needs, and nothing else.
 * While another computer is on show it fills the phone and gets controls at the side.
 * What comes before, and whatever the app has to ask, appears in a small terminal window.
 */
public final class MainActivity extends Activity implements ScreenView.Typing, Display.Caret {
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT, FULL = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int CAPTURE = 1, NOTIFY = 2;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable update = this::update, askCaret = () -> Display.send(Display.ASK_CARET, 0, 0, 0, 0, 0, 0);
    /** The app is on the screen. */
    static boolean open;
    private Engine engine;
    private Share share;

    private FrameLayout stage, cover;
    private LinearLayout body, header, panel, rail, middle;
    private ScrollView panelScroll, railScroll;
    private KeyBar keys;
    private TextView keysTool, mode;
    private View ring;
    private Rain rain;
    private Board board;
    private Shell shell;
    private Boot log;       // while UltraViewer starts
    private ScreenView screen;

    private boolean session, imeUp, full, leaves;       // full: all of UltraViewer's window, not only the fields a phone needs. leaves: once the screen is shared
    private boolean keysOn;     // the key bar is on show. Every session begins without it
    private int viewer, shown, framed;      // shown: the session that has its pointer. framed: which window the view was last set up for, and its size
    private int sessionHeight;      // of the Windows desktop while another computer is on show
    private String covered = "", listed = "";
    private static final int RAISE_MS = 2500;
    private boolean hidden;     // UltraViewer runs, but none of its windows is on show, and nobody has looked at this phone yet
    private int waited;
    /** Whom somebody here wants to let control this phone, while they turn on the service for it in Android's settings. */
    private static String wanted;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        engine = Engine.get(this);
        share = Share.get(this);
        build();
        engine.watch(update);
        share.changed = update;
        Display.caret = this;
        update();
        engine.start();
        asked(getIntent());
    }

    @Override protected void onStart() { super.onStart(); open = true; KeepAlive.refresh(); }
    @Override protected void onStop() { super.onStop(); open = false; keys.unlatch(); if (session) Display.release(); KeepAlive.refresh(); }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); update(); asked(i); }
    @Override protected void onResume() {
        super.onResume();
        listed = "";
        update();
        String who = wanted;
        wanted = null;
        if (who != null && Control.running() != null && share.state() == Share.State.ASKING && who.equals(people())) capture();
    }
    @Override protected void onDestroy() {
        super.onDestroy();
        engine.unwatch(update);
        if (share.changed == update) share.changed = null;
        if (Display.caret == this) Display.caret = null;
        main.removeCallbacks(raise);
    }

    // ---- Layout ----

    private void build() {
        board = new Board(this);
        screen = new ScreenView(this, board, this);
        screen.setContentDescription(getString(R.string.screen));
        rain = new Rain(this, 0.22f);
        stage = new FrameLayout(this);
        stage.addView(screen); stage.addView(rain); stage.addView(board);
        // Where the fields go depends on the width. That changes when the phone turns, and also while the app is away.
        stage.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> { keys.settle(); if (r - l != or - ol) { framed = 0; main.post(update); if (session) main.post(this::fill); } });
        ring = new View(this);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL); circle.setStroke(dp(3), getColor(R.color.glow));
        ring.setBackground(circle); ring.setAlpha(0);
        stage.addView(ring, new FrameLayout.LayoutParams(dp(48), dp(48)));
        keys = new KeyBar(this, screen);
        stage.addView(keys, new FrameLayout.LayoutParams(FULL, dp(48)));

        header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(16), 0, dp(4), 0);
        header.addView(Ui.text(this, getText(R.string.prompt), 15, R.color.quiet));
        LinearLayout.LayoutParams next = new LinearLayout.LayoutParams(dp(9), dp(18));
        next.leftMargin = dp(9);
        header.addView(new Shell.Cursor(this), next);
        header.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        ImageView more = new ImageView(this);
        more.setContentDescription(getText(R.string.more));
        more.setScaleType(ImageView.ScaleType.CENTER); more.setImageDrawable(icon(R.drawable.ic_more));
        more.setBackground(Ui.fill(this, android.R.color.transparent)); more.setOnClickListener(this::menu);
        header.addView(more, new LinearLayout.LayoutParams(dp(48), dp(48)));

        panel = Ui.column(this);
        panel.setPadding(dp(16), dp(12), dp(16), dp(12));
        panelScroll = new ScrollView(this) {
            @Override protected void onMeasure(int w, int h) { super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(getResources().getDisplayMetrics().heightPixels * 45 / 100, View.MeasureSpec.AT_MOST)); }
        };
        panelScroll.setBackgroundColor(getColor(R.color.panel));
        panelScroll.addView(panel);

        rail = Ui.column(this);
        rail.setGravity(Gravity.CENTER);
        tool(R.string.keyboard, R.drawable.ic_keyboard, v -> keyboard(!imeUp));
        keysTool = tool(R.string.keys, R.drawable.ic_keys, v -> { keysOn = !keysOn; arrange(); });
        mode = tool(R.string.mouse, R.drawable.ic_mouse, v -> {
            boolean on = !screen.gestures.mouse;
            getPreferences(MODE_PRIVATE).edit().putBoolean("touch", !on).apply();
            mode(on);
            Toast.makeText(this, on ? R.string.mouse_on : R.string.touch_on, Toast.LENGTH_SHORT).show();
        });
        scrolls(tool(R.string.scroll_up, R.drawable.ic_up, null), 1);
        scrolls(tool(R.string.scroll_down, R.drawable.ic_down, null), -1);
        tool(R.string.more, R.drawable.ic_more, this::sessionMenu);
        tool(R.string.disconnect, R.drawable.ic_disconnect, v -> leave());
        railScroll = new ScrollView(this) {     // all of it at once if there is room, with Disconnect at the end
            @Override protected void onMeasure(int w, int h) {
                int each = Math.max(dp(48), Math.min(dp(56), View.MeasureSpec.getSize(h) / rail.getChildCount()));
                for (int i = 0; i < rail.getChildCount(); i++) rail.getChildAt(i).getLayoutParams().height = each;
                super.onMeasure(w, h);
            }
        };
        railScroll.setFillViewport(true); railScroll.setVerticalScrollBarEnabled(false); railScroll.addView(rail);

        LinearLayout column = Ui.column(this);
        column.addView(header, new LinearLayout.LayoutParams(FULL, dp(56)));
        column.addView(stage, new LinearLayout.LayoutParams(FULL, 0, 1));
        column.addView(panelScroll, new LinearLayout.LayoutParams(FULL, WRAP));
        body = new LinearLayout(this);
        body.addView(column, new LinearLayout.LayoutParams(0, FULL, 1));
        body.addView(railScroll, new LinearLayout.LayoutParams(dp(80), FULL));

        shell = new Shell(this);
        middle = Ui.column(this);
        middle.setGravity(Gravity.CENTER);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo);
        LinearLayout.LayoutParams above = new LinearLayout.LayoutParams(dp(112), dp(112));
        above.bottomMargin = dp(20);
        middle.addView(logo, above);
        middle.addView(shell, new LinearLayout.LayoutParams(FULL, WRAP));
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true); scroll.addView(middle);
        cover = new FrameLayout(this);
        cover.setBackgroundColor(getColor(R.color.black)); cover.setClickable(true); cover.setVisibility(View.GONE);
        cover.addView(new Rain(this, 0.4f)); cover.addView(scroll);

        FrameLayout all = new FrameLayout(this);
        all.setBackgroundColor(getColor(R.color.black));
        all.addView(body); all.addView(cover);
        setContentView(all);
        insets(all);
        arrange();
    }

    private int dp(float v) { return Ui.dp(this, v); }
    private Drawable icon(int id) { Drawable d = getDrawable(id); d.setTint(getColor(R.color.text)); return d; }

    private TextView tool(int label, int icon, View.OnClickListener l) {
        TextView t = Ui.text(this, getText(label), 11, R.color.text);
        t.setGravity(Gravity.CENTER); t.setSingleLine(); t.setPadding(0, dp(4), 0, dp(3)); t.setCompoundDrawablePadding(dp(1));
        t.setCompoundDrawablesWithIntrinsicBounds(null, icon(icon), null, null);
        t.setBackground(Ui.fill(this, android.R.color.transparent)); t.setFocusable(false); t.setOnClickListener(l);
        rail.addView(t, new LinearLayout.LayoutParams(FULL, dp(56)));
        return t;
    }

    /** Turns the mouse wheel where the pointer is: a bit with every tap, and on and on while the finger stays. */
    private void scrolls(TextView t, int way) {
        Runnable turn = new Runnable() {
            @Override public void run() { if (!t.isPressed()) return; screen.wheel(0, way * 240); main.postDelayed(this, 120); }
        };
        t.setOnClickListener(v -> screen.wheel(0, way * 240));
        t.setOnLongClickListener(v -> { turn.run(); return true; });
    }

    /** Mouse: the fingers move a pointer. Touch: they click what they touch. */
    private void mode(boolean mouse) {
        screen.gestures.mouse = mouse;
        mode.setText(mouse ? R.string.mouse : R.string.touch);
        mode.setCompoundDrawablesWithIntrinsicBounds(null, icon(mouse ? R.drawable.ic_mouse : R.drawable.ic_touch), null, null);
        screen.show();
    }

    /** Puts away what does not belong on show right now. */
    private void arrange() {
        header.setVisibility(session ? View.GONE : View.VISIBLE);
        panelScroll.setVisibility(session || imeUp || panel.getChildCount() == 0 ? View.GONE : View.VISIBLE);
        railScroll.setVisibility(session ? View.VISIBLE : View.GONE);
        keys.show(session && keysOn);
        ColorStateList c = ColorStateList.valueOf(getColor(keysOn ? R.color.glow : R.color.text));
        keysTool.setTextColor(c); keysTool.setCompoundDrawableTintList(c); keysTool.setSelected(keysOn);
    }

    @SuppressWarnings("deprecation")
    private void insets(View all) {
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        else getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        all.setOnApplyWindowInsetsListener((v, in) -> {
            boolean ime;
            int l, t, r, b;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets i = in.getInsets(session ? WindowInsets.Type.displayCutout() : WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                ime = in.isVisible(WindowInsets.Type.ime());
                l = i.left; t = i.top; r = i.right; b = Math.max(i.bottom, in.getInsets(WindowInsets.Type.ime()).bottom);
            } else {
                b = in.getSystemWindowInsetBottom();
                ime = b > dp(100);
                l = in.getSystemWindowInsetLeft(); t = session ? 0 : in.getSystemWindowInsetTop(); r = in.getSystemWindowInsetRight(); b = session && !ime ? 0 : b;
            }
            body.setPadding(l, t, r, b);
            if (Build.VERSION.SDK_INT >= 29) keys.foot(Math.max(0, in.getMandatorySystemGestureInsets().bottom - b));
            middle.setPadding(l + dp(20), t + dp(24), r + dp(20), b + dp(24));
            if (ime != imeUp) { imeUp = ime; arrange(); }
            return in;
        });
    }

    @SuppressWarnings("deprecation")
    private void bars(boolean hide) {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController w = getWindow().getInsetsController();
            if (w == null) return;
            w.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            if (hide) w.hide(WindowInsets.Type.systemBars()); else w.show(WindowInsets.Type.systemBars());
        } else getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            | (hide ? View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION : 0));
    }

    // ---- What to show ----

    private void update() {
        if (isDestroyed()) return;
        Engine.State s = engine.state();
        Display.Window own = Display.client(), other = s == Engine.State.RUNNING ? Display.viewer() : null;
        session(other);
        if (desk() && session) main.post(this::fill);
        cover(s, own, other);
        if (!session) { frame(own); panel(); } else front();
        stepAside(share.state());
        if (s == Engine.State.RUNNING) { Display.reach(); if (log == null && open) permissions(); }
    }

    /** At rest: the message in front, or the fields of the client that a phone needs, or its whole window. */
    private void frame(Display.Window own) {
        if (stage.getWidth() == 0) return;
        Viewport p = screen.port;
        Display.Window d = Display.dialog();
        boolean fields = d == null && !full && own != null && own.visible() && own.width() == Board.WIDTH && own.height() == Board.HEIGHT;
        screen.gestures.pans = true; screen.gestures.mouse = screen.pointer = false;
        screen.fields = fields;
        rain.setVisibility(fields && covered.isEmpty() ? View.VISIBLE : View.GONE);
        if (fields) {
            framed = 0;
            board.place(own, stage.getWidth());
            FrameLayout.LayoutParams below = (FrameLayout.LayoutParams) rain.getLayoutParams();
            if (below.topMargin != board.needed) { below.topMargin = board.needed; rain.setLayoutParams(below); }
        } else {
            Display.Window w = d != null ? d : own != null && own.visible() ? own : null;
            if (w == null) return;
            int now = w.id * 31 + w.width() * 4099 + w.height();
            p.margin = dp(d != null ? 16 : 8); p.most = 1.7f * getResources().getDisplayMetrics().density;
            p.setPart(w.left + w.edge(), w.top + w.bar(), w.width() - 2 * w.edge(), w.height() - w.bar() - w.edge());
            screen.title = w.title;
            if (framed != now) { framed = now; p.fit(); }
        }
        screen.show();
    }

    /** A small window that opens during a session, such as the chat, may be under the keyboard. */
    private void front() {
        Display.Window d = Display.dialog();
        int now = d == null ? 0 : d.id * 31 + d.left * 4099 + d.top;
        if (framed == now) return;
        framed = now;
        if (d != null) { screen.reveal(); screen.show(); }
    }

    /** Under the client's window if it is on show while somebody is connected to this phone: who that is. Otherwise nothing. */
    private void panel() {
        boolean control = Control.running() != null, on = share.state() == Share.State.ON, joined = on || share.state() == Share.State.REFUSED;
        String now = joined ? "" + on + control + people() : "";
        if (now.equals(listed)) return;
        listed = now;
        panel.removeAllViews();
        if (joined) {
            panel.addView(Ui.heading(this, getText(on ? R.string.note_shared : R.string.unshared_title), 15, R.color.glow));
            panel.addView(Ui.text(this, getText(!on ? R.string.unshared_help : control ? R.string.shared_help : R.string.shared_look_only), 13, R.color.quiet), Ui.wide(this, 4));
            connected(panel);
        }
        arrange();
    }

    /** Changes when somebody comes, goes or is being disconnected. */
    private String people() {
        StringBuilder s = new StringBuilder();
        for (Display.Person p : share.people()) s.append(p).append(share.leaving(p));
        return s.toString();
    }

    /** Who is connected to this phone, and what can be done about it. */
    private void connected(LinearLayout to) {
        Ui.people(this, to);
        if (share.busy()) return;
        if (share.state() == Share.State.REFUSED) to.addView(Ui.button(this, Control.running() != null ? R.string.ask_control : R.string.ask_allow, R.color.text, v -> capture()), Ui.wide(this, 12));
        else if (Control.running() == null) to.addView(Ui.button(this, R.string.access_title, R.color.glow, v -> access()), Ui.wide(this, 12));
    }

    private static final String ACCESS = "access";
    /** Opens the app with the way to let others control this phone. */
    static Intent access(Context c) { return new Intent(c, MainActivity.class).setAction(ACCESS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP); }
    private void asked(Intent i) { if (ACCESS.equals(i.getAction()) && Control.running() == null && share.state() == Share.State.ON) access(); }

    /** Only the person holding the phone can turn on the service that taps and types, and only in Android's settings. */
    private void access() {
        String on = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        boolean stuck = on != null && on.contains(getPackageName() + "/");      // some phones do not start it again by themselves
        Ui.show(new AlertDialog.Builder(this).setTitle(R.string.access_title).setMessage(stuck ? R.string.access_again : R.string.access_how)
            .setPositiveButton(R.string.access_open, (d, w) -> { wanted = people(); startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); }).setNegativeButton(R.string.not_now, null));
    }
    /** The service is on now. Goes on where the way to the settings began. */
    static void controls(Context c) {
        if (wanted != null && Share.get(c).state() == Share.State.ASKING) c.startActivity(new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
    }

    @SuppressWarnings("BatteryLife")
    private void reachable() { startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName()))); }

    private boolean unreachable() { return !getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName()); }

    /** Android's own questions about notifications and running in the background, each only once. */
    private void permissions() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED && first("notify")) requestPermissions(new String[] {"android.permission.POST_NOTIFICATIONS"}, NOTIFY);
        else if (unreachable() && first("reach")) reachable();
    }
    private boolean first(String what) {
        if (getPreferences(MODE_PRIVATE).getBoolean(what, false)) return false;
        getPreferences(MODE_PRIVATE).edit().putBoolean(what, true).apply();
        return true;
    }

    /** Android asks once more by itself, and only its own dialog can start the capture. */
    private void capture() {
        leaves = true;
        if (share.allow()) return;      // it still has the permission, and this is about somebody else who joined
        MediaProjectionManager m = getSystemService(MediaProjectionManager.class);
        startActivityForResult(Build.VERSION.SDK_INT >= 34 ? m.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()) : m.createScreenCaptureIntent(), CAPTURE);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (request != CAPTURE) return;
        if (result == RESULT_OK && data != null) KeepAlive.share(this, result, data); else { leaves = false; share.refuse(); }
    }

    /** Whoever looks at this phone wants to see it, not this app. Steps aside once they can. */
    private void stepAside(Share.State s) {
        if (!leaves || s != Share.State.ON) return;
        leaves = false;
        if (!open) return;
        Toast.makeText(this, SideTab.allowed(this) ? R.string.shared_now : R.string.shared_now_note, Toast.LENGTH_LONG).show();
        moveTaskToBack(true);
    }

    // ---- The terminal window ----

    private void cover(Engine.State s, Display.Window own, Display.Window other) {
        if (s == Engine.State.UNPACKING || s == Engine.State.SETTING_UP || s == Engine.State.STARTING) {
            if (log != null) return;        // it follows the engine by itself
            boolean installs = s == Engine.State.SETTING_UP;
            covered = "log";
            shell.name(installs ? R.string.shell_setup : R.string.shell_boot);
            shell.body.removeAllViews();
            shell.body.addView(log = new Boot(this, shell));
            if (installs) small(R.string.setting_help);
            log.begin(installs ? R.string.setup_command : R.string.boot_command);
            curtain(true);
            return;
        }
        if (log != null && s == Engine.State.RUNNING) {
            log.end(own != null && Display.online(own.id) ? R.string.boot_done : R.string.boot_late, () -> { log = null; update(); });
            return;
        }
        log = null;
        boolean seen = other != null || own != null && own.visible() || Display.dialog() != null && !share.busy(), control = Control.running() != null;
        boolean asks = share.state() == Share.State.ASKING;
        String now = s != Engine.State.RUNNING ? s.toString() : seen && !asks ? "" : "" + share.state() + share.lost() + share.rival() + control + people() + Ui.question(this);
        boolean out = s == Engine.State.RUNNING && !seen && share.state() == Share.State.OFF;
        if (out != hidden) { hidden = out; waited = 0; main.removeCallbacks(raise); if (out) main.postDelayed(raise, RAISE_MS); }
        if (now.equals(covered)) return;
        covered = now;
        if (now.isEmpty()) { curtain(false); return; }
        shell.body.removeAllViews();
        switch (s) {
            case NEEDS_SETUP:
                page(R.string.shell_setup, getText(R.string.setup_title), getText(R.string.setup_help));
                small(R.string.setup_terms);
                shell.body.addView(Ui.button(this, R.string.setup_go, R.color.glow, v -> engine.install()), Ui.wide(this, 18));
                break;
            case FAILED:
                page(R.string.shell_offline, getText(R.string.failed_title), getString(R.string.failed_help, engine.problem()));
                shell.body.addView(Ui.button(this, R.string.again, R.color.glow, v -> engine.start()), Ui.wide(this, 18));
                break;
            case CLOSED:
                page(R.string.shell_offline, getText(R.string.closed_title), getText(R.string.closed_help));
                shell.body.addView(Ui.button(this, R.string.open_client, R.color.glow, v -> engine.start()), Ui.wide(this, 18));
                break;
            default:
                if (asks) request(control);
                else if (share.state() == Share.State.ON) {       // UltraViewer hides its window while somebody is connected
                    page(R.string.shell_shared, getText(R.string.note_shared), getText(control ? R.string.shared_help : R.string.shared_look_only));
                    connected(shell.body);
                } else if (share.state() == Share.State.REFUSED) {
                    page(R.string.shell_shared, getText(R.string.unshared_title), getText(R.string.unshared_help));
                    connected(shell.body);
                } else page(R.string.shell_client, getText(R.string.hidden_title), null);
        }
        curtain(true);
    }

    /** UltraViewer hides its window when somebody connects. If they get lost on the way or later, nobody else would bring it back. */
    private final Runnable raise = new Runnable() {
        @Override public void run() {
            if (!Display.connected() || ++waited > 4) Display.showClient();
            main.postDelayed(this, RAISE_MS);
        }
    };

    /** Somebody wants to see this phone, or could until Android cut off the picture. */
    private void request(boolean control) {
        boolean lost = share.lost(), rival = share.rival() && !control;
        page(R.string.shell_request, Ui.question(this), getText(!lost ? control ? R.string.ask_help_control : R.string.ask_help : rival ? R.string.cut_help : R.string.lost_help));
        if (lost && rival) {        // Android would cut it off again and again
            shell.body.addView(Ui.text(this, getText(R.string.cut_service), 13.5f, R.color.text), Ui.wide(this, 10));
            shell.body.addView(Ui.button(this, R.string.access_open, R.color.glow, v -> access()), Ui.wide(this, 18));
            small(R.string.cut_close);
            shell.body.addView(Ui.button(this, R.string.ask_refuse, R.color.text, v -> share.refuse()), Ui.wide(this, 12));
            return;
        }
        if (rival) shell.body.addView(Ui.text(this, getText(R.string.ask_rival), 13.5f, R.color.alert), Ui.wide(this, 10));
        shell.body.addView(Ui.button(this, R.string.ask_control, R.color.glow, v -> { if (control) capture(); else access(); }), Ui.wide(this, 18));
        if (!control) shell.body.addView(Ui.button(this, R.string.ask_allow, R.color.text, v -> capture()), Ui.wide(this, 10));
        shell.body.addView(Ui.button(this, R.string.ask_refuse, R.color.text, v -> share.refuse()), Ui.wide(this, 10));
        if (!control) small(lost ? R.string.lost_look_only : R.string.ask_look_only);
    }

    /** The terminal window comes at once and fades away. */
    private void curtain(boolean on) {
        cover.animate().cancel();
        if (on) { cover.setAlpha(1); cover.setVisibility(View.VISIBLE); }
        else cover.animate().alpha(0).setDuration(250).withEndAction(() -> cover.setVisibility(View.GONE));
    }

    private void page(int name, CharSequence title, CharSequence help) {
        shell.name(name);
        TextView t = Ui.heading(this, title, 17, R.color.glow);
        t.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        shell.body.addView(t);
        if (help != null) shell.body.addView(Ui.text(this, help, 13.5f, R.color.text), Ui.wide(this, 10));
    }
    private void small(int text) { shell.body.addView(Ui.text(this, getText(text), 12, R.color.quiet), Ui.wide(this, 12)); }

    // ---- Another computer's screen ----

    private void session(Display.Window w) {
        int id = w == null ? 0 : w.id;
        if (id == viewer) return;
        viewer = id;
        boolean on = id != 0;
        if (on != session) {
            session = on; keysOn = false;
            keyboard(false);
            setRequestedOrientation(on ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!on);   // keep the other screen out of the app switcher
            bars(on);
            arrange();
            body.requestApplyInsets();
            framed = 0;
            board.setVisibility(on ? View.GONE : View.VISIBLE);
            if (on) { screen.fields = false; screen.port.pin(0, 0, 0, 0, 0, 0, 1); screen.show(); rain.setVisibility(View.GONE); }     // nothing until the phone has turned
        }
        if (on) main.postDelayed(this::fill, 400);
    }

    /** Changes the size of the Windows desktop, but not while somebody is connected to this phone: UltraViewer can crash then. */
    private boolean desk() {
        int w = session ? 1920 : Display.WIDTH, h = session ? sessionHeight : Display.HEIGHT;
        boolean changes = h != 0 && share.state() == Share.State.OFF && (w != Display.width || h != Display.height);
        if (changes) Display.resize(w, h);
        screen.port.setScreen(Display.width, Display.height);
        return changes;
    }

    /** Gives the other computer a desktop of the shape of this phone, and fills it with its window. The title bar on top stays out of sight. */
    private void fill() {
        Display.Window w = Display.windows.get(viewer);
        if (!session || w == null || stage.getHeight() == 0 || stage.getWidth() < stage.getHeight() && !isInMultiWindowMode()) return;
        sessionHeight = Math.max(800, Math.min(1600, 1920 * stage.getHeight() / stage.getWidth() + Display.BAR)) & ~1;
        desk();
        Viewport p = screen.port;
        p.margin = 0; p.most = 100;
        screen.gestures.pans = false;
        p.setPart(0, Display.BAR, Display.width, Display.height - Display.BAR); p.fit();
        screen.pointer = true;
        if (shown != viewer) { shown = viewer; screen.centre(); firstTime(); }
        mode(!getPreferences(MODE_PRIVATE).getBoolean("touch", false));
        int id = viewer;
        main.postDelayed(() -> { if (viewer == id) Display.send(Display.POST, id, 0x112, 0xF030, 0, 0, 0); }, 300);
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (session) { main.postDelayed(this::fill, 300); bars(true); }
    }

    private void sessionMenu(View at) {
        Ui.Choices l = new Ui.Choices(this);
        for (Display.Person who : share.people()) l.add(getString(R.string.disconnect_name, who.name), () -> share.disconnect(who));
        l.add(R.string.whole_screen, () -> { screen.port.fit(); screen.show(); });
        l.add(R.string.show_desktop, () -> chord(0x5B, 0x44));
        l.add(R.string.how, this::how);
        l.beside(at);
    }

    private void menu(View at) {
        Ui.Choices l = new Ui.Choices(this);
        l.add(full ? R.string.phone_view : R.string.whole_window, () -> { full = !full; update(); });
        if (Control.running() == null) l.add(R.string.access_title, this::access);
        if (unreachable()) l.add(R.string.reach_title, this::reachable);
        if (!SideTab.allowed(this)) l.add(R.string.tab_title, () -> SideTab.allow(this));
        l.add(R.string.how, this::how);
        l.add(R.string.about, this::about);
        l.add(R.string.close_client, engine::stop);
        l.under(at);
    }

    private void about() {
        String version = "";
        try { version = " " + getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (PackageManager.NameNotFoundException ignored) {}
        Ui.show(new AlertDialog.Builder(this).setTitle(getText(R.string.app_name) + version).setMessage(R.string.about_text).setPositiveButton(R.string.got_it, null).setNeutralButton(R.string.licences, (d, w) -> licences()));
    }
    /** The licences of everything in the app, as a list of lines, because they are long. */
    private void licences() {
        List<String> lines = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(getResources().openRawResource(R.raw.licences)))) { for (String line; (line = r.readLine()) != null; ) lines.add(line); }
        catch (IOException e) { return; }
        ListView list = new ListView(this);
        list.setDivider(null); list.setSelector(android.R.color.transparent); list.setPadding(dp(24), dp(12), dp(16), 0);
        list.setAdapter(new ArrayAdapter<String>(this, 0, lines) {
            @Override public View getView(int i, View old, ViewGroup to) { TextView t = old != null ? (TextView) old : Ui.text(getContext(), "", 11, R.color.text); t.setText(getItem(i)); return t; }
        });
        Ui.show(new AlertDialog.Builder(this).setTitle(R.string.licences).setView(list).setPositiveButton(R.string.got_it, null));
    }

    /** What fingers do cannot be seen, so the first session starts with it. */
    private void firstTime() { if (first("taught")) how(); }
    private void how() {
        Ui.show(new AlertDialog.Builder(this).setTitle(R.string.how).setMessage(R.string.how_text).setPositiveButton(R.string.got_it, null)
            .setNeutralButton(SideTab.allowed(this) ? null : getText(R.string.tab_title), (d, w) -> SideTab.allow(this)));
    }
    private void chord(int a, int b) { screen.hold(a, true); screen.hold(b, true); screen.hold(b, false); screen.hold(a, false); }

    private void leave() {
        int id = viewer;
        Ui.show(new AlertDialog.Builder(this).setTitle(R.string.disconnect_title).setPositiveButton(R.string.disconnect, (d, w) -> { keys.unlatch(); Display.end(id); }).setNegativeButton(R.string.stay, null));
    }

    @SuppressWarnings("deprecation") @Override public void onBackPressed() {
        if (session) { leave(); return; }
        if (imeUp) { keyboard(false); return; }
        if (closeDialog()) return;
        if (full) { full = false; update(); } else moveTaskToBack(true);
    }
    /** A small window of UltraViewer in front goes away like one of the app's own. */
    private boolean closeDialog() {
        Display.Window d = cover.getVisibility() == View.VISIBLE ? null : Display.dialog();
        if (d == null || !d.closes()) return false;
        Display.send(Display.POST, d.id, 0x10, 0, 0, 0, 0);
        return true;
    }

    // ---- Typing ----

    private void keyboard(boolean show) {
        InputMethodManager m = getSystemService(InputMethodManager.class);
        screen.requestFocus();
        if (!show) { m.hideSoftInputFromWindow(screen.getWindowToken(), 0); return; }
        if (screen.changed()) m.restartInput(screen);
        m.showSoftInput(screen, 0);
    }

    @Override public void typed() { keys.unlatch(); }
    /** In a session a ring shows that the click went out: the other computer answers a moment later. In the client, find out whether it landed in a text field. */
    @Override public void clicked(float x, float y) {
        if (!session) { main.removeCallbacks(askCaret); main.postDelayed(askCaret, 250); return; }
        ring.animate().cancel();
        ring.setX(x - ring.getWidth() / 2f); ring.setY(y - ring.getHeight() / 2f);
        ring.setScaleX(0.3f); ring.setScaleY(0.3f); ring.setAlpha(1);
        ring.animate().scaleX(1).scaleY(1).alpha(0).setDuration(300);
    }
    @Override public void caret(boolean typing, int x, int y) {
        if (session) return;
        if (typing || imeUp) keyboard(typing);
        if (typing) main.postDelayed(() -> { screen.port.reveal(x, y, dp(96)); screen.show(); }, 350);
    }
}
