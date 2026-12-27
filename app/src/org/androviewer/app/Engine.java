package org.androviewer.app;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Runs the Windows side: unpacks it, sets it up, starts UltraViewer and stops it. */
final class Engine {
    enum State { CLOSED, UNPACKING, NEEDS_SETUP, SETTING_UP, STARTING, RUNNING, FAILED }

    /** The C library inside the app was built for this very folder. */
    static final String BASE = "/data/data/org.androviewer.app/files";
    static final String CLIENT = "drive_c/Program Files (x86)/UltraViewer/UltraViewer_Desktop.exe";
    static final String TAG = "AndroViewer";
    /** A start takes well under a minute. After ten minutes of work a new fault has nothing to do with the last one. */
    private static final long START_MS = 180000, STEADY_MS = 600000;
    /** Once its window is open, UltraViewer takes about 20 seconds to get its ID from the server. After this time nobody should wait any longer, and without a network even less. */
    private static final long SERVER_MS = 60000, OFFLINE_MS = 8000;
    /** How often UltraViewer is asked whether it still answers, and how many questions in a row may stay open. */
    private static final int ASK_MS = 15000, PATIENCE = 12;

    private static Engine engine;
    static synchronized Engine get(Context c) { if (engine == null) engine = new Engine(c.getApplicationContext()); return engine; }

    final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService jobs = Executors.newSingleThreadExecutor(r -> new Thread(r, "engine"));
    private final List<Runnable> watchers = new ArrayList<>();
    private volatile State state = State.CLOSED;
    private volatile int step, percent = -1;
    private volatile String problem = "";
    private volatile Process client;
    private boolean displayUp, resting;
    private int broken;     // how often in a row UltraViewer ended by itself
    private int silent;     // questions it has not answered
    private volatile long started;
    private long opened;    // when UltraViewer's window came up
    private final Runnable ask = this::ask, follow = this::follow;
    private String runtime;     // which build of the Windows files this app contains

    private Engine(Context c) {
        context = c;
        Display.screen = Share.get(c);
        Display.watcher = () -> { Share.get(c).peopleChanged(); if (state == State.STARTING) follow(); tell(); };
    }

    State state() { return state; }
    /** What is being done, as a text resource, and how far it is, or -1. */
    int step() { return step; }
    int percent() { return step == R.string.step_unpack ? Display.unpacked() : percent; }
    String problem() { return problem; }

    void watch(Runnable r) { watchers.add(r); }
    void unwatch(Runnable r) { watchers.remove(r); }
    private void tell() { pace(); for (Runnable r : new ArrayList<>(watchers)) r.run(); }
    private void set(State s, int text) {
        main.post(() -> {
            state = s;
            if (s == State.CLOSED || s == State.FAILED || s == State.NEEDS_SETUP) KeepAlive.stop(context); else if (s != State.UNPACKING) KeepAlive.refresh();
        });
        step(text, -1);
    }
    /** What is being done now. */
    private void step(int text, int done) { main.post(() -> { step = text; percent = done; if (state == State.SETTING_UP) KeepAlive.refresh(); tell(); }); }

    File file(String path) { return new File(BASE, path); }
    private boolean isSetUp() { return file("prefix/.ready").exists() && file("prefix/" + CLIENT).exists(); }
    /** Everything is installed, with the Windows files of this version of the app. */
    void ready() throws IOException { write(file("prefix/.ready"), runtime); }

    /** Brings UltraViewer up, or finds out what is missing. Call it from the app's own screen. */
    void start() {
        if (state != State.CLOSED && state != State.FAILED) return;
        state = State.UNPACKING;
        set(State.UNPACKING, 0);
        run(() -> {
            prepare();
            if (!isSetUp()) { set(State.NEEDS_SETUP, 0); return; }
            if (!read(file("prefix/.ready")).equals(runtime)) { step(R.string.step_update, -1); updateWindows(); ready(); }     // after an update of the app
            launch();
        });
    }

    /** Downloads and installs UltraViewer and what it needs. */
    void install() {
        if (state != State.NEEDS_SETUP && state != State.FAILED) return;
        state = State.SETTING_UP;
        set(State.SETTING_UP, R.string.step_windows);
        KeepAlive.start(context);
        run(() -> {
            prepare();
            killAll();
            new Setup(this, this::step).run();
            launch();
        });
    }

    void stop() {
        client = null;
        leave();
        run(() -> { close(); set(State.CLOSED, 0); });
    }

