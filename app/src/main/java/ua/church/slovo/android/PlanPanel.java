package ua.church.slovo.android;

import android.content.Intent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/// Вкладка «План»: список відтворення служіння та Історія.
///
/// У плані — рядки з будь-якої вкладки. «Почати» веде показ за планом:
/// стрілки й пульт після останнього слайда рядка переходять до наступного
/// рядка, автопоказ робить це сам, відео й звук ведуть далі, коли скінчаться.
/// Повтор — по колу або одного рядка; ефект переходу — свій або без нього.
final class PlanPanel extends Panel {

    private TextView nameBtn, runBtn, repeatBtn, autoBtn, effectBtn, modeBtn;
    private ListView list;
    private LinearLayout empty;
    private boolean history;
    private int chosen = -1;

    private final Ui.Rows<Plan.Item> rows = new Ui.Rows<Plan.Item>() {
        @Override
        String title(Plan.Item it) { return it.title; }

        @Override
        String badge(Plan.Item it) { return String.valueOf(items.indexOf(it) + 1); }

        @Override
        String sub(Plan.Item it) { return it.seconds > 0 ? W.f("автопоказ %d с", it.seconds) : ""; }

        @Override
        int color(Plan.Item it) { return items.indexOf(it) == a.planIndex && a.planRunning ? 0xFF6FE3A1 : Ui.TEXT; }
    };
    private final Ui.Rows<History.Entry> historyRows = new Ui.Rows<History.Entry>() {
        @Override
        String title(History.Entry e) { return e.title; }

        @Override
        String sub(History.Entry e) {
            return android.text.format.DateFormat.format("HH:mm", e.at).toString();
        }
    };

    PlanPanel(MainActivity a) {
        super(a);
        History.onChange = this::refresh;
    }

    @Override
    String title() { return W.t("План"); }

    @Override
    String key() { return "plan"; }

    @Override
    int icon() { return R.drawable.ic_plan; }

    @Override
    View build() {
        LinearLayout root = Ui.col(a);
        LinearLayout top = Ui.row(a);
        top.setPadding(Ui.dp(8), Ui.dp(2), Ui.dp(8), Ui.dp(2));
        nameBtn = Ui.button(a, R.drawable.ic_plan, "", Ui.CARD2, this::planMenu);
        nameBtn.setMaxLines(1);
        runBtn = Ui.primary(a, R.drawable.ic_play, "", () -> {
            if (a.planRunning) a.stopPlan(); else a.startPlan(Math.max(0, chosen));
        });
        runBtn.setTextSize(14.5f);
        modeBtn = Ui.button(a, R.drawable.ic_history, "", Ui.CARD2, () -> {
            history = !history;
            refresh();
        });
        top.addView(nameBtn, Ui.lp(0, Ui.dp(46), 1.5f, 3));
        top.addView(runBtn, Ui.lp(0, Ui.dp(46), 1.1f, 3));
        top.addView(modeBtn, Ui.lp(0, Ui.dp(46), 1.1f, 3));
        // Правила Плана — рівним рядом плиток, без прокрутки: усі три видно одразу.
        LinearLayout rules = Ui.row(a);
        rules.setPadding(Ui.dp(11), Ui.dp(4), Ui.dp(11), Ui.dp(4));
        repeatBtn = Ui.tool(a, R.drawable.ic_repeat, "", this::pickRepeat);
        autoBtn = Ui.tool(a, R.drawable.ic_timer, "", this::pickAuto);
        effectBtn = Ui.tool(a, R.drawable.ic_effects, "", this::pickEffect);
        TextView[] three = {repeatBtn, autoBtn, effectBtn};
        for (int i = 0; i < 3; i++) rules.addView(three[i], Ui.lp(0, Ui.dp(56), 1, i == 0 ? 0 : 3, 0, i == 2 ? 0 : 3, 0));
        android.widget.FrameLayout middle = new android.widget.FrameLayout(a);
        list = Ui.list(a, rows);
        list.setOnItemClickListener((p, v, i, id) -> {
            if (history) {
                openHistory(i);
                return;
            }
            boolean again = chosen == i;
            chosen = i;
            rows.select(i);
            if (a.planRunning || again) a.openPlanItem(i, true);
            else a.openPlanItem(i, false);
        });
        list.setOnItemLongClickListener((p, v, i, id) -> {
            if (!history) itemMenu(i);
            return true;
        });
        empty = Ui.empty(a, R.drawable.ic_plan, W.t("План порожній"),
            W.t("Виберіть вірш, пісню, слайд, картинку чи відео в будь-якому розділі й торкніться «У План» під кнопкою «Показати». Тут складеться порядок служіння."),
            null, null);
        middle.addView(list, Ui.fill());
        middle.addView(empty, Ui.fill());
        root.addView(top);
        root.addView(rules);
        root.addView(middle, Ui.lp(Ui.FILL, 0, 1));
        refresh();
        return root;
    }

