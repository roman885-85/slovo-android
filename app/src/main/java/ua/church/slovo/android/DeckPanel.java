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
///
/// Презентація PowerPoint у залі йде зі своїми переходами, анімацією об'єктів,
/// звуком і відео (`PresentationPlayer`) і за правилами показу з файла: час
/// слайдів, сховані слайди, повтор по колу. Вимикачі «Ефекти» й «Вручну» — у цій
/// вкладці. Клацання «далі» спершу веде кроки анімації слайда, і лише потім — на
/// наступний показаний слайд.
final class DeckPanel extends Panel {

    private Deck deck;
    private int index;
    private int generation;
    /// Показ презентації з ефектами: переходи, кроки анімації, звук і відео.
    final PresentationPlayer player = new PresentationPlayer();
    /// Перехід слайда саме зараз веде програвач (`Stage.show` передав ведення) — `wentLive` його не запускає вдруге.
    private boolean tookOver;
    /// Сторінку щойно змінила стрілка «назад»: слайд тоді встає зібраним і без свого переходу.
    private boolean back;
    private TextView effectsChip, autoChip;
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
        // Ефекти презентації — видимі вимикачі (все «саме» має вимикач).
        LinearLayout fx = Ui.row(a);
        fx.setPadding(Ui.dp(11), 0, Ui.dp(11), Ui.dp(4));
        effectsChip = Ui.chip(a, R.drawable.ic_effects, W.t("Ефекти"), this::toggleEffects);
        // «Вручну»: правила показу з файла (час слайдів, по колу) діють самі, а цей перемикач їх вимикає.
        autoChip = Ui.chip(a, R.drawable.ic_timer, W.t("Вручну"), this::toggleManual);
        effectsChip.setOnLongClickListener(v -> {
            Ui.info(a, W.t("Ефекти"), W.t("Переходи, анімація об'єктів, звук і відео з презентації. Вимкнено — слайди показуються нерухомими сторінками."));
            return true;
        });
        autoChip.setOnLongClickListener(v -> {
            Ui.info(a, W.t("Вручну"), W.t("Слайди міняються лише клацанням: час показу слайдів і повтор по колу з презентації не діють. Вимкнено — як задано в презентації."));
            return true;
        });
        fx.addView(effectsChip, Ui.lp(0, Ui.dp(40), 1, 3));
        fx.addView(autoChip, Ui.lp(0, Ui.dp(40), 1, 3));
        player.onAdvanceRequest = () -> {
            // Зміна слайда за часом із файла — те саме, що клацання «далі», але лише коли презентація веде зал.
            if (a.liveSource == this) a.stepLive(1);
        };
        // Підпис під назвою каже, коли слайд зміниться сам (і що «Вручну» це вимикає).
        player.onAutoChange = this::followAuto;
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
        root.addView(fx);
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

    private void toggleEffects() {
        Prefs.put(PresentationPlayer.EFFECTS, !PresentationPlayer.effects());
        if (!PresentationPlayer.effects()) player.stop();
        // Те, що лежить у залі першою сторінкою, малюється інакше (з анімацією чи весь).
        pages.evictAll();
        labels();
    }

    /// «Вручну» — те саме налаштування, що колись «Автоперехід», навпаки. Діє одразу на слайд у залі.
    private void toggleManual() {
        Prefs.put(PresentationPlayer.AUTO, !PresentationPlayer.autoAdvance());
        player.settingsChanged();
        // Початковий вигляд слайда, що йде за часом, — інший, коли час не діє (без ефектів — зібраний одразу).
        pages.evictAll();
        labels();
    }

    private final Runnable countdown = new Runnable() {
        @Override
        public void run() {
            labels();
            long left = player.autoDeadline() - android.os.SystemClock.uptimeMillis();
            if (player.autoDeadline() != 0 && left > 0) a.main.postDelayed(this, (left % 1000) + 20);
        }
    };

    /// Таймер зміни слайда поставили чи зняли: поки він іде, підпис щосекунди каже, коли слайд зміниться сам.
    private void followAuto() {
        if (a.main == null) return;
        a.main.removeCallbacks(countdown);
        countdown.run();
    }

    /// Правила показу з файла біля номера слайда: схований, по колу, коли слайд зміниться сам.
    private String notes() {
        Pptx p = pptx();
        if (p == null) return "";
        StringBuilder b = new StringBuilder();
        if (p.hidden(index)) b.append(" · ").append(W.t("схований слайд"));
        if (PresentationPlayer.loops(p)) b.append(" · ").append(W.t("по колу"));
        long deadline = player.autoDeadline();
        if (deadline != 0 && player.index() == index && player.holding()) {
            long seconds = Math.max(0, (deadline - android.os.SystemClock.uptimeMillis() + 999) / 1000);
            b.append(" · ").append(W.f("далі само через %d с", seconds));
        }
        return b.toString();
    }

    private void labels() {
        if (effectsChip != null) {
            Ui.chipState(effectsChip, W.t("Ефекти"), PresentationPlayer.effects(), Ui.GREEN);
            Ui.chipState(autoChip, W.t("Вручну"), PresentationPlayer.manual(), Ui.WARN);
        }
        if (nameLabel == null) return;
        nameLabel.setText(deck == null ? "" : deck.name + "\n" + W.f("Сторінка %d з %d", index + 1, deck.count()) + notes());
        empty.setVisibility(deck == null ? View.VISIBLE : View.GONE);
    }

