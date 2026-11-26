package ua.church.slovo.android;

import android.app.Activity;
import android.app.Presentation;
import android.content.Context;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.view.Display;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;

/// Зовнішні екрани: HDMI, USB-C (DisplayPort Alt Mode, Samsung DeX), MHL,
/// бездротовий екран (Miracast).
///
/// Android показує їх однаково — як другий екран. Щойно такий з'являється,
/// програма пропонує вивести на нього зал (налаштування «Екран по кабелю»):
/// люди бачать зал на весь екран, а оператор на своєму — вікно керування.
/// Можна й відмовитись — тоді Android просто дублює екран телефона.
///
/// Що саме показує екран: копію кадру «програми» з відеокарти (той самий кадр,
/// що йде в NDI й потік), а без неї — свій зал.
final class Displays implements DisplayManager.DisplayListener {

    private final Activity activity;
    private final DisplayManager manager;
    private final HashMap<Integer, HallPresentation> open = new HashMap<>();
    /// Екрани, про які вже спитали за цей запуск (щоб не питати при кожній події).
    private final HashSet<Integer> asked = new HashSet<>();
    /// Кого сповістити, коли екрани змінились (вкладка «Виводи»).
    Runnable onChange;

    Displays(Activity a) {
        activity = a;
        manager = (DisplayManager) a.getSystemService(Context.DISPLAY_SERVICE);
    }

    void start() {
        manager.registerDisplayListener(this, null);
        cached = null;
        sync();
    }

    void stop() {
        manager.unregisterDisplayListener(this);
        for (HallPresentation p : new ArrayList<>(open.values())) {
            try { p.dismiss(); } catch (Exception ignored) { }
        }
        open.clear();
    }

    /// Зовнішні екрани, придатні для показу. Перелік тримаємо, поки Android не скаже, що екрани змінились:
    /// кожен запит — виклик системи (binder), і коли та зайнята (саме створює невидимий екран «програми»),
    /// головний потік чекав її секундами (стенд 26.11: «головний потік завис > 3 с» на getDisplayIds).
    Display[] list() {
        Display[] d = cached;
        if (d == null) cached = d = manager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        return d;
    }

    private Display[] cached;

    boolean showing(Display d) { return open.containsKey(d.getDisplayId()); }

    /// Відкрити зал на нових екранах і закрити на зниклих.
    void sync() {
        boolean on = Prefs.b("externalDisplay", true);
        // Кадр зали — у пропорціях зовнішнього екрана (16:10 проектора, 4:3 телевізора).
        Program.apply(activity);
        HashSet<Integer> seen = new HashSet<>();
        for (Display d : list()) {
            int id = d.getDisplayId();
            seen.add(id);
            offer(d);
            if (!on || open.containsKey(id)) continue;
            try {
                HallPresentation p = new HallPresentation(activity, d);
                p.show();
                open.put(id, p);
            } catch (Exception e) {
                // Екран зник, поки відкривали, — прийде ще одна подія.
            }
        }
        for (Integer id : new ArrayList<>(open.keySet())) {
            if (on && seen.contains(id)) continue;
            HallPresentation p = open.remove(id);
            try { if (p != null) p.dismiss(); } catch (Exception ignored) { }
        }
        asked.retainAll(seen);
        if (onChange != null) onChange.run();
    }

    /// Новий екран — запропонувати вивести на нього зал (або сказати, що вже виведено).
    private void offer(Display d) {
        int id = d.getDisplayId();
        if (asked.contains(id) || !Prefs.b("externalAsk", true) || activity.isFinishing()) return;
        asked.add(id);
        boolean on = Prefs.b("externalDisplay", true);
        String name = describe(d);
        String title = on ? W.f("Зал виведено на екран «%s»", name) : W.f("Підключено екран «%s»", name);
        String[] items = on
            ? new String[] {W.t("Гаразд, показувати зал"), W.t("Ні, дублювати екран телефона"), W.t("Показувати й більше не питати")}
            : new String[] {W.t("Показувати на ньому зал"), W.t("Ні, хай дублює екран телефона"), W.t("Не питати про нові екрани")};
        Ui.menu(activity, title, items, which -> {
            if (which == 0) {
                set(true);
            } else if (which == 1) {
                set(false);
            } else {
                Prefs.put("externalAsk", false);
                if (on) set(true);
            }
        });
    }

    /// Налаштування «Показувати зал на зовнішньому екрані».
    void set(boolean on) {
        Prefs.put("externalDisplay", on);
        sync();
    }

    @SuppressWarnings("deprecation")
    static String describe(Display d) {
        Point size = new Point();
        d.getRealSize(size);
        return d.getName() + " · " + size.x + "×" + size.y;
    }

    @Override
    public void onDisplayAdded(int id) {
        cached = null;
        sync();
    }

    @Override
    public void onDisplayRemoved(int id) {
        cached = null;
        sync();
    }

    @Override
    public void onDisplayChanged(int id) {
        cached = null;
        Program.apply(activity);
        if (onChange != null) onChange.run();
    }

    /// Зал на зовнішньому екрані.
    static final class HallPresentation extends Presentation {
        HallPresentation(Context outer, Display display) { super(outer, display); }

        @Override
        protected void onCreate(Bundle state) {
            super.onCreate(state);
            setCancelable(false);
            setContentView(Program.get() != null ? new Program.Screen(getContext()) : new HallLayout(getContext(), HallLayout.EXTERNAL));
        }
    }
}
