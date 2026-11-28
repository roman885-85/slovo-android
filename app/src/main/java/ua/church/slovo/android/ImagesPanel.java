package ua.church.slovo.android;

import android.graphics.Bitmap;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;

/// Вкладка «Зображення»: список картинок і слайд-шоу.
///
/// Картинки беруться з пам'яті пристрою (дозвіл на файл лишається й після
/// перезапуску). Список — це вже список відтворення: стрілки гортають його.
///
/// Слайд-шоу — окремим рядом кнопок угорі вкладки, завжди на виду: пуск і пауза,
/// інтервал, ефект зміни (свій для фото або як у програмі), по колу чи до кінця.
final class ImagesPanel extends Panel {

    private final ArrayList<String> uris = new ArrayList<>();
    private int index = -1;
    /// Картинку відкрив План одним рядком: стрілки далі ведуть План, а не список картинок.
    private boolean bounded;
    private GridView grid;
    private View empty;
    private android.widget.TextView playTool, secTool, effectTool, loopTool;
    private final BaseAdapter adapter = new BaseAdapter() {
        @Override
        public int getCount() { return uris.size(); }

        @Override
        public Object getItem(int i) { return uris.get(i); }

        @Override
        public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View convert, ViewGroup parent) {
            ImageView v = convert instanceof ImageView ? (ImageView) convert : new ImageView(a);
            v.setScaleType(ImageView.ScaleType.CENTER_CROP);
            v.setLayoutParams(new GridView.LayoutParams(Ui.FILL, Ui.dp(84)));
            v.setPadding(Ui.dp(3), Ui.dp(3), Ui.dp(3), Ui.dp(3));
            v.setBackground(Ui.round(i == index ? Ui.ACCENT : Ui.CARD, 10));
            v.setClipToOutline(true);
            String uri = uris.get(i);
            v.setTag(uri);
            v.setImageBitmap(null);
            thumb(uri, v);
            return v;
        }
    };

    ImagesPanel(MainActivity a) {
        super(a);
        try {
            JSONArray saved = new JSONArray(Prefs.s("images", "[]"));
            for (int i = 0; i < saved.length(); i++) uris.add(saved.getString(i));
        } catch (Exception ignored) { }
    }

    @Override
    String title() { return W.t("Зображення"); }

    @Override
    String key() { return "images"; }

    @Override
    int icon() { return R.drawable.ic_image; }

    @Override
    String nav() { return W.t("Фото"); }

    @Override
    View build() {
        android.widget.FrameLayout frame = new android.widget.FrameLayout(a);
        LinearLayout root = Ui.col(a);
        LinearLayout top = Ui.row(a);
        top.setPadding(Ui.dp(8), Ui.dp(2), Ui.dp(8), Ui.dp(2));
        top.addView(Ui.button(a, R.drawable.ic_add, W.t("Додати"), Ui.CARD2, this::add), Ui.lp(0, Ui.dp(46), 1, 3));
        top.addView(Ui.button(a, R.drawable.ic_plan_add, W.t("Усі в План"), Ui.CARD2, this::allToPlan), Ui.lp(0, Ui.dp(46), 1.2f, 3));
        top.addView(Ui.iconButton(a, R.drawable.ic_delete, Ui.CARD2, () -> {
            if (!uris.isEmpty()) Ui.confirm(a, W.t("Прибрати всі зображення зі списку?"), () -> set(new ArrayList<>()));
        }), Ui.lp(Ui.dp(46), Ui.dp(46), 0, 3));
        grid = new GridView(a);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(Ui.dp(118));
        grid.setHorizontalSpacing(Ui.dp(6));
        grid.setVerticalSpacing(Ui.dp(6));
        grid.setPadding(Ui.dp(10), Ui.dp(4), Ui.dp(10), Ui.dp(10));
        grid.setClipToPadding(false);
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((p, v, i, id) -> {
            boolean again = index == i;
            bounded = false;
            choose(i, again);
        });
        grid.setOnItemLongClickListener((p, v, i, id) -> {
            Ui.confirm(a, W.t("Прибрати це зображення зі списку?"), () -> {
                uris.remove(i);
                if (index >= uris.size()) index = uris.size() - 1;
                store();
            });
            return true;
        });
        // Слайд-шоу: усе видно одразу.
        LinearLayout show = Ui.row(a);
        show.setPadding(Ui.dp(11), Ui.dp(2), Ui.dp(11), Ui.dp(4));
        playTool = Ui.tool(a, R.drawable.ic_play, W.t("Слайд-шоу"), this::toggleShow);
        secTool = Ui.tool(a, R.drawable.ic_timer, "", this::pickSeconds);
        effectTool = Ui.tool(a, R.drawable.ic_effects, "", this::pickEffect);
        loopTool = Ui.tool(a, R.drawable.ic_repeat, "", () -> {
            Prefs.put("autoLoop", !Prefs.b("autoLoop", true));
            refreshShow();
        });
        android.widget.TextView[] tools = {playTool, secTool, effectTool, loopTool};
        for (int i = 0; i < tools.length; i++) show.addView(tools[i], Ui.lp(0, Ui.dp(56), i == 0 ? 1.3f : 1, i == 0 ? 0 : 3, 0, i == tools.length - 1 ? 0 : 3, 0));
        // Пустий стан лежить лише під рядами кнопок (в одній рамці з сіткою), а не на всьому екрані: інакше
        // кругла піктограма наїжджала на плитки «Слайд-шоу», «Кожні 8 с».
        android.widget.FrameLayout middle = new android.widget.FrameLayout(a);
        middle.addView(grid, Ui.fill());
        root.addView(top);
        root.addView(show);
        root.addView(middle, Ui.lp(Ui.FILL, 0, 1));
        refreshShow();
        empty = Ui.empty(a, R.drawable.ic_image, W.t("Зображень ще немає"),
            W.t("Додайте фото чи картинки з пам'яті пристрою. Список стане слайд-шоу: гортайте стрілками або ввімкніть «Авто»."),
            W.t("Додати зображення"), this::add);
        frame.addView(root, Ui.fill());
        middle.addView(empty, Ui.fill());
        empty.setVisibility(uris.isEmpty() ? View.VISIBLE : View.GONE);
        return frame;
    }

    // MARK: Слайд-шоу

    /// Стан кнопок слайд-шоу (викликає й головне вікно, коли змінився автопоказ).
    void refreshShow() {
        if (playTool == null) return;
        boolean on = a.auto && a.liveSource == this;
        playTool.setTag(on ? R.drawable.ic_pause : R.drawable.ic_play);
        Ui.toolState(playTool, on ? W.t("Пауза") : W.t("Слайд-шоу"), on, Ui.GREEN);
        Ui.toolState(secTool, W.f("Кожні %d с", Prefs.i("autoSec", 8)), false, Ui.ACCENT);
        int e = Prefs.i("imagesEffect", -1);
        Ui.toolState(effectTool, e < 0 ? W.t("Ефект: як усюди") : W.t(HallView.NAMES[Math.min(e, HallView.NAMES.length - 1)]), e >= 0, Ui.WARN);
        Ui.toolState(loopTool, Prefs.b("autoLoop", true) ? W.t("По колу") : W.t("До кінця"), Prefs.b("autoLoop", true), Ui.ACCENT);
    }

    /// Пуск: показати вибране (або перше) фото й гортати за таймером; ще раз — пауза.
    private void toggleShow() {
        if (a.auto && a.liveSource == this) {
            a.setAuto(false);
            refreshShow();
            return;
        }
        if (uris.isEmpty()) {
            add();
            return;
        }
        if (index < 0 || index >= uris.size()) index = 0;
        bounded = false;
        adapter.notifyDataSetChanged();
        a.select(this, true);
        if (a.liveSource == this) a.setAuto(true);
        refreshShow();
    }

    private void pickSeconds() {
        String[] secs = {"3", "5", "8", "10", "15", "20", "30", "45", "60", "120"};
        int at = java.util.Arrays.asList(secs).indexOf(String.valueOf(Prefs.i("autoSec", 8)));
        Ui.pick(a, W.t("Змінювати кожні, секунд"), secs, at, i -> {
            Prefs.put("autoSec", Integer.parseInt(secs[i]));
            a.restartAuto();
            a.refreshButtons();
            refreshShow();
        });
    }

    private void pickEffect() {
        String[] names = new String[HallView.NAMES.length + 1];
        names[0] = W.t("Як усюди (налаштування)");
        for (int i = 0; i < HallView.NAMES.length; i++) names[i + 1] = W.t(HallView.NAMES[i]);
        Ui.pick(a, W.t("Ефект зміни фото"), names, Prefs.i("imagesEffect", -1) + 1, i -> {
            Prefs.put("imagesEffect", i - 1);
            if (a.liveSource == this && !a.planRunning) Stage.effectOverride = i - 1;
            refreshShow();
        });
    }

    /// Свій ефект зміни для фото (−1 — як у налаштуваннях).
    @Override
    int effect() { return Prefs.i("imagesEffect", -1); }

    private void add() {
        a.pickFiles(new String[] {"image/*"}, true, data -> {
            uris.addAll(a.uris(data));
            store();
        });
    }

    private void set(ArrayList<String> list) {
        uris.clear();
        uris.addAll(list);
        index = uris.isEmpty() ? -1 : 0;
        store();
    }

    private void store() {
        Prefs.put("images", new JSONArray(uris).toString());
        adapter.notifyDataSetChanged();
        if (empty != null) empty.setVisibility(uris.isEmpty() ? View.VISIBLE : View.GONE);
    }

    /// Мініатюра — у фоні, щоб список не смикався.
    private void thumb(String uri, ImageView into) {
        new Thread(() -> {
            Bitmap b = Images.cached(uri, 320);
            a.main.post(() -> {
                if (uri.equals(into.getTag())) into.setImageBitmap(b);
            });
        }).start();
    }

    /// Вибрати картинку: розкодувати у фоні й лише тоді показати.
    private void choose(int i, boolean live) {
        index = i;
        adapter.notifyDataSetChanged();
        String uri = uris.get(i);
        new Thread(() -> {
            Images.cached(uri, 1920);
            a.main.post(() -> {
                if (index == i) a.select(this, live);
            });
            if (i + 1 < uris.size()) Images.cached(uris.get(i + 1), 1920);   // наступну — про запас
        }).start();
    }

    /// Для перевірок: додати картинку за шляхом і вибрати її.
    void probe(String path) {
        view();
        if (!uris.contains(path)) uris.add(path);
        store();
        choose(uris.indexOf(path), false);
    }

    @Override
    Slide current() {
        if (index < 0 || index >= uris.size()) return null;
        String uri = uris.get(index);
        Bitmap b = Images.cached(uri, 1920);
        if (b == null) return null;
        return Slide.image(b, uri, a.fileName(uri));
    }

    @Override
    boolean step(int delta) {
        if (bounded) return false;
        int next = index + (delta > 0 ? 1 : -1);
        if (next < 0 || next >= uris.size()) return false;
        index = next;
        adapter.notifyDataSetChanged();
        if (grid != null) grid.smoothScrollToPosition(index);
        prefetch(index);
        return true;
    }

    @Override
    boolean rewind() {
        if (uris.isEmpty()) return false;
        index = 0;
        adapter.notifyDataSetChanged();
        prefetch(0);
        return true;
    }

    /// Наступне фото розкодувати заздалегідь — тоді зміна миттєва, без паузи на розкодування.
    private void prefetch(int from) {
        int next = from + 1 < uris.size() ? from + 1 : Prefs.b("autoLoop", true) && !uris.isEmpty() ? 0 : -1;
        if (next < 0) return;
        String uri = uris.get(next);
        new Thread(() -> Images.cached(uri, 1920), "slovo-prefetch").start();
    }

    @Override
    Plan.Item item() {
        if (index < 0 || index >= uris.size()) return null;
        Plan.Item it = new Plan.Item();
        it.kind = key();
        it.title = "🖼 " + a.fileName(uris.get(index));
        try {
            it.data = new JSONObject().put("uris", new JSONArray().put(uris.get(index)));
        } catch (Exception ignored) { }
        return it;
    }

    /// Увесь список — одним рядком Плану (слайд-шоу).
    private void allToPlan() {
        if (uris.isEmpty()) return;
        Plan.Item it = new Plan.Item();
        it.kind = key();
        it.title = "🖼 " + W.f("Слайд-шоу: %d зображень", uris.size());
        try {
            it.data = new JSONObject().put("uris", new JSONArray(uris));
        } catch (Exception ignored) { }
        Plan p = Plan.current();
        p.items.add(it);
        p.save();
        a.plan.refresh();
        Ui.toast(a, W.f("Додано до Плану: %s", it.title));
    }

    @Override
    boolean open(Plan.Item it) {
        view();
        JSONArray list = it.data.optJSONArray("uris");
        if (list == null || list.length() == 0) return false;
        if (list.length() == 1) {
            String uri = list.optString(0);
            int at = uris.indexOf(uri);
            if (at < 0) {
                uris.add(uri);
                at = uris.size() - 1;
                store();
            }
            index = at;
            bounded = true;
        } else {
            bounded = false;
            ArrayList<String> all = new ArrayList<>();
            for (int i = 0; i < list.length(); i++) all.add(list.optString(i));
            set(all);
        }
        adapter.notifyDataSetChanged();
        return current() != null;
    }
}
