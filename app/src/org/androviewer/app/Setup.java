package org.androviewer.app;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Fetches Microsoft .NET 4 and UltraViewer from their makers and installs them. Runs on the engine's thread. */
final class Setup {
    interface Progress { void step(int text, int percent); }

    private static final String NET = "https://download.microsoft.com/download/9/5/A/95A9616B-7A37-4AF6-BC36-D6EA96C8DAAE/dotNetFx40_Full_x86_x64.exe";
    private static final String NET_SHA256 = "65e064258f2e418816b304f646ff9e87af101e4c9552ab064bb74d281c38659f";
    private static final long NET_WRITES = 9_000_000;       // what 1 % of its setup writes
    private static final String PAGE = "https://www.ultraviewer.net/en/", FALLBACK = "UltraViewer_setup_6.6_en.exe";
    private static final String DOT_NET = "drive_c/windows/Microsoft.NET/Framework/v4.0.30319/mscorlib.dll";
    private static final String CLIENT_LIBRARY = "C:\\Program Files (x86)\\UltraViewer\\RemoteControl.dll";
    /** The parts of .NET the client uses most, with their versions and Microsoft's keys. */
    private static final String[][] USED = {
        {"mscorlib", "4", "b77a5c561934e089"}, {"System", "4", "b77a5c561934e089"}, {"System.Drawing", "4", "b03f5f7f11d50a3a"},
        {"System.Windows.Forms", "4", "b77a5c561934e089"}, {"System.Xml", "4", "b77a5c561934e089"}, {"System.Configuration", "4", "b03f5f7f11d50a3a"},
        {"System.Core", "4", "b77a5c561934e089"}, {"Microsoft.VisualBasic", "10", "b03f5f7f11d50a3a"}
    };

    private final Engine engine;
    private final Progress progress;
    Setup(Engine e, Progress p) { engine = e; progress = p; }

    void run() throws IOException, InterruptedException {
        File net = engine.file("downloads/net40.exe"), client = engine.file("downloads/ultraviewer.exe");
        File netDone = engine.file("prefix/.net");
        boolean needNet = !netDone.exists(), needClient = !engine.file("prefix/" + Engine.CLIENT).exists() || needNet;
        Files.createDirectories(engine.file("downloads").toPath());
        if (needClient && !client.exists()) fetch(clientUrl(), client, null, R.string.step_get_client);
        if (needNet && !net.exists()) fetch(NET, net, NET_SHA256, R.string.step_get_net);

        progress.step(R.string.step_windows, -1);
        if (needNet) Engine.delete(engine.file("prefix"));      // an earlier try stopped halfway
        engine.updateWindows();
        engine.windowsVersion(needNet);
        // Collect garbage on the program's own threads, and give slow phones time to start services.
        String env = "HKLM\\System\\CurrentControlSet\\Control\\Session Manager\\Environment";
        reg(env, "COMPlus_gcConcurrent", "REG_SZ", "0");
        reg("HKLM\\System\\CurrentControlSet\\Control", "ServicesPipeTimeout", "REG_DWORD", "120000");
        if (needNet) {
            // Without Microsoft's NONGEN option it would precompile every library, which takes a phone very long. See precompile().
            Process p = engine.wine(dos(net), "/q", "/norestart", "/msioptions", "NONGEN=1").start();
            long free = engine.file("").getUsableSpace(), until = System.nanoTime() + 3600_000_000_000L;
            for (int percent = 0; !p.waitFor(2, TimeUnit.SECONDS); ) {
                percent = Math.max(percent, Math.min(99, (int) ((free - engine.file("").getUsableSpace()) / NET_WRITES)));
                progress.step(R.string.step_net, percent);
                if (System.nanoTime() > until) { p.destroyForcibly(); throw new IOException(".NET took too long"); }
            }
            if (!engine.file("prefix/" + DOT_NET).exists()) throw new IOException(".NET was not installed");
            engine.windowsVersion(false);
            Engine.write(netDone, "");
        }
        // Setup leaves the unmarshal class of .NET objects without a file path here. Same values as on Windows.
        String clsid = "CLSID\\{45FB4600-E6E8-4928-B25E-50476FF79425}\\InprocServer32";
        reg("HKLM\\Software\\Classes\\" + clsid, null, "REG_SZ", "C:\\windows\\system32\\mscoree.dll");
        reg("HKLM\\Software\\Classes\\Wow6432Node\\" + clsid, null, "REG_SZ", "C:\\windows\\syswow64\\mscoree.dll");
        // .NET would do this in the background, and expects Windows to come with a folder for the results.
        for (String bits : new String[] {"32", "64"}) reg("HKLM\\System\\CurrentControlSet\\Services\\clr_optimization_v4.0.30319_" + bits, "Start", "REG_DWORD", "4");
        Files.createDirectories(engine.file("prefix/drive_c/windows/assembly").toPath());
        for (int i = 0; i < USED.length; i++) {
            progress.step(R.string.step_speed, i * 100 / USED.length);
            precompile(String.format("%s, Version=%s.0.0.0, Culture=neutral, PublicKeyToken=%s", (Object[]) USED[i]));
        }
        progress.step(R.string.step_client, -1);
        if (needClient) {
            // Before each of its 100 files the installer ends UltraViewer, which does not run yet. Starting nothing instead saves minutes.
            ProcessBuilder b = engine.wine(dos(client), "/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART");
            b.environment().merge("WINEDLLOVERRIDES", ";taskkill.exe=d", String::concat);
            engine.run(20, b);
            if (!engine.file("prefix/" + Engine.CLIENT).exists()) throw new IOException("UltraViewer was not installed");
        }
        precompile(CLIENT_LIBRARY);
        engine.ready();
        Engine.delete(engine.file("downloads"));
    }

