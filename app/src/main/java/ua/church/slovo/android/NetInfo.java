package ua.church.slovo.android;

import android.content.Context;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;

/// Wi-Fi самого телефона: сила сигналу, швидкість зв'язку, діапазон. Потік на телевізор іде через цей Wi-Fi: слабкий сигнал чи
/// 2,4 ГГц — головна причина «пари кадрів на секунду» й зависань; без цих цифр її не видно (власник, 09.12.2026: пінг до
/// телефона 0,2–1,8 с).
final class NetInfo {

    private NetInfo() { }

    private static WifiInfo info(Context c) {
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            WifiInfo i = wm == null ? null : wm.getConnectionInfo();
            return i == null || i.getNetworkId() == -1 && i.getRssi() <= -127 ? null : i;
        } catch (Exception e) {
            return null;
        }
    }

    /// Рівень сигналу, дБм (0 — Wi-Fi немає чи невідомо).
    static int rssi(Context c) {
        WifiInfo i = info(c);
        return i == null ? 0 : i.getRssi();
    }

    /// Чи сигнал слабкий: нижче −70 дБм, швидкість зв'язку до 30 Мбіт/с чи лише 2,4 ГГц (у залі це зазвичай перевантажено).
    static boolean weak(Context c) {
        WifiInfo i = info(c);
        if (i == null) return false;
        return i.getRssi() < -70 || i.getLinkSpeed() > 0 && i.getLinkSpeed() < 30;
    }

    /// Одним рядком: «−62 дБм · 72 Мбіт/с · 5 ГГц» (порожньо — Wi-Fi немає).
    static String wifi(Context c) {
        WifiInfo i = info(c);
        if (i == null) return "";
        int f = i.getFrequency();
        return i.getRssi() + " дБм · " + Math.max(0, i.getLinkSpeed()) + " Мбіт/с" + (f > 0 ? " · " + (f > 4900 ? "5 ГГц" : "2,4 ГГц") : "");
    }

    /// Оцінка словами для «Виводів».
    static String verdict(Context c) {
        WifiInfo i = info(c);
        if (i == null) return W.t("Wi-Fi не підключено");
        int r = i.getRssi();
        String quality = r >= -60 ? W.t("сигнал добрий") : r >= -70 ? W.t("сигнал середній") : W.t("сигнал слабкий");
        return quality + (i.getFrequency() > 0 && i.getFrequency() < 4900 ? " · " + W.t("діапазон 2,4 ГГц: частіше збої") : "");
    }
}
