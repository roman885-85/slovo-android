package ua.church.slovo.android;

import android.graphics.Bitmap;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

/// Вкладка «Презентація»: PDF і PowerPoint сторінками.
///
/// Мініатюри сторінок сіткою; дотик — у передпоказ, другий дотик або
/// «Показати» — у зал; стрілки, клікер і автопоказ гортають сторінки.
final class DeckPanel extends Panel {

    private Deck deck;
    private int index;
    private int generation;
    private TextView nameLabel;
    private GridView grid;
    private View empty;
    private final LruCache<Integer, Bitmap> thumbs = new LruCache<>(80);
    private final LruCache<Integer, Bitmap> pages = new LruCache<Integer, Bitmap>(64 * 1024 * 1024) {
        @Override
        protected int sizeOf(Integer key, Bitmap value) { return value.getByteCount(); }
    };

    private final BaseAdapter adapter = new BaseAdapter() {
        @Override
        public int getCount() { return deck == null ? 0 : deck.count(); }

        @Override
        public Object getItem(int i) { return i; }

        @Override
        public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View convert, ViewGroup parent) {
            FrameLayout cell = convert instanceof FrameLayout ? (FrameLayout) convert : null;
            ImageView image;
            TextView number;
            if (cell == null) {
                cell = new FrameLayout(a);
                image = new ImageView(a);
                image.setScaleType(ImageView.ScaleType.FIT_CENTER);
                number = Ui.label(a, "", 11, Ui.TEXT);
                number.setBackground(Ui.round(0xC0000000, 4));
                number.setPadding(Ui.dp(5), 0, Ui.dp(5), 0);
                cell.addView(image, Ui.fill());
                cell.addView(number, new FrameLayout.LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.BOTTOM | Gravity.END));
                cell.setLayoutParams(new GridView.LayoutParams(Ui.FILL, Ui.dp(96)));
                cell.setPadding(Ui.dp(3), Ui.dp(3), Ui.dp(3), Ui.dp(3));
            } else {
                image = (ImageView) cell.getChildAt(0);
                number = (TextView) cell.getChildAt(1);
            }
            number.setText(String.valueOf(i + 1));
            cell.setBackground(Ui.round(i == index ? Ui.ACCENT : Ui.CARD, 10));
            image.setTag(i);
            Bitmap ready = thumbs.get(i);
            image.setImageBitmap(ready);
            if (ready == null) thumb(i, image);
            return cell;
        }
    };

    DeckPanel(MainActivity a) { super(a); }

    @Override
    String title() { return W.t("Презентація"); }

    @Override
    String key() { return "deck"; }

    @Override
    int icon() { return R.drawable.ic_slides; }

    @Override
    String nav() { return W.t("Слайди"); }

    @Override
    View build() {
        android.widget.FrameLayout frame = new android.widget.FrameLayout(a);
        LinearLayout root = Ui.col(a);
        LinearLayout top = Ui.row(a);
        top.setPadding(Ui.dp(8), Ui.dp(2), Ui.dp(8), Ui.dp(2));
        top.setGravity(Gravity.CENTER_VERTICAL);
        nameLabel = Ui.label(a, "", 13.5f, Ui.DIM);
        nameLabel.setPadding(Ui.dp(8), 0, Ui.dp(8), 0);
        nameLabel.setMaxLines(2);
        top.addView(nameLabel, Ui.lp(0, Ui.WRAP, 1));
        top.addView(Ui.button(a, R.drawable.ic_folder, W.t("Відкрити…"), Ui.CARD2, this::pick), Ui.lp(Ui.WRAP, Ui.dp(46), 0, 3));
        grid = new GridView(a);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(Ui.dp(150));
        grid.setHorizontalSpacing(Ui.dp(6));
        grid.setVerticalSpacing(Ui.dp(6));
        grid.setPadding(Ui.dp(10), Ui.dp(4), Ui.dp(10), Ui.dp(10));
        grid.setClipToPadding(false);
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((p, v, i, id) -> {
            boolean again = index == i;
            go(i, again);
        });
        // Пустий стан — лише під верхнім рядом, не на всьому екрані (інакше наїжджає на кнопку «Відкрити…»).
        android.widget.FrameLayout middle = new android.widget.FrameLayout(a);
        middle.addView(grid, Ui.fill());
        root.addView(top);
        root.addView(middle, Ui.lp(Ui.FILL, 0, 1));
        empty = Ui.empty(a, R.drawable.ic_slides, W.t("Презентацію не відкрито"),
            W.t("Відкрийте файл PDF або PowerPoint (.pptx). Сторінки з'являться мініатюрами; гортайте їх стрілками, клікером чи пультом."),
            W.t("Відкрити презентацію"), this::pick);
        frame.addView(root, Ui.fill());
        middle.addView(empty, Ui.fill());
        String last = Prefs.s("deckUri", "");
        if (deck == null && !last.isEmpty()) load(last, Prefs.s("deckName", ""), Prefs.i("deckPage", 0), false);
        labels();
        return frame;
    }

    private void labels() {
        if (nameLabel == null) return;
        nameLabel.setText(deck == null ? "" : deck.name + "\n" + W.f("Сторінка %d з %d", index + 1, deck.count()));
        empty.setVisibility(deck == null ? View.VISIBLE : View.GONE);
    }

    private void pick() {
        a.pickFiles(new String[] {"application/pdf", "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/vnd.openxmlformats-officedocument.presentationml.slideshow", "application/octet-stream"}, false, data -> {
                String uri = a.uris(data).get(0);
                load(uri, a.fileName(uri), 0, true);
            });
    }

    /// Відкрити документ у фоні; `select` — одразу поставити першу сторінку в передпоказ.
    private void load(String uri, String name, int page, boolean select) {
        int run = ++generation;
        a.status(W.f("Відкриваю «%s»…", name));
        new Thread(() -> {
            Deck opened = null;
            String error = "";
            try {
                opened = Deck.open(a, uri, name);
                if (opened.count() == 0) throw new Exception(W.t("У презентації немає сторінок"));
            } catch (Throwable e) {
                error = String.valueOf(e.getMessage());
            }
            Deck result = opened;
            String problem = error;
            a.main.post(() -> {
                a.status("");
                if (run != generation) {
                    if (result != null) result.close();
                    return;
                }
                if (result == null) {
                    Ui.toast(a, problem);
                    return;
                }
                use(result, page);
                if (select) go(index, false);
            });
        }).start();
    }

    private void use(Deck d, int page) {
        if (deck != null) deck.close();
        deck = d;
        thumbs.evictAll();
        pages.evictAll();
        index = Math.max(0, Math.min(page, d.count() - 1));
        Prefs.put("deckUri", d.uri);
        Prefs.put("deckName", d.name);
        adapter.notifyDataSetChanged();
        labels();
    }

    /// Для перевірок: відкрити документ за шляхом.
    void probe(String path) {
        view();
        load(path, new java.io.File(path).getName(), 0, true);
    }

    private void thumb(int i, ImageView into) {
        Deck d = deck;
        new Thread(() -> {
            Bitmap b = null;
            try {
                b = d.page(i, 360);
            } catch (Throwable ignored) { }
            Bitmap ready = b;
            a.main.post(() -> {
                if (d != deck || ready == null) return;
                thumbs.put(i, ready);
                if (Integer.valueOf(i).equals(into.getTag())) into.setImageBitmap(ready);
            });
        }).start();
    }

    private Bitmap page(int i) {
        Bitmap b = pages.get(i);
        if (b != null) return b;
        try {
            b = deck.page(i, 1920);
        } catch (Throwable e) {
            return null;
        }
        if (b != null) pages.put(i, b);
        return b;
    }

    /// Перейти на сторінку: намалювати у фоні й тоді показати.
    private void go(int i, boolean live) {
        if (deck == null) return;
        index = i;
        Prefs.put("deckPage", i);
        adapter.notifyDataSetChanged();
        labels();
        Deck d = deck;
        new Thread(() -> {
            page(i);
            a.main.post(() -> {
                if (d == deck && index == i) a.select(this, live);
            });
            if (i + 1 < d.count()) page(i + 1);   // наступну — про запас, щоб гортання було миттєвим
        }).start();
    }

    @Override
    Slide current() {
        if (deck == null) return null;
        Bitmap b = page(index);
        return b == null ? null : Slide.page(b, deck.name + " · " + (index + 1) + "/" + deck.count());
    }

    @Override
    boolean step(int delta) {
        if (deck == null) return false;
        int next = index + (delta > 0 ? 1 : -1);
        if (next < 0 || next >= deck.count()) return false;
        index = next;
        Prefs.put("deckPage", index);
        adapter.notifyDataSetChanged();
        labels();
        if (grid != null) grid.smoothScrollToPosition(index);
        return true;
    }

    @Override
    boolean rewind() {
        if (deck == null) return false;
        index = 0;
        adapter.notifyDataSetChanged();
        labels();
        return true;
    }

    @Override
    Plan.Item item() {
        if (deck == null) return null;
        Plan.Item it = new Plan.Item();
        it.kind = key();
        it.title = "▦ " + deck.name + " — " + W.f("стор. %d", index + 1);
        try {
            it.data = new JSONObject().put("uri", deck.uri).put("name", deck.name).put("page", index);
        } catch (Exception ignored) { }
        return it;
    }

    @Override
    boolean open(Plan.Item it) {
        view();
        String uri = it.data.optString("uri");
        int page = it.data.optInt("page", 0);
        if (deck == null || !deck.uri.equals(uri)) {
            try {
                Deck opened = Deck.open(a, uri, it.data.optString("name"));
                generation++;
                use(opened, page);
            } catch (Throwable e) {
                return false;
            }
        } else {
            index = Math.max(0, Math.min(page, deck.count() - 1));
            adapter.notifyDataSetChanged();
            labels();
        }
        return current() != null;
    }
}
