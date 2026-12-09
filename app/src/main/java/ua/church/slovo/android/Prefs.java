package ua.church.slovo.android;

import android.content.Context;
import android.content.SharedPreferences;

/// Налаштування програми: одне сховище, короткі звертання.
///
/// Усе, що людина вибрала (мова, вигляд слайдів, виводи, мова розпізнавання),
/// лягає сюди одразу й повертається після перезапуску.
final class Prefs {

    private static SharedPreferences p;

    private Prefs() { }

    static void init(Context context) {
        if (p == null) p = context.getApplicationContext().getSharedPreferences("slovo", Context.MODE_PRIVATE);
    }

    static boolean has(String key) { return p.contains(key); }
    static String s(String key, String fallback) { return p.getString(key, fallback); }
    static int i(String key, int fallback) { return p.getInt(key, fallback); }
    static boolean b(String key, boolean fallback) { return p.getBoolean(key, fallback); }
    static long l(String key, long fallback) { return p.getLong(key, fallback); }

    static void put(String key, String value) { p.edit().putString(key, value).apply(); }
    static void put(String key, int value) { p.edit().putInt(key, value).apply(); }
    static void put(String key, boolean value) { p.edit().putBoolean(key, value).apply(); }
    static void put(String key, long value) { p.edit().putLong(key, value).apply(); }
    static void remove(String key) { p.edit().remove(key).apply(); }
}
