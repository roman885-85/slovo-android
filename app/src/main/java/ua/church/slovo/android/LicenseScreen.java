package ua.church.slovo.android;

import android.app.Dialog;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/// Ліцензійна угода: показується один раз при першому запуску, і поки людина
/// не погодиться, програмою користуватись не можна. Перечитати її можна в
/// «Налаштування» → «Про програму».
///
/// Текст — чотирма мовами в assets/license_*.txt. Нова редакція угоди
/// (`VERSION` більший за прийнятий) покаже її знову.
final class LicenseScreen {

    /// Номер редакції угоди. Змінили текст по суті — збільшити.
    static final int VERSION = 1;

    private LicenseScreen() { }

    static String text(MainActivity a) {
        String body;
        try (InputStream in = a.getAssets().open("license_" + W.code() + ".txt")) {
            body = new String(ModuleReaders.readAll(in), StandardCharsets.UTF_8);
        } catch (Exception e) {
            body = "license_" + W.code() + ".txt";
        }
        // Примітки сторонніх бібліотек, що є в цій збірці: NDI велить класти свій файл у кожну поставку,
        // MPL 2.0 (libsrt) — текст ліцензії поруч із програмою.
        for (String notice : new String[] {"ndi_licenses.txt", "srt_license.txt", "quickjs_license.txt", "jmuxer_license.txt", "webrtc_license.txt"}) {
            try (InputStream in = a.getAssets().open(notice)) {
                body = body.trim() + "\n\n— — —\n\n" + new String(ModuleReaders.readAll(in), StandardCharsets.UTF_8).trim();
            } catch (Exception none) {
                // цієї бібліотеки в збірці немає
            }
        }
        return body.trim();
    }

    /// `first` — перший запуск: вікно не закрити, поки не вибрано «Приймаю» або «Не приймаю».
    static void show(MainActivity a, boolean first) {
        Dialog d = new Dialog(a, R.style.Theme_Slovo_Page);
        d.setCancelable(!first);
        LinearLayout root = Ui.col(a);
        root.setBackgroundColor(Ui.BG);
        root.setFitsSystemWindows(true);

        LinearLayout head = Ui.row(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Ui.dp(18), Ui.dp(12), Ui.dp(10), Ui.dp(6));
        TextView title = Ui.label(a, W.t("Ліцензійна угода"), 21, Ui.TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(title, Ui.lp(0, Ui.WRAP, 1));
        root.addView(head);

        TextView body = Ui.label(a, text(a), 14.5f, 0xFFD5DBE6);
        body.setLineSpacing(Ui.dp(3), 1f);
        body.setPadding(Ui.dp(18), Ui.dp(6), Ui.dp(18), Ui.dp(16));
        body.setTextIsSelectable(!first);
        ScrollView scroll = new ScrollView(a);
        scroll.addView(body);

        if (first) {
            // Мову можна вибрати ще до згоди — щоб угоду читали своєю мовою.
            LinearLayout langs = Ui.row(a);
            langs.setPadding(Ui.dp(14), 0, Ui.dp(14), Ui.dp(4));
            TextView[] buttons = new TextView[W.CODES.length];
            Runnable[] paint = new Runnable[1];
            for (int i = 0; i < W.CODES.length; i++) {
                int index = i;
                buttons[i] = Ui.button(a, W.NAMES[i], Ui.CARD2, () -> {
                    Prefs.put("lang", W.CODES[index]);
                    W.init();
                    title.setText(W.t("Ліцензійна угода"));
                    body.setText(text(a));
                    scroll.scrollTo(0, 0);
                    paint[0].run();
                });
                Ui.fit(buttons[i], 13);
                buttons[i].setPadding(0, 0, 0, 0);
                langs.addView(buttons[i], Ui.lp(0, Ui.dp(40), 1, 3));
            }
            LinearLayout actions = Ui.row(a);
            actions.setPadding(Ui.dp(14), Ui.dp(8), Ui.dp(14), Ui.dp(12));
            TextView no = Ui.button(a, "", Ui.CARD2, () -> {
                d.dismiss();
                a.finish();
            });
            TextView yes = Ui.primary(a, R.drawable.ic_check, "", () -> {
                Prefs.put("licenseAccepted", VERSION);
                Prefs.put("licenseAcceptedAt", System.currentTimeMillis());
                d.dismiss();
                a.relanguage();
            });
            actions.addView(no, Ui.lp(0, Ui.dp(52), 1, 4));
            actions.addView(yes, Ui.lp(0, Ui.dp(52), 1.4f, 4));
            paint[0] = () -> {
                for (int i = 0; i < buttons.length; i++) {
                    boolean on = i == W.lang;
                    buttons[i].setBackground(Ui.ripple(on ? Ui.outlined(Ui.SELECT, Ui.ACCENT, 12) : Ui.round(Ui.CARD2, 12), 12));
                    buttons[i].setTextColor(on ? Ui.TEXT : Ui.DIM);
                }
                no.setText(W.t("Не приймаю"));
                Ui.setText(yes, W.t("Приймаю"));
            };
            paint[0].run();
            root.addView(langs);
            root.addView(scroll, Ui.lp(Ui.FILL, 0, 1));
            root.addView(actions);
        } else {
            root.addView(scroll, Ui.lp(Ui.FILL, 0, 1));
            TextView ok = Ui.button(a, W.t("Гаразд"), Ui.CARD2, d::dismiss);
            root.addView(ok, Ui.lp(Ui.FILL, Ui.dp(50), 0, 14, 8, 14, 12));
        }
        d.setContentView(root);
        Window w = d.getWindow();
        if (w != null) w.setLayout(Ui.FILL, Ui.FILL);
        d.show();
    }
}