    // Для перевірок (PptxCheck): що вибрано, чи стоїть таймер, що написано під назвою.

    int pageIndex() { return index; }

    String openedName() { return deck == null ? "" : deck.name; }

    boolean autoPending() { return player.autoDeadline() != 0; }

    String caption() { return nameLabel == null ? "" : nameLabel.getText().toString(); }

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
        player.stop();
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

    /// Для перевірок: вибрати сторінку (з 0) і показати її в залі — як «Показати».
    void probePage(int i) {
        if (deck == null) return;
        go(Math.max(0, Math.min(i, deck.count() - 1)), true);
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

    private Pptx pptx() { return deck instanceof Pptx ? (Pptx) deck : null; }

    /// Сторінка для зали: слайд, що має ефекти, — у початковому вигляді (об'єкти, які з'являються ефектом, ще не видно);
    /// решта — як є.
    private Bitmap page(int i) {
        Bitmap b = pages.get(i);
        if (b != null) return b;
        try {
            Pptx p = pptx();
            b = p != null && PresentationPlayer.wants(p, i) ? PresentationPlayer.start(p, i, 1920) : deck.page(i, 1920);
        } catch (Throwable e) {
            return null;
        }
        if (b != null) pages.put(i, b);
        return b;
    }

    /// Перейти на сторінку: намалювати у фоні й тоді показати.
    private void go(int i, boolean live) {
        if (deck == null) return;
        back = false;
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
            int next = following(d, i);
            if (next >= 0) page(next);   // наступну — про запас, щоб гортання було миттєвим
        }).start();
    }

    /// Наступна сторінка показу: у презентації PowerPoint — за правилами файла (схований слайд минаємо, по колу).
    private static int following(Deck d, int i) {
        if (d instanceof Pptx) return ((Pptx) d).nextShown(i, PresentationPlayer.loops((Pptx) d));
        return i + 1 < d.count() ? i + 1 : -1;
    }

    /// Наступну сторінку показу — про запас, у фоні: клацання (чи таймер) тоді не малює її на головному потоці.
    private void prefetchNext() {
        final Deck d = deck;
        if (d == null) return;
        final int next = following(d, index);
        if (next < 0 || pages.get(next) != null) return;
        new Thread(() -> {
            if (d == deck) page(next);
        }, "slovo-deck-ahead").start();
    }

    @Override
    Slide current() {
        if (deck == null) return null;
        final Pptx p = pptx();
        final int at = index;
        final boolean wants = p != null && PresentationPlayer.wants(p, at);
        Bitmap b = null;
        if (wants && back) {
            try {
                b = PresentationPlayer.finished(p, at, 1920);
            } catch (Throwable ignored) { }
        }
        if (b == null) b = page(index);
        if (b == null) return null;
        final String label = label(index);
        final Bitmap start = b;
        Slide slide = Slide.page(b, label);
        if (wants && !back) {
            // Власний перехід слайда (PowerPoint) веде програвач кадрами — від того, що в залі зараз.
            slide.takeover = before -> {
                if (deck != p) return false;
                tookOver = player.presentTransition(p, at, label, before, start);
                return tookOver;
            };
        }
        return slide;
    }

    private String label(int at) { return deck.name + " · " + (at + 1) + "/" + deck.count(); }

    /// Слайд пішов у зал: програвач готується до клацань, запускає першу автоматичну дію й звук.
    @Override
    void wentLive() {
        boolean took = tookOver, fromBack = back;
        tookOver = false;
        back = false;
        Pptx p = pptx();
        prefetchNext();
        if (p == null || !PresentationPlayer.wants(p, index)) {
            player.stop();
            labels();
            return;
        }
        if (!took) player.presentStill(p, index, label(index), Stage.live, fromBack);
        labels();
    }

    /// Крок усередині слайда, що вже в залі: клацання «далі» з'їдає крок анімації (чи доводить її до кінця).
    @Override
    boolean stepInside(int delta) {
        // Без «Ефектів» кроків немає (програвач сам скаже «ні»), але й тоді клацання доводить до кінця те, що йде.
        if (!player.hasDeck() || player.index() != index) return false;
        return delta > 0 ? player.advance() : player.retreat();
    }

    /// Крок за правилами показу з файла: схований слайд PowerPoint у показі минає, а після останнього, коли у файлі
    /// сказано «по колу» (і не ввімкнено «Вручну»), іде перший. Далі нічого — `false`, як і в кінці будь-якого списку.
    @Override
    boolean step(int delta) {
        if (deck == null) return false;
        Pptx p = pptx();
        int next = p != null ? (delta > 0 ? p.nextShown(index, PresentationPlayer.loops(p)) : p.previousShown(index))
            : index + (delta > 0 ? 1 : -1);
        if (next < 0 || next >= deck.count()) return false;
        back = delta < 0;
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
        back = false;
        // Перший показаний слайд (схований на початку минаємо).
        Pptx p = pptx();
        int first = p == null ? 0 : p.nextShown(-1, false);
        index = Math.max(0, first);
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
        back = false;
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