    void refresh() {
        if (nameBtn == null) return;
        Plan p = Plan.current();
        Ui.setText(nameBtn, p.name);
        Ui.setText(runBtn, a.planRunning ? W.t("Зупинити") : W.t("Почати"));
        runBtn.setTag(a.planRunning ? R.drawable.ic_stop : R.drawable.ic_play);
        Ui.setText(runBtn, a.planRunning ? W.t("Зупинити") : W.t("Почати"));
        runBtn.setBackground(Ui.ripple(a.planRunning ? Ui.round(Ui.LIVE, 16) : Ui.gradient(Ui.ACCENT, Ui.ACCENT2, 16), 16));
        modeBtn.setTag(history ? R.drawable.ic_plan : R.drawable.ic_history);
        Ui.setText(modeBtn, history ? W.t("План") : W.t("Історія"));
        String[] repeats = {W.t("Без повтору"), W.t("По колу"), W.t("Один рядок")};
        Ui.toolState(repeatBtn, repeats[Math.max(0, Math.min(2, p.repeat))], p.repeat > 0, Ui.ACCENT);
        Ui.toolState(autoBtn, p.auto ? W.f("Автопоказ %d с", p.seconds) : W.t("Автопоказ"), p.auto, Ui.GREEN);
        Ui.toolState(effectBtn, p.effect < 0 ? W.t("Ефект: як у програмі") : W.t(HallView.NAMES[Math.min(p.effect, HallView.NAMES.length - 1)]), p.effect >= 0, Ui.WARN);
        empty.setVisibility(!history && p.items.isEmpty() ? View.VISIBLE : View.GONE);
        if (history) {
            if (list.getAdapter() != historyRows) list.setAdapter(historyRows);
            historyRows.set(new ArrayList<>(History.list));
        } else {
            if (list.getAdapter() != rows) list.setAdapter(rows);
            rows.set(new ArrayList<>(p.items));
            rows.select(a.planRunning ? a.planIndex : chosen);
        }
    }

    private void pickRepeat() {
        Plan p = Plan.current();
        Ui.pick(a, W.t("Повтор плану"), new String[] {W.t("Без повтору"), W.t("По колу — після останнього знову перший"),
            W.t("Один рядок — повторювати поточний")}, p.repeat, i -> {
                p.repeat = i;
                p.save();
                refresh();
            });
    }

    private void pickAuto() {
        Plan p = Plan.current();
        String[] secs = {W.t("Вимкнено"), "3", "5", "8", "10", "15", "20", "30", "45", "60", "120", "300"};
        Ui.pick(a, W.t("Автопоказ: секунд на слайд"), secs, -1, i -> {
            p.auto = i > 0;
            if (i > 0) p.seconds = Integer.parseInt(secs[i]);
            p.save();
            if (a.planRunning) a.setAuto(p.auto);
            refresh();
        });
    }

    private void pickEffect() {
        Plan p = Plan.current();
        String[] names = new String[HallView.NAMES.length + 1];
        names[0] = W.t("Як у програмі");
        for (int i = 0; i < HallView.NAMES.length; i++) names[i + 1] = W.t(HallView.NAMES[i]);
        Ui.pick(a, W.t("Ефект переходу в цьому плані"), names, p.effect + 1, i -> {
            p.effect = i - 1;
            p.save();
            refresh();
        });
    }

    private void itemMenu(int i) {
        Plan p = Plan.current();
        if (i < 0 || i >= p.items.size()) return;
        Plan.Item it = p.items.get(i);
        Ui.menu(a, it.title, new String[] {W.t("Показати"), W.t("Вище"), W.t("Нижче"), W.t("Свій час автопоказу…"), W.t("Вилучити")}, action -> {
            switch (action) {
                case 0:
                    a.openPlanItem(i, true);
                    break;
                case 1:
                    if (i > 0) {
                        p.items.remove(i);
                        p.items.add(i - 1, it);
                    }
                    break;
                case 2:
                    if (i + 1 < p.items.size()) {
                        p.items.remove(i);
                        p.items.add(i + 1, it);
                    }
                    break;
                case 3:
                    String[] secs = {W.t("Як у плану"), "3", "5", "10", "15", "20", "30", "60", "120", "300"};
                    Ui.pick(a, W.t("Секунд на слайд цього рядка"), secs, -1, k -> {
                        it.seconds = k == 0 ? 0 : Integer.parseInt(secs[k]);
                        p.save();
                        refresh();
                    });
                    return;
                default:
                    p.items.remove(i);
                    if (a.planIndex >= p.items.size()) a.planIndex = p.items.size() - 1;
                    break;
            }
            p.save();
            refresh();
        });
    }

