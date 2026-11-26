package ua.church.slovo.android;

import android.app.Dialog;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/// Вікно «Модулі»: переклади, пісенники й фони — з GitHub, з файла, оновлення.
///
/// Список у мережі — каталог ресурсів «Слова» (той самий, що в програмі для
/// комп'ютера). Біля встановленого видно «встановлено» або «є оновлення»;
/// дотик ставить, оновлює чи пропонує вилучити. «Оновити все» — одним разом.
final class ModulesScreen {

    private final MainActivity a;
    private Dialog dialog;
    private TextView status, updateAll;
    private final TextView[] tabs = new TextView[4];
    private int tab;
    private String language = "";
    private List<Modules.Item> catalog = new ArrayList<>();
    private boolean busy;

    /// Рядок списку: ресурс каталогу або встановлений модуль (вкладка «Встановлені»).
    private static final class Row {
        Modules.Item item;
        Library.Module module;
    }

    private final Ui.Rows<Row> rows = new Ui.Rows<Row>() {
        @Override
        String title(Row r) { return r.item != null ? r.item.title : r.module.name; }

        @Override
        String sub(Row r) {
            if (r.item == null) {
                String kind = Library.BIBLE.equals(r.module.kind) ? W.t("переклад") : W.t("пісенник");
                return kind + " · " + source(r.module.source);
            }
            Modules.Item it = r.item;
            String state = Modules.hasUpdate(it) ? W.t("є оновлення") : Modules.installed(it) ? W.t("встановлено") : "";
            String size = it.size > 0 ? String.format(Locale.ROOT, "%.1f МБ", it.size / 1048576.0) : "";
            return join(it.language.isEmpty() ? "" : it.language, it.subtitle, size, state);
        }

        @Override
        String badge(Row r) {
            if (r.item == null) return Library.BIBLE.equals(r.module.kind) ? "✝" : "♪";
            return Modules.hasUpdate(r.item) ? "↻" : Modules.installed(r.item) ? "✓" : "↓";
        }

        @Override
        int color(Row r) {
            if (r.item == null) return Ui.TEXT;
            return Modules.hasUpdate(r.item) ? Ui.WARN : Modules.installed(r.item) ? 0xFF6FE3A1 : Ui.TEXT;
        }
    };

    private ModulesScreen(MainActivity activity) { a = activity; }

    static void open(MainActivity a) { new ModulesScreen(a).show(); }

    private static String join(String... parts) {
        StringBuilder out = new StringBuilder();
        for (String p : parts) {
            if (p == null || p.isEmpty()) continue;
            if (out.length() > 0) out.append(" · ");
            out.append(p);
        }
        return out.toString();
    }

    private static String source(String s) {
        switch (s == null ? "" : s) {
            case "github": return "GitHub";
            case "bundled": return W.t("з пакета програми");
            case "file": return W.t("з файла");
            default: return s == null ? "" : s;
        }
    }

    private void show() {
        LinearLayout root = Ui.col(a);
        root.setBackgroundColor(Ui.BG);
        LinearLayout tabRow = Ui.row(a);
        String[] names = {W.t("Переклади"), W.t("Пісенники"), W.t("Фони"), W.t("Встановлені")};
        for (int i = 0; i < 4; i++) {
            int index = i;
            tabs[i] = Ui.button(a, names[i], Ui.CARD, () -> {
                tab = index;
                fill();
            });
            tabs[i].setTextSize(13);
            tabs[i].setPadding(Ui.dp(4), 0, Ui.dp(4), 0);
            tabRow.addView(tabs[i], Ui.lp(0, Ui.dp(42), 1, 3));
        }
        tabRow.setPadding(Ui.dp(7), 0, Ui.dp(7), 0);
        LinearLayout tools = Ui.row(a);
        tools.setPadding(Ui.dp(7), 0, Ui.dp(7), 0);
        tools.addView(Ui.button(a, R.drawable.ic_language, W.t("Мова: усі"), Ui.CARD2, null), Ui.lp(0, Ui.dp(44), 1, 3));
        TextView langBtn = (TextView) tools.getChildAt(0);
        langBtn.setOnClickListener(v -> pickLanguage(langBtn));
        updateAll = Ui.button(a, R.drawable.ic_refresh, W.t("Оновити все"), Ui.CARD2, this::updateEverything);
        tools.addView(updateAll, Ui.lp(0, Ui.dp(44), 1.2f, 3));
        tools.addView(Ui.button(a, R.drawable.ic_folder, W.t("З файла…"), Ui.CARD2, this::fromFile), Ui.lp(0, Ui.dp(44), 1, 3));
        status = Ui.label(a, "", 13, Ui.DIM);
        status.setPadding(Ui.dp(12), Ui.dp(6), Ui.dp(12), Ui.dp(6));
        ListView list = Ui.list(a, rows);
        list.setOnItemClickListener((p, v, i, id) -> tap(rows.items.get(i)));
        root.addView(tabRow);
        root.addView(tools);
        root.addView(status);
        root.addView(list, Ui.lp(Ui.FILL, 0, 1));
        dialog = Ui.page(a, W.t("Модулі"), root);
        dialog.setOnDismissListener(d -> {
            a.bible.reload();
            a.songs.reload();
        });
        catalog = Modules.cachedCatalog();
        fill();
        refreshCatalog();
    }

