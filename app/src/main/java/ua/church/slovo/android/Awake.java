package ua.church.slovo.android;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.PowerManager;

/// Не давати телефону присипляти Wi-Fi і процесор, поки хтось дивиться зал по мережі (Chromecast, AirPlay, NDI, RTSP,
/// сторінка зали, потік H.264).
///
/// Без цього Android, коли екран погас чи вікно не перше, переводить радіо Wi-Fi в економію: відповідь мережею
/// затримується на 0,2–2 с, телевізор отримує шматки потоку нерівно — «пара кадрів на секунду», зависання на пів хвилини,
/// відмови з'єднання (на телефоні власника 08–09.12.2026: пінг з Mac до телефона 215 → 1650 → 1780 мс). У «Слові» було
/// дозвіл WAKE_LOCK, але жодного замка. Замки тримаємо лише поки є глядачі — на батарею поза показом не діє.
final class Awake {

    private static PowerManager.WakeLock cpu;
    private static WifiManager.WifiLock wifi;
    private static final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private static Context app;

    private Awake() { }

    /// Службу «Показ триває» запущено — раз на 4 с дивимось, чи є глядачі (і коли вікно програми не перше, теж).
    static void start(Context context) {
        app = context.getApplicationContext();
        main.removeCallbacks(tick);
        main.post(tick);
    }

    /// Службу зупинено (програму закрито) — замки геть.
    static void stop() {
        main.removeCallbacks(tick);
        release();
    }

    private static final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (app == null) return;
            sync(app, watched());
            main.postDelayed(this, 4000);
        }
    };

    /// Хтось дивиться зал по мережі: приймач Chromecast/AirPlay/DLNA, NDI, RTSP, SRT, HTTP, HLS, сторінка зали.
    static boolean watched() { return !why().isEmpty(); }

    /// Хто саме (порожньо — ніхто); для стенда й звіту.
    static String why() {
        try {
            if (Ndi.on() && Ndi.connections > 0) return "NDI " + Ndi.connections;
            LiveStream l = LiveStream.current();
            if (l != null) {
                int n = l.rtspClients() + l.srtClients() + l.httpClients();
                if (n > 0) return "потік: клієнтів " + n;
                if (l.hlsWatched()) return "HLS";
            }
            for (Outputs.Device d : new java.util.ArrayList<>(Outputs.devices)) {
                if (d.session != null && d.connected) return "приймач " + d.kind + " " + d.host;
            }
            MainActivity a = MainActivity.self;
            int v = a == null ? 0 : Who.viewers(a);
            return v > 0 ? "глядачів " + v : "";
        } catch (Exception e) {
            return "";
        }
    }

    /// Є глядачі — тримати; немає — відпустити. Викликається раз на кілька секунд: замок із тайм-аутом поновлюється.
    static synchronized void sync(Context context, boolean watched) {
        Context c = context.getApplicationContext();
        try {
            if (!watched) {
                release();
                return;
            }
            if (cpu == null) {
                PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    cpu = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "slovo:show");
                    cpu.setReferenceCounted(false);
                }
            }
            if (cpu != null) cpu.acquire(30 * 60_000L);   // поновлюється кожні 3 с, поки є глядачі; сам не залишиться
            if (wifi == null) {
                WifiManager wm = (WifiManager) c.getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    // 29+: «мала затримка» (діє, коли екран увімкнено); раніше — «висока продуктивність».
                    wifi = wm.createWifiLock(Build.VERSION.SDK_INT >= 29 ? 4 : 3, "slovo:show");
                    wifi.setReferenceCounted(false);
                }
            }
            if (wifi != null && !wifi.isHeld()) wifi.acquire();
        } catch (Exception ignored) {
            // немає дозволу чи служби — показ іде й без замків
        }
    }

    static synchronized void release() {
        try {
            if (cpu != null && cpu.isHeld()) cpu.release();
            if (wifi != null && wifi.isHeld()) wifi.release();
        } catch (Exception ignored) { }
    }

    /// Для стенда й звіту: що тримаємо.
    static synchronized String state() {
        return (cpu != null && cpu.isHeld() ? "ЦП" : "") + (wifi != null && wifi.isHeld() ? (cpu != null && cpu.isHeld() ? " + " : "") + "Wi-Fi" : "");
    }
}