    private void openHistory(int i) {
        if (i < 0 || i >= History.list.size()) return;
        History.Entry e = History.list.get(i);
        Ui.menu(a, e.title, new String[] {W.t("Відкрити"), W.t("Показати"), W.t("Додати до Плану")}, action -> {
            Panel p = a.panel(e.item.kind);
            if (action == 2) {
                Plan pl = Plan.current();
                pl.items.add(e.item);
                pl.save();
                Ui.toast(a, W.f("Додано до Плану: %s", e.title));
                return;
            }
            if (p == null || !p.open(e.item)) return;
            a.select(p, action == 1);
            if (action == 0) a.openTab(p);
        });
    }

    private void planMenu() {
        Plan p = Plan.current();
        Ui.menu(a, p.name, new String[] {W.t("Відкрити інший план…"), W.t("Новий план…"), W.t("Перейменувати…"),
            W.t("Зробити копію"), W.t("Очистити план"), W.t("Вилучити план"), W.t("Надіслати план (файл)…"), W.t("Узяти план з файла…")}, action -> {
            switch (action) {
                case 0: {
                    List<String> names = Plan.names();
                    if (names.isEmpty()) {
                        Ui.toast(a, W.t("Збережених планів ще немає"));
                        return;
                    }
                    String[] list2 = names.toArray(new String[0]);
                    Ui.pick(a, W.t("Плани"), list2, names.indexOf(p.name), i -> {
                        Plan other = Plan.load(list2[i]);
                        if (other != null) use(other);
                    });
                    break;
                }
                case 1:
                    Ui.prompt(a, W.t("Назва нового плану"), "", false, name -> {
                        if (name.trim().isEmpty()) return;
                        Plan fresh = new Plan();
                        fresh.name = name.trim();
                        fresh.save();
                        use(fresh);
                    });
                    break;
                case 2:
                    Ui.prompt(a, W.t("Назва плану"), p.name, false, name -> {
                        if (name.trim().isEmpty()) return;
                        p.delete();
                        p.name = name.trim();
                        p.save();
                        use(p);
                    });
                    break;
                case 3: {
                    try {
                        Plan copy = Plan.parse(p.json(), p.name);
                        copy.name = p.name + " (2)";
                        copy.save();
                        use(copy);
                    } catch (Exception ignored) { }
                    break;
                }
                case 4:
                    Ui.confirm(a, W.t("Прибрати всі рядки з плану?"), () -> {
                        p.items.clear();
                        p.save();
                        a.stopPlan();
                        refresh();
                    });
                    break;
                case 5:
                    Ui.confirm(a, W.f("Вилучити план «%s»?", p.name), () -> {
                        p.delete();
                        Plan fresh = new Plan();
                        fresh.name = W.t("План");
                        use(fresh);
                    });
                    break;
                case 6:
                    try {
                        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT, p.name + ".json").putExtra(Intent.EXTRA_TEXT, p.json());
                        a.startActivity(Intent.createChooser(send, p.name));
                    } catch (Exception ignored) { }
                    break;
                default:
                    a.pickFiles(new String[] {"application/json", "text/plain", "application/octet-stream"}, false, data -> {
                        try {
                            String uri = a.uris(data).get(0);
                            String json;
                            try (java.io.InputStream in = Images.open(uri)) {
                                json = new String(ModuleReaders.readAll(in), StandardCharsets.UTF_8);
                            }
                            Plan got = Plan.parse(json, a.fileName(uri).replaceAll("(?i)\\.json$", ""));
                            got.save();
                            use(got);
                        } catch (Exception e) {
                            Ui.toast(a, W.t("Це не файл плану «Слова»"));
                        }
                    });
                    break;
            }
        });
    }

    private void use(Plan plan) {
        a.stopPlan();
        a.planIndex = -1;
        chosen = -1;
        Plan.use(plan);
        refresh();
    }
}
