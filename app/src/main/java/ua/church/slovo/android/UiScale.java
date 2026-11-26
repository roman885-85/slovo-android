package ua.church.slovo.android;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.util.DisplayMetrics;

/// Масштаб інтерфейсу: щоб програмою було однаково зручно користуватися на
/// телефоні й планшеті з будь-якою щільністю та роздільністю екрана.
///
/// «Авто» дивиться на сам пристрій:
///  • вузький екран (менше 350 dp — маленькі телефони, великий системний
///    масштаб) — зменшуємо, щоб усі кнопки вмістилися в ряд;
///  • пристрій завбільшки з планшет, який Android через малу роздільність
///    вважає телефоном (1280×720, 1024×600), — зменшуємо, щоб увімкнулась
///    розкладка планшета з передпоказом і залом збоку;
///  • решта — як є.
/// Якщо «Авто» вгадало погано, масштаб вибирається вручну у відсотках
/// («Налаштування» → «Масштаб інтерфейсу») — це та сама щільність (dpi), лише
/// для однієї нашої програми.
final class UiScale {

    /// Що можна вибрати, %; 0 — «Авто».
    static final int[] CHOICES = {0, 60, 70, 80, 90, 100, 115, 130, 150, 175, 200};
    /// Системний «великий шрифт» понад це не множимо: у програми є свій масштаб, а ряди кнопок розсипаються.
    private static final float MAX_FONT = 1.3f;

    private UiScale() { }

    static float effective(Context base) {
        Prefs.init(base);
        int chosen = Prefs.i("uiScale", 0);
        return chosen > 0 ? chosen / 100f : auto(base);
    }

    static float auto(Context base) {
        Resources res = base.getApplicationContext().getResources();
        Configuration config = res.getConfiguration();
        DisplayMetrics metrics = res.getDisplayMetrics();
        float shortInches = Math.min(metrics.widthPixels / Math.max(1f, metrics.xdpi), metrics.heightPixels / Math.max(1f, metrics.ydpi));
        int sw = config.smallestScreenWidthDp;
        if (sw <= 0) return 1f;
        boolean large = (config.screenLayout & Configuration.SCREENLAYOUT_SIZE_MASK) >= Configuration.SCREENLAYOUT_SIZE_LARGE;
        if ((large || shortInches >= 4.3f) && sw < 640) return Math.max(0.6f, sw / 640f);
        if (sw < 350) return Math.max(0.7f, sw / 360f);
        return 1f;
    }

    /// Щільність, з якою зараз малюється програма, dpi.
    static int dpi(Context base) {
        return Math.round(base.getApplicationContext().getResources().getConfiguration().densityDpi * effective(base));
    }

    /// Поправка до конфігурації вікна: щільність, розміри в dp і стеля для
    /// системного масштабу шрифту. `null` — нічого міняти не треба.
    static Configuration override(Context base) {
        float scale = effective(base);
        Configuration current = base.getResources().getConfiguration();
        boolean sameScale = Math.abs(scale - 1f) < 0.01f;
        if (sameScale && current.fontScale <= MAX_FONT) return null;
        Configuration change = new Configuration();
        change.fontScale = Math.min(current.fontScale, MAX_FONT);
        if (!sameScale) {
            change.densityDpi = Math.round(current.densityDpi * scale);
            change.smallestScreenWidthDp = Math.round(current.smallestScreenWidthDp / scale);
            change.screenWidthDp = Math.round(current.screenWidthDp / scale);
            change.screenHeightDp = Math.round(current.screenHeightDp / scale);
        }
        return change;
    }
}
