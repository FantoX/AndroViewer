package org.androviewer.app;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.DisplayMetrics;
import android.util.Log;
import android.widget.Toast;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Lets the person at the other end see and control this phone, but only after someone here allows it.
 * UltraViewer reads the Windows screen as usual. Until sharing is allowed it only finds a notice there,
 * and everything it types or clicks is dropped. If somebody else joins later, the phone asks again.
 *
 * The pictures come from a mirror of the screen, and Android gives only one for each permission. Android 14 and newer end it without
 * a word whenever any other mirror of the screen closes. Tools that show the phone on a PC close and open theirs every few seconds
 * when they cannot keep up with moving windows. The service that carries out clicks can take single pictures then. They are few, but
 * they go on, and nobody has to be asked again.
 */
final class Share implements Display.Screen {
    enum State { OFF, ASKING, ON, REFUSED }

    /** If UltraViewer's list cannot be read and nobody has looked for this long, the other side has left, and the next visit needs a new answer. */
    private static final long LEFT_MS = 12000;
    /** Just after a session UltraViewer may take one last look, which is nobody new. */
    private static final long LAST_LOOK_MS = 3000;
    private static final int FRAME_MS = 60;
    /** A screen that does not change sends no pictures. After this long without one, see whether the mirror still would. Its answer takes much less than the second time. */
    private static final long QUIET_MS = 10000, ANSWER_MS = 900;
    /** For this long after another mirror has closed, ask ours again and again. Pictures that were on their way by then prove nothing. */
    private static final long DOUBT_MS = 1500, LATE_MS = 150;
    /** On a phone in use by a developer the only mirror waits until the windows, and with them the other mirrors, have come to rest, at most so long. */
    private static final long CALM_MS = 2000, CALM_LIMIT_MS = 8000;
    /** Another mirror that opens so soon after one has closed is that of a tool that started again. If none does, the tool is gone. */
    private static final long AGAIN_MS = 2500;
    /** Android refuses single pictures that follow each other faster than a third of a second. Without any for the second time, it is no use. */
    private static final long SINGLE_MS = 345, BLIND_MS = 8000;

    private static Share share;
    static synchronized Share get(Context c) { if (share == null) share = new Share(c.getApplicationContext()); return share; }

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final DisplayManager displays;
    private volatile State state = State.OFF;
    private volatile long lastLook, quietSince, doubted, pictured, leftAt = -LAST_LOOK_MS;
    private MediaProjection projection;
    private VirtualDisplay mirror;
    private volatile ImageReader reader;
    private HandlerThread thread;
    private Handler worker;
    private volatile int width, height;     // of the phone's picture on the desktop
    private final Object drawing = new Object();
    private boolean pending, connected, named;      // named: UltraViewer's list has shown somebody since they came
    private volatile int doubts;    // how often the mirror was asked for a picture without giving one
    private volatile boolean asked, flows;      // asked: the next picture is its answer. flows: it sends pictures, so nobody else has to
    private volatile boolean tried;
    private volatile boolean suspect, dead;     // suspect: another mirror has closed, so Android may have ended this one. dead: it has
    private boolean alone, lost;    // alone: there is none, only single pictures. lost: without either, somebody here has to act
    private final Set<Integer> allowed = new HashSet<>(), leaving = new LinkedHashSet<>();
    private Set<Integer> yes = new HashSet<>();     // who was here when somebody said yes, which Android then asks about once more
    private long pressed, confirmed, begun, restless, closed = -AGAIN_MS, taken;
    private int tries, own, rival;      // own: the display of our mirror. rival: that of another one that keeps starting again. 0: none
    Runnable changed;

    private Share(Context c) { context = c; displays = c.getSystemService(DisplayManager.class); displays.registerDisplayListener(screens, main); }

    State state() { return state; }
    /** Android's permission to capture the screen is in use. */
    boolean capturing() { return projection != null; }
    /** Who is connected to this phone. Empty if nobody is, or if UltraViewer's list cannot be read. */
    List<Display.Person> people() { return state == State.OFF ? new ArrayList<>() : Display.people; }
    /** Those of them who have to be asked about. */
    List<Display.Person> strangers() { List<Display.Person> l = new ArrayList<>(people()); l.removeIf(p -> allowed.contains(p.key)); return l; }
    boolean leaving(Display.Person p) { return leaving.contains(p.key); }
    boolean busy() { return !leaving.isEmpty(); }
    /** Android has cut off the picture for people who were allowed to see it. */
    boolean lost() { return lost && strangers().isEmpty(); }
    /** Another program mirrors this phone and starts again now and then, which cuts off this one. */
    boolean rival() { return rival != 0 && Build.VERSION.SDK_INT >= 34; }
    /** Pictures can be had without a mirror. */
    private static boolean helps() { return Build.VERSION.SDK_INT >= 30 && Control.running() != null; }

