package com.cleanvoice.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * Keeps playback (with all the cleaning) running while the screen is off or the app is in the
 * background: a foreground media service, a partial wake lock while playing, and a notification
 * with Play/Pause and Stop.
 */
public class PlaybackService extends Service {

    static final String ACTION_START = "com.cleanvoice.player.START";
    static final String ACTION_TOGGLE = "com.cleanvoice.player.TOGGLE";
    static final String ACTION_STOP = "com.cleanvoice.player.STOP";

    private static final String CHANNEL = "playback";
    private static final int NOTIFICATION_ID = 1;

    private AudioEngine engine;
    private PowerManager.WakeLock wakeLock;
    private boolean foreground;

    /** Starts (or updates) the service from the activity when playback begins. */
    static void start(Context ctx) {
        Intent i = new Intent(ctx, PlaybackService.class).setAction(ACTION_START);
        try {
            ctx.startForegroundService(i);
        } catch (Exception ignored) {
            // e.g. background start not allowed; playback still works while the app is open
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        engine = AudioEngine.get(this);
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CleanVoice:playback");
        wakeLock.setReferenceCounted(false);
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, getString(R.string.notif_channel),
                NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
        engine.setStateWatcher(this::refresh);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        goForeground(); // must happen quickly after startForegroundService
        if (ACTION_TOGGLE.equals(action)) {
            if (engine.isPlaying()) engine.pause(); else engine.play();
        } else if (ACTION_STOP.equals(action)) {
            engine.stop();
            shutDown();
            return START_NOT_STICKY;
        }
        refresh();
        return START_NOT_STICKY;
    }

    private void goForeground() {
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
        foreground = true;
    }

    /** Called on the main thread whenever play/pause/stop changes. */
    private void refresh() {
        if (engine.isFinished() && !engine.isPlaying()) {
            shutDown();
            return;
        }
        if (engine.isPlaying()) {
            wakeLock.acquire(6 * 60 * 60 * 1000L); // auto-release after 6 h as a safety net
        } else if (wakeLock.isHeld()) {
            wakeLock.release();
        }
        if (foreground) getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, buildNotification());
    }

    private Notification buildNotification() {
        boolean playing = engine.isPlaying();
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent toggle = PendingIntent.getService(this, 1,
                new Intent(this, PlaybackService.class).setAction(ACTION_TOGGLE),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop = PendingIntent.getService(this, 2,
                new Intent(this, PlaybackService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Action toggleAction = new Notification.Action.Builder(
                Icon.createWithResource(this, playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play),
                getString(playing ? R.string.pause : R.string.play), toggle).build();
        Notification.Action stopAction = new Notification.Action.Builder(
                Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                getString(R.string.stop), stop).build();

        String name = engine.getDisplayName();
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_wave)
                .setContentTitle(name == null || name.isEmpty() ? getString(R.string.app_name) : name)
                .setContentText(getString(playing ? R.string.notif_playing : R.string.notif_paused))
                .setContentIntent(open)
                .setOngoing(playing)
                .setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_TRANSPORT)
                .addAction(toggleAction)
                .addAction(stopAction)
                .setStyle(new Notification.MediaStyle().setShowActionsInCompactView(0, 1))
                .build();
    }

    private void shutDown() {
        if (wakeLock.isHeld()) wakeLock.release();
        if (foreground) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            foreground = false;
        }
        stopSelf();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // App swiped away from recents: keep playing if it is playing, otherwise clean up.
        if (!engine.isPlaying()) {
            engine.stop();
            shutDown();
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        engine.setStateWatcher(null);
        if (wakeLock.isHeld()) wakeLock.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