    /** Ends every connection for certain, and makes this phone reachable again. */
    void restart() {
        client = null;
        leave();
        run(() -> { close(); launch(); });
    }

    /** Another computer that this phone controls has to hear first that nothing is pressed any more. */
    private void leave() {
        Display.Window other = Display.viewer();
        if (other == null) return;
        Display.end(other.id);
        run(() -> Thread.sleep(Display.END_MS + 900));
    }

    private void close() {
        killAll();
        main.post(() -> { Display.forget(); Share.get(context).left(); });
    }

    private interface Job { void run() throws IOException, InterruptedException; }
    private void run(Job j) {
        jobs.execute(() -> {
            try { j.run(); }
            catch (IOException | InterruptedException | RuntimeException e) {
                Log.e(TAG, "engine", e);
                problem = String.valueOf(e.getMessage());
                killAll();
                set(State.FAILED, 0);
            }
        });
    }

    /** While the app is out of sight and nobody is connected, nothing is urgent on the Windows side. Its clock then ticks slower, which saves battery. */
    void pace() {
        boolean rest = state == State.RUNNING && !MainActivity.open && !Display.connected() && Display.viewer() == null && Share.get(context).state() == Share.State.OFF;
        if (rest == resting) return;
        resting = rest;
        try { clock(rest); } catch (IOException e) { Log.w(TAG, "clock", e); }
    }
    /** The Wine server has this file in its memory, so it must never be emptied. See clock_tick() there. */
    private void clock(boolean slow) throws IOException { try (RandomAccessFile f = new RandomAccessFile(file("tmp/rest"), "rw")) { f.write(slow ? '1' : '0'); } }

    // ---- Files ----

    private void prepare() throws IOException {
        if (!new File(BASE).getCanonicalPath().equals(context.getFilesDir().getCanonicalPath())) throw new IOException(context.getString(R.string.wrong_user));
        File stamp = file("runtime.stamp");
        try (BufferedReader r = new BufferedReader(new InputStreamReader(context.getAssets().open("runtime.id")))) { runtime = r.readLine(); }
        if (!read(stamp).equals(runtime)) {
            step(R.string.step_unpack, -1);
            killAll();
            Files.deleteIfExists(stamp.toPath());
            for (String d : new String[] {"wine", "rt", "x64"}) delete(file(d));
            try (AssetFileDescriptor a = context.getAssets().openFd("runtime.tar.zst")) {
                int e = Display.unpack(a.getParcelFileDescriptor().getFd(), a.getStartOffset(), a.getLength(), BASE);
                if (e != 0) throw new IOException(context.getString(R.string.no_space));
            }
            write(stamp, runtime);
        }
        for (String d : new String[] {"tmp", "home", "rt/etc"}) Files.createDirectories(file(d).toPath());
        if (!displayUp) {
            if (Display.start(BASE + "/tmp/display", Display.width, Display.height) != 0) throw new IOException("No display");
            displayUp = true;
        }
        network();
        clock(false);
    }