    private void set(State s) { if (state != s) { state = s; tell(); } }
    private void tell() { main.post(() -> { KeepAlive.refresh(); if (changed != null) changed.run(); }); }

    // ---- From Windows ----

    @Override public void look() {
        lastLook = SystemClock.elapsedRealtime();
        if (state != State.OFF || lastLook - leftAt < LAST_LOOK_MS) return;
        set(State.ASKING);
        main.post(() -> { notice(R.string.share_wait_title, R.string.share_wait_help); main.removeCallbacks(watch); main.post(watch); });
    }

    @Override public void input(int kind, int a, int b, int c, int d) {
        if (state != State.ON) return;
        Control control = Control.running();
        if (control != null) control.input(kind, a, b, c, d);
        else if (!tried && Control.acts(kind, c, d)) { tried = true; tell(); }
    }
    /** Somebody who may see this phone also wants to control it, but the service for that is off. */
    boolean tried() { return tried && state == State.ON && Control.running() == null; }

    /** Text copied on the Windows side, such as this phone's own ID and password, can be pasted on the phone. Not if it comes from somebody who has not been allowed in. */
    @Override public void copied(String text) {
        text = text.replace("\0", "");
        boolean visitor = Display.connected() && Display.viewer() == null;       // who may not have looked yet
        if (text.isEmpty() || state != State.ON && (state != State.OFF || visitor)) return;
        ClipData c = ClipData.newPlainText("UltraViewer", text);
        if (Build.VERSION.SDK_INT >= 33 && !Display.connected()) {      // Android then does not show or keep it
            PersistableBundle secret = new PersistableBundle();
            secret.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
            c.getDescription().setExtras(secret);
        }
        context.getSystemService(ClipboardManager.class).setPrimaryClip(c);
        if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show();
    }

    private final Runnable watch = new Runnable() {
        @Override public void run() {
            if (state == State.OFF) return;
            boolean was = connected;
            named |= !Display.people.isEmpty();
            connected = named ? !Display.people.isEmpty() : Display.connected();
            if (was && !connected || unseen()) { end(State.OFF, R.string.share_wait_title, R.string.share_wait_help); return; }
            Display.askPeople();
            if (state == State.ON) check();
            main.postDelayed(this, 500);
        }
    };

    /** Whoever is in the list is still there, even if their window is minimised and they do not look. */
    private boolean unseen() { return Display.people.isEmpty() && SystemClock.elapsedRealtime() - lastLook > LEFT_MS; }

    private static Set<Integer> here() { Set<Integer> s = new HashSet<>(); for (Display.Person p : Display.people) s.add(p.key); return s; }

    /** Somebody may have come or gone. */
    void peopleChanged() {
        if (state == State.OFF) return;
        Set<Integer> here = here();
        if (leaving.retainAll(here)) { pressed = confirmed = tries = 0; tell(); }      // the next one, if there is one
        if (state == State.ON && allowed.isEmpty() && here.size() == 1) allowed.addAll(here);      // the list came only after the answer
        boolean known = allowed.containsAll(here);
        if (state == State.ON && !known) pause();
        else if (state != State.ON && (projection != null || alone) && known && !here.isEmpty()) resume();
    }

    // ---- From the person holding the phone ----

    /** Android has given its permission to capture the screen. */
    void begin(MediaProjection p) {
        if (state != State.ASKING && state != State.REFUSED) { p.stop(); return; }
        projection = p;
        p.registerCallback(new MediaProjection.Callback() { @Override public void onStop() { if (projection == p) stopped(); } }, main);
        go();
    }
    /** Lets everybody see the phone who is connected now, and nobody who comes later. False if Android has to be asked first. */
    boolean allow() {
        yes = here();
        if (projection == null && !alone) return false;
        go();
        return true;
    }
    /** Android is done asking. Somebody who came in the meantime has to be asked about first. */
    private void go() {
        Set<Integer> here = here();
        allowed.clear();
        allowed.addAll(yes.isEmpty() && here.size() == 1 ? here : yes);
        if (allowed.containsAll(here)) resume(); else { pause(); tell(); }
    }

