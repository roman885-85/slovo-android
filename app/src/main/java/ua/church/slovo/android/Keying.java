package ua.church.slovo.android;

import android.content.Context;

/// «Без фону» — окремо для кожного виводу.
///
/// Без фону лишається те, що показують: текст слайда, титри, указка, картинка
/// чи сторінка презентації, відео. Тло слайда (картинка, колір, градієнт) і тло
/// порожнього екрана прибираються.
///
/// Де формат уміє прозорість — там справді прозоро: NDI (UYVA) і сторінка зали в
/// браузері (джерело «Браузер» в OBS чи vMix). Де не вміє (екран по кабелю, H.264:
/// RTSP, SRT, HLS, RTMP, MPEG-TS; кадри JPEG і MJPEG) — замість фону рівний колір,
/// який програма трансляції прибирає фільтром: чорний — «Luma Key», зелений чи
/// синій — «Chroma Key». Це не обмеження «Слова»: у H.264 і JPEG немає каналу прозорості.
final class Keying {

    private Keying() { }

    /// Зал: екран по кабелю, Miracast, зал на весь екран, монітор у вікні програми.
    static final String HALL = "hallNoBg";
    /// NDI, основне джерело (друге, «… Key», — завжди без фону).
    static final String NDI = "ndiNoBg";
    /// Потік H.264: RTSP, SRT, HLS, HTTP, UDP, ефір RTMP і приймачі «Потоком зали» — кодер один на всіх.
    static final String LIVE = "liveNoBg";
    /// Сторінка зали в браузері.
    static final String WEB = "webNoBg";
    /// Кадри JPEG і MJPEG (/frame.jpg, /stream.mjpg, приймачі «Кадри й відео»).
    static final String FRAMES = "framesNoBg";

    static boolean on(String which) { return Prefs.b(which, false); }

    /// Кольори замість прозорого: чорний — для «Luma Key», зелений і синій — для «Chroma Key».
    static final int[] COLORS = {0xFF000000, 0xFF00FF00, 0xFF0000FF};
    static final String[] COLOR_NAMES = {"Чорний (Luma Key)", "Зелений (Chroma Key)", "Синій (Chroma Key)"};

    static int color() {
        int c = Prefs.i("keyColor", COLORS[0]);
        for (int k : COLORS) if (k == c) return c;
        return COLORS[0];
    }

    static String colorName() {
        int c = color();
        for (int i = 0; i < COLORS.length; i++) if (COLORS[i] == c) return W.t(COLOR_NAMES[i]);
        return W.t(COLOR_NAMES[0]);
    }

    /// Увімкнути чи вимкнути «Без фону» для виводу й одразу застосувати. Лише з головного потоку.
    static void set(Context context, String which, boolean on) {
        Prefs.put(which, on);
        apply(context, which);
    }

    /// Застосувати змінене налаштування (`which`) — лише тому виводу, якого воно стосується.
    static void apply(Context context, String which) {
        switch (which) {
            case NDI:
                if (Ndi.on()) Ndi.restart(context);
                break;
            case HALL:
            case LIVE:
                // Кадр без фону для екранів і кодера дає «програма» (другий невидимий екран);
                // без неї кожен зал малює сам — йому досить перемалювати слайд.
                Program.apply(context);
                HallLayout.applyKeyed();
                break;
            default:
                break;
        }
        // Новий номер стану зали: кадри для мережі, сторінка зали й NDI беруть кадр наново.
        Stage.changed();
    }

    /// Вибрати колір замість прозорого.
    static void setColor(Context context, int color) {
        Prefs.put("keyColor", color);
        Program.apply(context);
        HallLayout.applyKeyed();
        Stage.changed();
    }

    /// Стисло для звіту про стан: які виводи без фону.
    static String summary() {
        StringBuilder b = new StringBuilder();
        String[][] all = {{HALL, "зал"}, {NDI, "NDI"}, {LIVE, "потік H.264"}, {WEB, "сторінка"}, {FRAMES, "кадри"}};
        for (String[] o : all) {
            if (!on(o[0])) continue;
            if (b.length() > 0) b.append(", ");
            b.append(o[1]);
        }
        return b.length() == 0 ? "ні" : b + " (колір замість прозорого: " + String.format(java.util.Locale.ROOT, "#%06X", color() & 0xFFFFFF) + ")";
    }
}