    static void delete(File f) throws IOException {
        if (!Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS)) return;
        if (!Files.isSymbolicLink(f.toPath()) && f.isDirectory()) { File[] all = f.listFiles(); if (all != null) for (File x : all) delete(x); }
        Files.delete(f.toPath());
    }

    private static String read(File f) throws IOException { return f.exists() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : ""; }
    static void write(File f, String s) throws IOException { try (FileOutputStream o = new FileOutputStream(f)) { o.write(s.getBytes(StandardCharsets.UTF_8)); } }

    /** Android hides network details from programs, so the app writes down what they need. */
    void network() {
        StringBuilder dns = new StringBuilder(), list = new StringBuilder("lo,65609,2,0,127.0.0.1,255.0.0.0\n");
        try {
            ConnectivityManager m = context.getSystemService(ConnectivityManager.class);
            Network n = m.getActiveNetwork();
            LinkProperties p = n == null ? null : m.getLinkProperties(n);
            if (p != null) for (InetAddress a : p.getDnsServers()) dns.append("nameserver ").append(a.getHostAddress().replaceAll("%.*", "")).append('\n');
            if (dns.length() == 0) dns.append("nameserver 1.1.1.1\nnameserver 8.8.8.8\n");
            dns.append("options timeout:3 attempts:2\n");
            if (p != null && p.getInterfaceName() != null) for (LinkAddress a : p.getLinkAddresses()) {
                if (!(a.getAddress() instanceof Inet4Address)) continue;
                int bits = a.getPrefixLength(), mask = bits == 0 ? 0 : -1 << 32 - bits;
                list.append(p.getInterfaceName()).append(",69699,2,0,").append(a.getAddress().getHostAddress()).append(',')
                    .append(mask >>> 24).append('.').append(mask >>> 16 & 255).append('.').append(mask >>> 8 & 255).append('.').append(mask & 255).append(",020000000001\n");
            }
            write(file("rt/etc/resolv.conf"), dns.toString());
            write(file("tmp/ifaddrs"), list.toString());
        } catch (IOException | RuntimeException e) { Log.w(TAG, "network details", e); }
    }

    // ---- Programs ----

    ProcessBuilder wine(String... args) {
        String lib = context.getApplicationInfo().nativeLibraryDir;
        List<String> l = new ArrayList<>(Arrays.asList(lib + "/libbox64.so", BASE + "/wine/bin/wine"));
        l.addAll(Arrays.asList(args));
        ProcessBuilder b = new ProcessBuilder(l);
        Map<String, String> e = b.environment();
        e.clear();
        e.put("HOME", BASE + "/home"); e.put("USER", "phone"); e.put("TMPDIR", BASE + "/tmp"); e.put("PATH", BASE + "/wine/bin");
        e.put("WINEPREFIX", BASE + "/prefix"); e.put("WINESERVER", lib + "/libwineserver.so");
        e.put("WINEDLLOVERRIDES", "winemenubuilder.exe=d"); e.put("WINEDEBUG", "-all");
        e.put("ANDROVIEWER_DISPLAY", BASE + "/tmp/display"); e.put("ANDROVIEWER_REST", BASE + "/tmp/rest");
        // The name other people see. Windows allows 15 characters.
        String name = (Build.MODEL.toLowerCase(Locale.ROOT).startsWith(Build.MANUFACTURER.toLowerCase(Locale.ROOT)) ? "" : Build.MANUFACTURER + "-") + Build.MODEL;
        e.put("ANDROVIEWER_NAME", name.replaceAll("[^A-Za-z0-9]+", "-").replaceAll("^(.{0,15}).*", "$1").replaceAll("^-+|-+$", ""));
        int off = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000, abs = Math.abs(off);
        e.put("TZ", String.format(Locale.ROOT, "<%s%02d%02d>%s%02d:%02d", off < 0 ? "-" : "+", abs / 60, abs % 60, off < 0 ? "" : "-", abs / 60, abs % 60));
        e.put("BOX64_LD_LIBRARY_PATH", BASE + "/x64"); e.put("BOX64_NOBANNER", "1"); e.put("BOX64_LOG", "0");
        e.put("BOX64_DYNAREC_STRONGMEM", "5"); e.put("BOX64_DYNAREC_BIGBLOCK", "0"); e.put("BOX64_DYNAREC_WEAKBARRIER", "0");
        e.put("BOX64_DYNAREC_CALLRET", "0"); e.put("BOX64_DYNAREC_SAFEFLAGS", "2"); e.put("BOX64_DYNAREC_FASTNAN", "0"); e.put("BOX64_DYNAREC_FASTROUND", "0");
        e.put("BOX64_DYNAREC_X87DOUBLE", "1"); e.put("BOX64_DYNAREC_NATIVEFLAGS", "0"); e.put("BOX64_DYNACACHE", "0");
        b.directory(file("home"));
        b.redirectErrorStream(true).redirectOutput(new File("/dev/null"));
        return b;
    }

    int run(int minutes, String... args) throws IOException, InterruptedException { return run(minutes, wine(args)); }
    int run(int minutes, ProcessBuilder b) throws IOException, InterruptedException {
        Process p = b.start();
        if (!p.waitFor(minutes, TimeUnit.MINUTES)) { p.destroyForcibly(); throw new IOException("Took too long: " + b.command().get(2)); }
        return p.exitValue();
    }

    /** Creates the Windows folders and settings, or brings them up to date. */
    void updateWindows() throws IOException, InterruptedException {
        ProcessBuilder b = wine("wineboot", "-u");
        // Wine wants to register its own .NET loader. Microsoft's, which has taken its place, would answer with a message box.
        if (file("prefix/.net").exists()) b.environment().merge("WINEDLLOVERRIDES", ";mscoree=d", String::concat);
        run(20, b);
        write(file("prefix/.update-timestamp"), "disable\n");      // no need to check again at every start
    }

    /** Which Windows the programs find: Windows 7 while .NET is installed, whose setup refuses newer ones, otherwise Windows 10. */
    void windowsVersion(boolean seven) throws IOException, InterruptedException {
        String key = "HKCU\\Software\\Wine";
        if (seven) run(5, "reg", "add", key, "/v", "Version", "/t", "REG_SZ", "/d", "win7", "/f"); else run(5, "reg", "delete", key, "/v", "Version", "/f");
    }

    private void launch() throws IOException {
        set(State.STARTING, R.string.step_kernel);
        killAll();
        main.post(() -> { Display.desktop = false; opened = 0; KeepAlive.start(context); });
        Process p = wine("C:\\Program Files (x86)\\UltraViewer\\UltraViewer_Desktop.exe").start();
        client = p;
        started = SystemClock.elapsedRealtime();
        main.postDelayed(() -> { if (client == p && state == State.STARTING) again(); }, START_MS);
        new Thread(() -> {
            try {
                int code = p.waitFor();
                // UltraViewer may start itself again, for example for an update.
                for (int quiet = 0; quiet < 6 && client == p; quiet = clientRuns() ? 0 : quiet + 1) Thread.sleep(1000);
                Log.i(TAG, "UltraViewer ended with " + code);
                main.post(() -> { if (client != p) return; if (code == 0) stop(); else again(); });
            } catch (InterruptedException e) { Log.w(TAG, "client", e); }
        }, "client").start();
    }

    /** Follows UltraViewer as it comes up. It is there once it has its ID from the server, or needs an answer. */
    private void follow() {
        main.removeCallbacks(follow);
        if (state != State.STARTING) return;
        Display.Window own = Display.client();
        if (own == null || !own.open()) { if (Display.desktop && step == R.string.step_kernel) step(R.string.step_modules, -1); return; }
        long now = SystemClock.elapsedRealtime();
        if (opened == 0) { opened = now; step(R.string.step_server, -1); }
        long wait = context.getSystemService(ConnectivityManager.class).getActiveNetwork() == null ? OFFLINE_MS : SERVER_MS;
        if (!Display.online(own.id) && Display.dialog() == null && Display.viewer() == null && Share.get(context).state() == Share.State.OFF && now - opened < wait) { main.postDelayed(follow, 250); return; }
        set(State.RUNNING, 0);
        main.removeCallbacks(ask); main.postDelayed(ask, ASK_MS);
    }

    /** UltraViewer can get stuck for good while its programs still run. Nobody could reach this phone then, and the screen would stay as it is. */
    private void ask() {
        if (state != State.RUNNING) return;
        silent = Display.alive ? 0 : silent + 1;
        if (silent == PATIENCE) { Log.w(TAG, "UltraViewer does not answer"); again(); return; }
        Display.alive = false;
        Display.askAlive();
        main.postDelayed(ask, ASK_MS);
    }

    /** UltraViewer broke off, got stuck or never came up. Starts it anew, so that this phone stays reachable, but not if that keeps happening. */
    private void again() {
        if (SystemClock.elapsedRealtime() - started > STEADY_MS) broken = 0;
        if (++broken < 3) restart(); else { broken = 0; stop(); }
    }

    /** Ends every Windows program of this app, also those left over from an earlier run. */
    private void killAll() {
        if (programs().isEmpty()) return;
        try {       // asked to end, Wine saves its settings first
            ProcessBuilder b = wine();
            Process p = b.command(b.environment().get("WINESERVER"), "-k").start();
            if (!p.waitFor(5, TimeUnit.SECONDS)) p.destroyForcibly();
        } catch (IOException | InterruptedException e) { Log.w(TAG, "end", e); }
        for (int round = 0; round < 8; round++) {
            List<Integer> left = programs();
            if (left.isEmpty()) return;
            for (int p : left) android.os.Process.sendSignal(p, 9);
            SystemClock.sleep(150);
        }
    }

    private boolean clientRuns() {
        for (int p : programs()) try {
            String line = read(new File("/proc/" + p + "/cmdline"));
            if (line.contains("UltraViewer") && !line.contains("UltraViewer_Service")) return true;
        } catch (IOException e) { /* it ended meanwhile */ }
        return false;
    }

    private static List<Integer> programs() {
        List<Integer> l = new ArrayList<>();
        String[] all = new File("/proc").list();
        if (all != null) for (String n : all) {
            if (!Character.isDigit(n.charAt(0))) continue;
            try {
                String exe = Os.readlink("/proc/" + n + "/exe");
                if (exe.contains("/libbox64.so") || exe.contains("/libwineserver.so")) l.add(Integer.parseInt(n));
            } catch (ErrnoException e) { /* it ended meanwhile, or belongs to another app */ }
        }
        return l;
    }
}