    /** The service has just been turned on. If Android had cut off the picture, it goes on for those who were allowed to see it. */
    void helped() {
        if (state == State.ON) Toast.makeText(context, R.string.shared_help, Toast.LENGTH_LONG).show();
        if (state != State.ASKING || !lost() || people().isEmpty() || !helps()) { tell(); return; }
        alone = true;
        resume();
        Toast.makeText(context, SideTab.allowed(context) ? R.string.shared_now : R.string.shared_now_note, Toast.LENGTH_LONG).show();
    }

    void refuse() {
        if (projection == null && !alone) { end(State.REFUSED, R.string.share_refused_title, R.string.share_refused_help); return; }
        List<Display.Person> strangers = strangers();       // the others go on once these are gone
        set(State.REFUSED);
        for (Display.Person p : strangers) disconnect(p);
    }

    /** Ends the connection of one person, or of everybody. If nobody else is left, the picture stops at once. */
    void disconnect(Display.Person who) {
        if (state == State.OFF) return;
        List<Display.Person> all = Display.people;
        for (Display.Person p : all) if (who == null || p.key == who.key) leaving.add(p.key);
        boolean last = true;
        for (Display.Person p : all) last &= leaving.contains(p.key);
        if (last) end(State.REFUSED, R.string.share_ended_title, R.string.share_ended_help);
        if (all.isEmpty()) { Engine.get(context).restart(); return; }
        pressed = confirmed = tries = 0;
        Display.expectQuestion();
        main.removeCallbacks(drop); main.post(drop);
        tell();
    }

    /** Goes the same way as a hand would: the button in UltraViewer's list, then Ok in its question. */
    private final Runnable drop = new Runnable() {
        @Override public void run() {
            if (leaving.isEmpty()) return;
            long now = SystemClock.elapsedRealtime();
            if (now - confirmed > 1000 && Display.confirmLeave()) confirmed = now;
            else if (now - Math.max(pressed, confirmed) > 3000) {
                if (++tries > 3) { leaving.clear(); Engine.get(context).restart(); return; }
                pressed = now;
                Display.leave(leaving.iterator().next());
            }
            main.postDelayed(this, 200);
        }
    };

    /** The person here ended the capture in Android's own controls. */
    private void stopped() { end(unseen() ? State.OFF : State.REFUSED, R.string.share_ended_title, R.string.share_ended_help); }
    /** UltraViewer was closed. */
    void left() { if (state != State.OFF) end(State.OFF, R.string.share_wait_title, R.string.share_wait_help); }

    /** Somebody else has joined: nobody sees the phone until the person holding it has answered again. */
    private void pause() {
        synchronized (drawing) { set(State.ASKING); }
        Control control = Control.running();
        if (control != null) control.release();
        notice(R.string.share_wait_title, R.string.share_wait_help);
    }
    private void resume() {
        lost = flows = false;
        set(State.ON);
        if (thread == null) { thread = new HandlerThread("share"); thread.start(); worker = new Handler(thread.getLooper()); pending = false; }
        begun = restless = pictured = SystemClock.elapsedRealtime();
        doubts = 0;
        measure();
        if (projection != null && !dead) { if (mirror == null && (on(Settings.Global.ADB_ENABLED) || on(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED))) calm.run(); else capture(); }
        singles.run();
        Display.nudge();
    }
    private boolean on(String setting) { return Settings.Global.getInt(context.getContentResolver(), setting, 0) != 0; }
    private final Runnable calm = new Runnable() {
        @Override public void run() {
            main.removeCallbacks(this);
            if (state != State.ON || projection == null || mirror != null) return;
            long now = SystemClock.elapsedRealtime();
            if (now - restless < CALM_MS && now - begun < CALM_LIMIT_MS) main.postDelayed(this, 100); else capture();
        }
    };

    private void end(State next, int title, int help) {
        if (next == State.OFF) leftAt = SystemClock.elapsedRealtime();
        MediaProjection p = projection;
        projection = null;
        if (reader != null) reader.setOnImageAvailableListener(null, null);
        if (mirror != null) mirror.release();
        mirror = null;
        if (p != null) p.stop();
        ImageReader r = reader;
        synchronized (drawing) { reader = null; state = next; }     // from here on nothing of the phone gets over the notice
        if (thread != null) { worker.post(() -> { if (r != null) r.close(); }); thread.quitSafely(); }
        thread = null;
        Control control = Control.running();
        if (control != null) control.release();
        width = height = 0;
        suspect = dead = alone = lost = tried = false;
        allowed.clear();
        notice(title, help);
        tell();
        main.removeCallbacks(watch);
        if (next == State.OFF) { connected = named = false; leaving.clear(); } else main.postDelayed(watch, 500);
    }