    private void refreshCatalog() {
        say(W.t("Читаю каталог з GitHub…"));
        new Thread(() -> {
            try {
                List<Modules.Item> fresh = Modules.fetchCatalog();
                a.main.post(() -> {
                    catalog = fresh;
                    say("");
                    fill();
                });
            } catch (Exception e) {
                a.main.post(() -> say(W.t("Каталог недоступний: ") + e.getMessage()
                    + (catalog.isEmpty() ? "" : " — " + W.t("показую збережений список"))));
            }
        }).start();
    }

    private void say(String text) {
        if (status != null) status.setText(text);
    }

    private void fill() {
        for (int i = 0; i < 4; i++) {
            tabs[i].setBackground(Ui.ripple(i == tab ? Ui.outlined(Ui.SELECT, Ui.ACCENT, 12) : Ui.round(Ui.CARD, 12), 12));
            tabs[i].setTextColor(i == tab ? Ui.TEXT : Ui.DIM);
        }
        List<Row> out = new ArrayList<>();
        if (tab == 3) {
            for (String kind : new String[] {Library.BIBLE, Library.SONGS}) {
                for (Library.Module m : App.library.modules(kind)) {
                    Row r = new Row();
                    r.module = m;
                    out.add(r);
                }
            }
        } else {
            String kind = tab == 0 ? "bible" : tab == 1 ? "songbook" : "backgrounds";
            for (Modules.Item it : catalog) {
                if (!kind.equals(it.kind)) continue;
                if (!language.isEmpty() && !language.equals(it.language)) continue;
                Row r = new Row();
                r.item = it;
                out.add(r);
            }
        }
        rows.set(out);
        int n = Modules.updates(catalog);
        Ui.setText(updateAll, n > 0 ? W.f("Оновити все (%d)", n) : W.t("Оновлень немає"));
        updateAll.setBackground(Ui.ripple(n > 0 ? Ui.outlined(Ui.alpha(Ui.WARN, 0x30), Ui.WARN, 12) : Ui.round(Ui.CARD2, 12), 12));
    }

    private void pickLanguage(TextView button) {
        List<String> codes = new ArrayList<>();
        codes.add("");
        for (Modules.Item it : catalog) if (!it.language.isEmpty() && !codes.contains(it.language)) codes.add(it.language);
        String[] names = new String[codes.size()];
        for (int i = 0; i < names.length; i++) {
            names[i] = codes.get(i).isEmpty() ? W.t("Усі мови")
                : new Locale(codes.get(i)).getDisplayLanguage(new Locale(W.code())) + " (" + codes.get(i) + ")";
        }
        Ui.pick(a, W.t("Мова модулів"), names, codes.indexOf(language), i -> {
            language = codes.get(i);
            Ui.setText(button, language.isEmpty() ? W.t("Мова: усі") : W.t("Мова") + ": " + language);
            fill();
        });
    }