    /** Has .NET translate a library to machine code now, instead of again at every start. UltraViewer also works without. */
    private void precompile(String library) throws IOException, InterruptedException {
        engine.run(20, "C:\\windows\\Microsoft.NET\\Framework\\v4.0.30319\\ngen.exe", "install", library, "/NoDependencies", "/nologo");
    }

    private static String dos(File f) { return "Z:" + f.getPath().replace('/', '\\'); }

    private void reg(String key, String name, String type, String value) throws IOException, InterruptedException {
        int e = name == null ? engine.run(5, "reg", "add", key, "/ve", "/t", type, "/d", value, "/f") : engine.run(5, "reg", "add", key, "/v", name, "/t", type, "/d", value, "/f");
        if (e != 0) throw new IOException("Cannot write setting " + key);
    }

    /** The file name carries the version, so ask the download page for the current one. */
    private static String clientUrl() {
        try (InputStream in = open(PAGE + "download.html").getInputStream()) {
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            byte[] part = new byte[16384];
            for (int n; (n = in.read(part)) > 0 && b.size() < 4 << 20; ) b.write(part, 0, n);
            Matcher m = Pattern.compile("UltraViewer_setup_[0-9.]+_en\\.exe").matcher(new String(b.toByteArray(), StandardCharsets.UTF_8));
            if (m.find()) return PAGE + m.group();
        } catch (IOException e) { android.util.Log.w(Engine.TAG, "download page", e); }
        return PAGE + FALLBACK;
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000); c.setReadTimeout(30000);
        if (c.getResponseCode() != 200) throw new IOException("The server answered " + c.getResponseCode() + " for " + url);
        return c;
    }

    /** Files get their name only when they are complete. The checksum is null for UltraViewer, which changes with every version. */
    private void fetch(String url, File to, String sha256, int text) throws IOException {
        File part = new File(to.getPath() + ".part");
        MessageDigest sum;
        try { sum = MessageDigest.getInstance("SHA-256"); } catch (NoSuchAlgorithmException e) { throw new IOException(e); }
        HttpURLConnection c = open(url);
        long total = c.getContentLengthLong(), done = 0;
        progress.step(text, 0);
        try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(part)) {
            byte[] b = new byte[65536];
            int last = 0;
            for (int n; (n = in.read(b)) > 0; ) {
                out.write(b, 0, n);
                sum.update(b, 0, n);
                done += n;
                int percent = total > 0 ? (int) (done * 100 / total) : -1;
                if (percent != last) progress.step(text, last = percent);
            }
        } finally { c.disconnect(); }
        if (total > 0 && done != total) throw new IOException("Incomplete download of " + url);
        if (sha256 != null && !sha256.equals(String.format("%064x", new BigInteger(1, sum.digest())))) throw new IOException("Unexpected content: " + url);
        try (InputStream in = Files.newInputStream(part.toPath())) { if (in.read() != 'M' || in.read() != 'Z') throw new IOException("Not a program: " + url); }
        if (!part.renameTo(to)) throw new IOException("Cannot store " + to);
    }
}