    /** Neither a mirror nor single pictures. The people here stay allowed, but somebody has to act. */
    private void lose() {
        Set<Integer> here = new HashSet<>(allowed);
        end(State.ASKING, R.string.share_cut_title, R.string.share_cut_help);
        allowed.addAll(here);
        lost = true;
    }

    // ---- Picture ----

    /** Android tells every app when a display comes or goes, also of those that belong to other programs. */
    private final DisplayManager.DisplayListener screens = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) {
            if (id == own) return;
            restless = SystemClock.elapsedRealtime();
            if (restless - closed > AGAIN_MS) return;
            main.removeCallbacks(gone);
            if (rival == 0) tell();
            rival = id;
        }
        @Override public void onDisplayRemoved(int id) {
            if (id == own) return;
            restless = closed = SystemClock.elapsedRealtime();
            if (id == rival) main.postDelayed(gone, AGAIN_MS);
            if (mirror == null || dead || Build.VERSION.SDK_INT < 34) return;
            suspect = true; flows = false;
            doubted = closed; doubts = 0;
            if (state != State.ON) return;
            singles.run();
            main.removeCallbacks(watch); main.postDelayed(watch, LATE_MS + 50);
        }
        @Override public void onDisplayChanged(int id) { if (id == android.view.Display.DEFAULT_DISPLAY && state == State.ON && measure() && mirror != null) capture(); }
    };
    private final Runnable gone = () -> { rival = 0; tell(); };

    /**
     * Works out the size of the phone's picture: turned the way the phone is held, and as large as the Windows desktop allows. True if
     * it has changed. The desktop itself keeps its size: UltraViewer can crash when that changes while somebody is connected.
     */
    private boolean measure() {
        DisplayMetrics m = metrics();
        float scale = scale(m);
        int w = Math.min(Display.width, Math.round(m.widthPixels * scale)) & ~1, h = Math.min(Display.height, Math.round(m.heightPixels * scale)) & ~1;
        if (w == width && h == height) return false;
        width = w; height = h;
        return true;
    }
    private static float scale(DisplayMetrics m) { return Math.min((float) Display.width / m.widthPixels, (float) Display.height / m.heightPixels); }
    private DisplayMetrics metrics() {
        DisplayMetrics m = new DisplayMetrics();
        displays.getDisplay(android.view.Display.DEFAULT_DISPLAY).getRealMetrics(m);
        return m;
    }

    /** Opens the mirror, or gives it a new surface of the size that is right now. */
    private void capture() {
        DisplayMetrics m = metrics();
        int w = width, h = height, dpi = Math.round(m.densityDpi * scale(m));
        ImageReader old = reader;
        ImageReader r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3);
        r.setOnImageAvailableListener(this::frame, worker);
        reader = r;
        quietSince = SystemClock.elapsedRealtime();
        if (mirror == null) {
            try {
                mirror = projection.createVirtualDisplay("AndroViewer", w, h, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.getSurface(), null, null);
                own = mirror.getDisplay().getDisplayId();
            } catch (RuntimeException e) { Log.e(Engine.TAG, "screen capture", e); stopped(); }       // the permission has just been taken back
        } else { mirror.setSurface(r.getSurface()); mirror.resize(w, h, dpi); }     // Android fits the picture to the surface it finds when the size changes
        if (old != null) worker.post(old::close);
    }

    /** A mirror that still works answers a new surface with a picture, even if nothing on the screen has changed. */
    private void check() {
        long now = SystemClock.elapsedRealtime();
        if (displays.getDisplay(android.view.Display.DEFAULT_DISPLAY).getState() != android.view.Display.STATE_ON) quietSince = pictured = now;
        if (mirror != null && !dead && now - quietSince > (doubts > 0 ? ANSWER_MS : suspect || now - doubted < DOUBT_MS ? LATE_MS : QUIET_MS)) {
            if (doubts == 2) { dead = true; flows = false; pictured = now; } else ask();
        }
        if (!dead && !alone) return;
        if (!helps() || now - pictured > BLIND_MS) lose(); else if (now - taken > 3 * SINGLE_MS) singles.run();
    }
    private void ask() {
        doubts++;
        quietSince = SystemClock.elapsedRealtime();
        asked = false;
        mirror.setSurface(null);
        main.postDelayed(() -> { if (mirror != null) { asked = true; mirror.setSurface(reader.getSurface()); } }, 60);
    }

    /** Takes one picture after the other for as long as the mirror sends none. */
    private final Runnable singles = new Runnable() {
        @Override public void run() {
            main.removeCallbacks(this);
            if (flows || state != State.ON || !helps()) return;
            long start = taken = SystemClock.elapsedRealtime();
            Control.running().picture(worker::post, b -> { if (b != null) single(b); main.postDelayed(this, Math.max(b != null ? 0 : 100, start + SINGLE_MS - SystemClock.elapsedRealtime())); });
        }
    };
    private void single(Bitmap b) {
        int w = width, h = height;
        if (w == 0 || (b.getWidth() > b.getHeight()) != (w > h)) return;        // the phone is just being turned
        Bitmap small = Bitmap.createScaledBitmap(b, w, h, true);
        ByteBuffer pixels = ByteBuffer.allocateDirect(small.getByteCount());
        small.copyPixelsToBuffer(pixels);
        synchronized (drawing) { if (!flows && state == State.ON) Display.picture(pixels, w, h, small.getRowBytes(), context.getColor(R.color.black)); }
        pictured = SystemClock.elapsedRealtime();
    }

    private void frame(ImageReader r) {
        if (pending || r != reader) return;
        pending = true;
        long came = SystemClock.elapsedRealtime();
        worker.postDelayed(() -> {
            pending = false;
            boolean answer = asked;
            asked = false;
            ImageReader now = reader;       // another one if the phone has just turned
            if (now == null) return;
            try (Image i = now.acquireLatestImage()) {
                if (i == null) return;
                // The last thing a mirror shows when it ends is black, and once more if it is asked soon afterwards.
                if ((suspect || !answer) && black(i)) { if (!suspect) quietSince = 0; return; }
                quietSince = came;
                doubts = 0;
                if (came - doubted > LATE_MS) { flows = true; suspect = dead = false; }
                synchronized (drawing) { if (now == reader && state == State.ON) Display.picture(i.getPlanes()[0].getBuffer(), i.getWidth(), i.getHeight(), i.getPlanes()[0].getRowStride(), context.getColor(R.color.black)); }
            } catch (IllegalStateException e) { /* the reader was closed while the phone turned */ }
        }, FRAME_MS);
    }

    /** Even a screen in black has a clock at the top. */
    private static boolean black(Image i) {
        ByteBuffer b = i.getPlanes()[0].getBuffer().order(ByteOrder.LITTLE_ENDIAN);
        int w = i.getWidth(), all = w * i.getHeight(), row = i.getPlanes()[0].getRowStride();
        for (int step : new int[] {211, 1})     // a few places first: they are enough for almost every picture
            for (int k = 0; k < all; k += step) if ((b.getInt(k / w * row + k % w * 4) & 0xFFFFFF) != 0) return false;
        return true;
    }

    /** Puts a message where the shared picture would be. */
    private void notice(int title, int help) {
        int w = Display.width, h = Display.height, column = 900, space = 44;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(context.getColor(R.color.black));
        TextPaint big = new TextPaint(Paint.ANTI_ALIAS_FLAG), small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        big.setTypeface(Ui.bold(context)); big.setTextSize(46); big.setColor(context.getColor(R.color.glow));
        small.setTypeface(Ui.mono(context)); small.setTextSize(27); small.setColor(context.getColor(R.color.text));
        StaticLayout t = StaticLayout.Builder.obtain(context.getText(title), 0, context.getText(title).length(), big, column).setAlignment(Layout.Alignment.ALIGN_NORMAL).build();
        StaticLayout s = StaticLayout.Builder.obtain(context.getText(help), 0, context.getText(help).length(), small, column).setLineSpacing(8, 1).build();
        c.translate((w - column) / 2, h * 0.36f);
        RectF frame = new RectF(-space, -space, column + space, t.getHeight() + 24 + s.getHeight() + space);
        Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        line.setColor(context.getColor(R.color.panel)); c.drawRoundRect(frame, 8, 8, line);
        line.setStyle(Paint.Style.STROKE); line.setStrokeWidth(3); line.setColor(context.getColor(R.color.glow)); c.drawRoundRect(frame, 8, 8, line);
        t.draw(c);
        c.translate(0, t.getHeight() + 24); s.draw(c);
        ByteBuffer pixels = ByteBuffer.allocateDirect(w * h * 4);
        b.copyPixelsToBuffer(pixels);
        Display.picture(pixels, w, h, w * 4, 0);
        b.recycle();
    }

    int width() { return width; }
    int height() { return height; }
    int x() { return (Display.width - width) / 2; }
    int y() { return (Display.height - height) / 2; }
}
