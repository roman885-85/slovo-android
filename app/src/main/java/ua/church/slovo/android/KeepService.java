package ua.church.slovo.android;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

/// Тримає програму живою, поки вона показує: зовнішній екран, сторінка зали
/// й трансляція на Chromecast не мусять гаснути, коли оператор на хвилину
/// відкрив іншу програму. Android за це вимагає постійного сповіщення.
public final class KeepService extends Service {

    private static final String CHANNEL = "show";
    /// Служба оголошена й «проекцією» (звук програми для потоку й NDI).
    private static boolean projecting;

    static void start(Context c) {
        try {
            Intent i = new Intent(c, KeepService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
        } catch (Exception ignored) {
            // Android не дав запустити службу з тла — показ працює й без неї, поки вікно відкрите
        }
    }

    /// Користувач дозволив звук програми для потоку й NDI: Android вимагає, щоб служба
    /// оголосила себе ще й «проекцією» до того, як програма візьме дозвіл (MediaProjection).
    static void startProjection(Context c) {
        try {
            Intent i = new Intent(c, KeepService.class).putExtra("projection", true);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
        } catch (Exception e) {
            SoundTap.failed(W.t("Android не дав запустити службу для звуку: ") + e.getMessage());
        }
    }

    static void stop(Context c) {
        try { c.stopService(new Intent(c, KeepService.class)); } catch (Exception ignored) { }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, W.t("Показ"), NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags2 = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        b.setContentTitle(W.t("Слово"))
            .setContentText(W.t("Показ триває"))
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, open, flags2));
        boolean projection = intent != null && intent.getBooleanExtra("projection", false);
        if (projection) projecting = true;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                int types = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK;
                if (projecting) types |= android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
                startForeground(1, b.build(), types);
            } else {
                startForeground(1, b.build());
            }
        } catch (Exception denied) {
            if (projection) {
                projecting = false;
                SoundTap.failed(W.t("Android не дав службі взяти звук: ") + denied.getMessage());
                return START_NOT_STICKY;
            }
            stopSelf();
        }
        if (projection) SoundTap.begin(this);
        Awake.start(this);
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        Awake.stop();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