    private void tap(Row r) {
        if (busy) return;
        if (r.item == null) {
            Ui.confirm(a, W.f("Вилучити модуль «%s»?", r.module.name), () -> {
                App.library.delete(r.module.id);
                Prefs.remove("ver:" + r.module.id);
                fill();
            });
            return;
        }
        Modules.Item it = r.item;
        if (!Modules.installed(it) || Modules.hasUpdate(it)) {
            List<Modules.Item> one = new ArrayList<>();
            one.add(it);
            install(one);
        } else if (!"backgrounds".equals(it.kind)) {
            Ui.menu(a, it.title, new String[] {W.t("Завантажити ще раз"), W.t("Вилучити")}, action -> {
                if (action == 0) {
                    List<Modules.Item> one = new ArrayList<>();
                    one.add(it);
                    install(one);
                } else {
                    App.library.delete(it.id);
                    Prefs.remove("ver:" + it.id);
                    fill();
                }
            });
        }
    }

    private void updateEverything() {
        List<Modules.Item> todo = new ArrayList<>();
        for (Modules.Item it : catalog) if (Modules.supported(it) && Modules.hasUpdate(it)) todo.add(it);
        if (!todo.isEmpty()) install(todo);
    }

    private void install(List<Modules.Item> items) {
        if (busy) return;
        busy = true;
        new Thread(() -> {
            StringBuilder failed = new StringBuilder();
            for (Modules.Item it : items) {
                try {
                    Modules.install(a, it, note -> a.main.post(() -> say(it.title + ": " + note)));
                } catch (Exception e) {
                    failed.append(it.title).append(": ").append(e.getMessage()).append('\n');
                }
            }
            a.main.post(() -> {
                busy = false;
                say(failed.length() > 0 ? failed.toString().trim() : W.t("Готово"));
                fill();
            });
        }).start();
    }

    /// Модуль із файла на пристрої: zip «Цитати з Біблії», MyBible, .songbook, .vbm.
    private void fromFile() {
        a.pickFiles(new String[] {"*/*"}, true, data -> {
            List<String> uris = a.uris(data);
            busy = true;
            new Thread(() -> {
                StringBuilder report = new StringBuilder();
                for (String uri : uris) {
                    String name = a.fileName(uri);
                    File copy = new File(a.getCacheDir(), "in-" + System.nanoTime());
                    try {
                        a.main.post(() -> say(W.f("Читаю «%s»…", name)));
                        try (InputStream in = Images.open(uri); FileOutputStream out = new FileOutputStream(copy)) {
                            byte[] buffer = new byte[65536];
                            int n;
                            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                        }
                        report.append("✓ ").append(Modules.importFile(a, copy, name, "file")).append('\n');
                    } catch (Exception e) {
                        report.append("✗ ").append(name).append(": ").append(e.getMessage()).append('\n');
                    } finally {
                        //noinspection ResultOfMethodCallIgnored
                        copy.delete();
                    }
                }
                a.main.post(() -> {
                    busy = false;
                    say(report.toString().trim());
                    tab = 3;
                    fill();
                });
            }).start();
        });
    }

    // MARK: Перевірка оновлень у фоні

    /// Раз на добу звірити встановлене з каталогом. Є новіше — сказати, а
    /// якщо увімкнено «оновлювати самі» — оновити мовчки.
    static void autoCheck(MainActivity a) {
        if (!Prefs.b("modulesCheck", true)) return;
        if (System.currentTimeMillis() - Prefs.l("catalogAt", 0) < 20 * 3600 * 1000L) return;
        new Thread(() -> {
            try {
                List<Modules.Item> catalog = Modules.fetchCatalog();
                List<Modules.Item> todo = new ArrayList<>();
                for (Modules.Item it : catalog) if (Modules.supported(it) && Modules.hasUpdate(it)) todo.add(it);
                if (todo.isEmpty()) return;
                if (!Prefs.b("modulesAuto", false)) {
                    a.main.post(() -> Ui.toast(a, W.f("Є оновлення модулів: %d. Налаштування → Модулі", todo.size())));
                    return;
                }
                int done = 0;
                for (Modules.Item it : todo) {
                    try {
                        Modules.install(a, it, note -> { });
                        done++;
                    } catch (Exception ignored) { }
                }
                int count = done;
                a.main.post(() -> {
                    a.bible.reload();
                    a.songs.reload();
                    Ui.toast(a, W.f("Оновлено модулів: %d", count));
                });
            } catch (Exception ignored) {
                // немає мережі — перевіримо наступного разу
            }
        }, "slovo-modules-check").start();
    }
}
