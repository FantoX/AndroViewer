package org.androviewer.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.media.projection.MediaProjectionManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

/** Keeps UltraViewer reachable while the app is in the background, and always shows that it is running. */
public final class KeepAlive extends Service {
    private static final String QUIET = "running", LOUD = "asking", STOP = "stop", REFUSE = "refuse", END = "end", GRANT = "grant", ANSWER = "answer";
    private static final int RUNNING_ID = 1, ASKING_ID = 2;
    private static KeepAlive service;

    private PowerManager.WakeLock awake;
    private ConnectivityManager.NetworkCallback network;
    private SideTab tab;
    private final Runnable moved = () -> tab.update();

    static void start(Context c) { if (service == null) c.startForegroundService(new Intent(c, KeepAlive.class)); else refresh(); }
    static void stop(Context c) { c.stopService(new Intent(c, KeepAlive.class)); }
    /** Passes on Android's own permission to capture the screen. */
    static void share(Context c, int answer, Intent grant) { c.startForegroundService(new Intent(c, KeepAlive.class).putExtra(ANSWER, answer).putExtra(GRANT, grant)); }
    static void refresh() { if (service != null) { Engine.get(service).pace(); service.show(Share.get(service).capturing()); service.tab.update(); } }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        service = this;
        NotificationManager m = getSystemService(NotificationManager.class);
        NotificationChannel quiet = new NotificationChannel(QUIET, getString(R.string.channel_running), NotificationManager.IMPORTANCE_LOW);
        quiet.setShowBadge(false);
        m.createNotificationChannel(quiet);
        m.createNotificationChannel(new NotificationChannel(LOUD, getString(R.string.channel_asking), NotificationManager.IMPORTANCE_HIGH));
        awake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AndroViewer:connection");
        awake.setReferenceCounted(false);
        network = new ConnectivityManager.NetworkCallback() {
            @Override public void onLinkPropertiesChanged(Network n, LinkProperties p) { Engine.get(KeepAlive.this).network(); }
        };
        getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(network);
        tab = new SideTab(this);
        Engine.get(this).watch(moved);
    }

    @Override public void onConfigurationChanged(Configuration c) { tab.turned(); }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        String what = i == null ? null : i.getAction();
        if (STOP.equals(what)) { Engine.get(this).stop(); return START_NOT_STICKY; }
        if (REFUSE.equals(what)) Share.get(this).refuse();
        if (END.equals(what)) Share.get(this).disconnect(null);
        Intent grant = i == null ? null : i.getParcelableExtra(GRANT);
        show(grant != null || Share.get(this).capturing());
        if (grant != null) {
            try { Share.get(this).begin(getSystemService(MediaProjectionManager.class).getMediaProjection(i.getIntExtra(ANSWER, 0), grant)); }
            catch (RuntimeException e) { Log.e(Engine.TAG, "screen capture", e); Share.get(this).refuse(); }
        }
        if (!awake.isHeld()) awake.acquire();
        return START_NOT_STICKY;
    }

    private void show(boolean projection) {
        Share share = Share.get(this);
        Share.State s = share.state();
        boolean on = s == Share.State.ON, installing = Engine.get(this).state() == Engine.State.SETTING_UP;
        Notification.Builder b = new Notification.Builder(this, QUIET).setGroup(QUIET).setSmallIcon(R.drawable.ic_phone).setColor(getColor(R.color.line)).setOngoing(true).setShowWhen(false)
            .setContentIntent(open()).setContentTitle(getText(on ? R.string.note_shared : installing ? R.string.note_installing : R.string.note_running))
            .setContentText(on && !share.people().isEmpty() ? getString(R.string.note_shared_with, Ui.names(share.people())) : getText(on ? R.string.note_shared_help : installing ? Engine.get(this).step() : R.string.note_running_help));
        if (!installing) b.addAction(on ? action(share.people().size() > 1 ? R.string.disconnect_all : R.string.disconnect, END) : action(R.string.close_client, STOP));
        else b.setProgress(100, Math.max(0, Engine.get(this).percent()), Engine.get(this).percent() < 0);
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        if (Build.VERSION.SDK_INT >= 34) startForeground(RUNNING_ID, b.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE | (projection ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION : 0));
        else if (Build.VERSION.SDK_INT >= 29) startForeground(RUNNING_ID, b.build(), projection ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION : ServiceInfo.FOREGROUND_SERVICE_TYPE_NONE);
        else startForeground(RUNNING_ID, b.build());

        // Each is a group of its own, or newer Android versions put them together under an empty heading.
        NotificationManager m = getSystemService(NotificationManager.class);
        boolean asks = s == Share.State.ASKING;
        if (!asks && !share.tried() || MainActivity.open) { m.cancel(ASKING_ID); return; }
        b = new Notification.Builder(this, LOUD).setGroup(LOUD).setSmallIcon(R.drawable.ic_phone).setColor(getColor(R.color.line)).setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC);      // while the screen is shared, Android 15 hides what private ones say
        if (asks) b.setCategory(Notification.CATEGORY_CALL).setContentTitle(Ui.question(this)).setContentText(getText(share.lost() ? R.string.lost_short : R.string.ask_short)).setContentIntent(open())
            .addAction(new Notification.Action.Builder(null, getText(R.string.ask_review), open()).build()).addAction(action(R.string.ask_refuse, REFUSE));
        else b.setContentTitle(getText(R.string.tried_title)).setContentText(getText(R.string.tried_short)).setContentIntent(PendingIntent.getActivity(this, 0, MainActivity.access(this), PendingIntent.FLAG_IMMUTABLE));
        m.notify(ASKING_ID, b.build());
    }

    private PendingIntent open() { return PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE); }
    private Notification.Action action(int label, String what) {
        return new Notification.Action.Builder(null, getText(label), PendingIntent.getService(this, 0, new Intent(this, KeepAlive.class).setAction(what), PendingIntent.FLAG_IMMUTABLE)).build();
    }

    @Override public void onDestroy() {
        service = null;
        Engine.get(this).unwatch(moved);
        tab.hide();
        getSystemService(ConnectivityManager.class).unregisterNetworkCallback(network);
        if (awake.isHeld()) awake.release();
        getSystemService(NotificationManager.class).cancel(ASKING_ID);
    }
}
