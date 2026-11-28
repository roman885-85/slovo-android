package ua.church.slovo.android;

import android.app.Dialog;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/// Вкладка «Біблія»: переклад, книга, розділ, вірші.
///
/// Швидкий вибір адресою («Ів 3:16», «Пс 22 1-3», «16» — вірш поточного
/// розділу) і пошук словами по всьому перекладу. Дотик до вірша — у
/// передпоказ, другий дотик або «Показати» — у зал; довгий дотик до іншого
/// вірша розтягує вибір на кілька віршів. Довгий вірш сам ділиться на
/// сторінки, стрілки гортають сторінки, вірші й розділи.
final class BiblePanel extends Panel {

    private List<Library.Module> modules = new ArrayList<>();
    private Library.Module module;
    private List<Library.Book> books = new ArrayList<>();
    private Library.Book book;
    private List<Integer> chapters = new ArrayList<>();
    private int chapter = 1;
    private List<Library.Verse> verses = new ArrayList<>();
    /// Вибрані вірші — місця у списку `verses` (−1 — нічого).
    private int from = -1, to = -1;
    private List<String> pages = new ArrayList<>();
    private int page;
    /// Вірші відкрив План: стрілки гортають лише сторінки цього рядка, а далі ведуть План, не розділ.
    private boolean bounded;

    private TextView moduleBtn, bookBtn, chapterBtn;
    private EditText wordsBox;
    private ListView list;
    private final Ui.Rows<Library.Verse> rows = new Ui.Rows<Library.Verse>() {
        @Override
        String title(Library.Verse v) { return v.text; }

        @Override
        String badge(Library.Verse v) { return String.valueOf(v.number); }

        @Override
        boolean chosen(int position) { return from >= 0 && position >= from && position <= to; }
    };

    BiblePanel(MainActivity a) { super(a); }

    @Override
    String title() { return W.t("Біблія"); }

    @Override
    String key() { return "bible"; }

    @Override
    int icon() { return R.drawable.ic_bible; }

    @Override
    View build() {
        LinearLayout root = Ui.col(a);
        // Шлях: переклад → книга → розділ. Кожна ланка відкриває свій вибір.
        LinearLayout path = Ui.row(a);
        path.setPadding(Ui.dp(8), Ui.dp(2), Ui.dp(8), 0);
        // На вузькому екрані значок перекладу не ставимо — місце потрібне назві.
        moduleBtn = Ui.button(a, a.isWide() ? R.drawable.ic_bible : 0, "", Ui.CARD2, this::pickModule);
        bookBtn = Ui.button(a, "", Ui.CARD2, this::pickBook);
        chapterBtn = Ui.button(a, "", Ui.CARD2, this::pickChapter);
        for (TextView b : new TextView[] {moduleBtn, bookBtn, chapterBtn}) {
            b.setMaxLines(1);
            b.setPadding(Ui.dp(8), 0, Ui.dp(8), 0);
        }
        path.addView(moduleBtn, Ui.lp(0, Ui.dp(46), 1.1f, 3));
        path.addView(bookBtn, Ui.lp(0, Ui.dp(46), 1.35f, 3));
        path.addView(Ui.iconButton(a, R.drawable.ic_left, Ui.CARD2, () -> moveChapter(-1)), Ui.lp(Ui.dp(40), Ui.dp(46), 0, 3));
        path.addView(chapterBtn, Ui.lp(0, Ui.dp(46), 0.62f, 3));
        path.addView(Ui.iconButton(a, R.drawable.ic_right, Ui.CARD2, () -> moveChapter(1)), Ui.lp(Ui.dp(40), Ui.dp(46), 0, 3));
        LinearLayout find = Ui.row(a);
        find.setPadding(Ui.dp(8), 0, Ui.dp(8), Ui.dp(2));
        // Пошук у Біблії — один: за словами (адресу «Ів 3:16» вводити не треба: книга й розділ вибираються зверху).
        wordsBox = Ui.search(a, W.t("Пошук слів у перекладі"));
        wordsBox.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        wordsBox.setOnEditorActionListener((v, action, e) -> {
            search(wordsBox.getText().toString());
            Ui.hideKeyboard(wordsBox);
            return true;
        });
        find.addView(wordsBox, Ui.lp(0, Ui.dp(46), 1, 3));
        find.addView(Ui.button(a, R.drawable.ic_search, W.t("Знайти"), Ui.CARD2, () -> {
            search(wordsBox.getText().toString());
            Ui.hideKeyboard(wordsBox);
        }), Ui.lp(Ui.WRAP, Ui.dp(46), 0, 3));
        list = Ui.list(a, rows);
        list.setOnItemClickListener((p, v, position, id) -> {
            boolean again = from == position && to == position;
            bounded = false;
            choose(position, position);
            a.select(this, again);
        });
        list.setOnItemLongClickListener((p, v, position, id) -> {
            if (from < 0) choose(position, position);
            else choose(Math.min(from, position), Math.max(to, position));
            a.select(this, false);
            return true;
        });
        root.addView(path);
        root.addView(find);
        root.addView(list, Ui.lp(Ui.FILL, 0, 1));
        reload();
        return root;
    }

    /// Перечитати список перекладів (після імпорту чи завантаження модуля).
    void reload() {
        modules = App.library.modules(Library.BIBLE);
        String wanted = Prefs.s("bibleModule", "");
        Library.Module pick = null;
        for (Library.Module m : modules) if (m.id.equals(wanted)) pick = m;
        if (pick == null && !modules.isEmpty()) pick = modules.get(0);
        if (pick != null && wanted.isEmpty()) Prefs.put("bibleModule", pick.id);
        if (pick == null) {
            module = null;
            books = new ArrayList<>();
            verses = new ArrayList<>();
            rows.set(verses);
            labels();
            return;
        }
        if (module == null || !module.id.equals(pick.id)) useModule(pick, Prefs.i("bibleBook", 0), Prefs.i("bibleChapter", 1));
        else labels();
    }

    private void useModule(Library.Module m, int bookIndex, int wantedChapter) {
        module = m;
        Prefs.put("bibleModule", m.id);
        books = App.library.books(m.id);
        book = null;
        for (Library.Book b : books) if (b.index == bookIndex) book = b;
        if (book == null && !books.isEmpty()) book = books.get(0);
        openChapter(wantedChapter);
    }

    private void openChapter(int wanted) {
        bounded = false;
        from = to = -1;
        pages = new ArrayList<>();
        if (module == null || book == null) {
            verses = new ArrayList<>();
        } else {
            chapters = App.library.chapters(module.id, book.index);
            chapter = chapters.contains(wanted) ? wanted : chapters.isEmpty() ? 1 : chapters.get(0);
            verses = App.library.verses(module.id, book.index, chapter);
            Prefs.put("bibleBook", book.index);
            Prefs.put("bibleChapter", chapter);
        }
        rows.set(verses);
        if (list != null) list.setSelection(0);
        labels();
    }

    private void labels() {
        if (moduleBtn == null) return;
        Ui.setText(moduleBtn, module == null ? W.t("Переклади…") : shortName(module));
        // Довгу назву книги («Євангелия від сьв. Йоана») на телефоні замінює скорочення з модуля.
        bookBtn.setText(book == null ? "—" : !a.isWide() && book.name.length() > 13 ? brief(book) : book.name);
        chapterBtn.setText(book == null ? "—" : String.valueOf(chapter));
    }

    private static String shortName(Library.Module m) {
        return m.shortName == null || m.shortName.isEmpty() ? m.name : m.shortName;
    }

    /// Коротка назва книги для адреси на слайді: перше скорочення з модуля.
    private static String brief(Library.Book b) {
        String s = b.shortName == null ? "" : b.shortName.trim();
        if (s.isEmpty()) return b.name;
        int cut = s.indexOf(' ');
        return cut > 0 ? s.substring(0, cut) : s;
    }

    private void choose(int first, int last) {
        from = first;
        to = last;
        page = 0;
        repage();
        rows.notifyDataSetChanged();
    }

    private String reference() {
        if (book == null || from < 0 || from >= verses.size()) return "";
        int a1 = verses.get(from).number, a2 = verses.get(Math.min(to, verses.size() - 1)).number;
        return book.name + " " + chapter + ":" + a1 + (a2 != a1 ? "–" + a2 : "");
    }

    private void repage() {
        pages = new ArrayList<>();
        if (from < 0 || from >= verses.size()) return;
        StringBuilder text = new StringBuilder();
        boolean many = to > from;
        for (int i = from; i <= to && i < verses.size(); i++) {
            if (text.length() > 0) text.append(' ');
            if (many) text.append(verses.get(i).number).append(' ');
            text.append(verses.get(i).text);
        }
        pages = Render.pages(text.toString(), reference(), Style.BIBLE);
        if (page >= pages.size()) page = Math.max(0, pages.size() - 1);
    }

    // MARK: Джерело слайдів

    @Override
    Slide current() {
        if (module == null || from < 0 || pages.isEmpty()) return null;
        // Назви перекладу в залі немає: лише адреса вірша (і «2/3», коли вірш не вмістився в один слайд).
        String footer = pages.size() > 1 ? (page + 1) + "/" + pages.size() : "";
        return Slide.text(Style.BIBLE, reference(), pages.get(page), footer);
    }

    @Override
    boolean step(int delta) {
        if (module == null || book == null) return false;
        if (from < 0) {
            if (verses.isEmpty()) return false;
            choose(0, 0);
            reveal();
            return true;
        }
        if (delta > 0 && page + 1 < pages.size()) {
            page++;
            return true;
        }
        if (delta < 0 && page > 0) {
            page--;
            return true;
        }
        if (bounded) return false;
        int span = to - from;
        int next = delta > 0 ? to + 1 : from - 1 - span;
        if (delta > 0 && next < verses.size()) {
            choose(next, Math.min(verses.size() - 1, next + span));
        } else if (delta < 0 && from > 0) {
            choose(Math.max(0, next), Math.max(0, next) + span);
            page = Math.max(0, pages.size() - 1);
        } else {
            // Край розділу — сусідній розділ тієї самої книги.
            int at = chapters.indexOf(chapter) + (delta > 0 ? 1 : -1);
            if (at < 0 || at >= chapters.size()) return false;
            openChapter(chapters.get(at));
            if (verses.isEmpty()) return false;
            int v = delta > 0 ? 0 : verses.size() - 1;
            choose(v, v);
            if (delta < 0) page = Math.max(0, pages.size() - 1);
        }
        reveal();
        return true;
    }

    @Override
    boolean rewind() {
        if (verses.isEmpty()) return false;
        choose(0, 0);
        reveal();
        return true;
    }

    private void reveal() {
        if (list != null && from >= 0) list.smoothScrollToPosition(from);
    }

    @Override
    Plan.Item item() {
        if (module == null || book == null || from < 0) return null;
        Plan.Item it = new Plan.Item();
        it.kind = key();
        it.title = brief(book) + " " + chapter + ":" + verses.get(from).number
            + (to > from ? "–" + verses.get(to).number : "") + " · " + shortName(module);
        try {
            it.data = new JSONObject().put("module", module.id).put("book", book.index).put("canon", book.canon)
                .put("chapter", chapter).put("from", verses.get(from).number).put("to", verses.get(to).number);
        } catch (Exception ignored) { }
        return it;
    }

    @Override
    boolean open(Plan.Item it) {
        view();
        Library.Module m = App.library.module(it.data.optString("module"));
        if (m == null) m = module;   // перекладу вже немає — показуємо поточним
        if (m == null) return false;
        if (module == null || !m.id.equals(module.id)) {
            module = m;
            books = App.library.books(m.id);
        }
        int canon = it.data.optInt("canon"), index = it.data.optInt("book");
        Library.Book found = null;
        for (Library.Book b : books) {
            if (canon > 0 && b.canon == canon) found = b;
        }
        if (found == null) for (Library.Book b : books) if (b.index == index) found = b;
        if (found == null) return false;
        book = found;
        openChapter(it.data.optInt("chapter", 1));
        boolean ok = selectVerses(it.data.optInt("from", 1), it.data.optInt("to", it.data.optInt("from", 1)));
        bounded = ok;
        return ok;
    }

    private boolean selectVerses(int first, int last) {
        int a1 = -1, a2 = -1;
        for (int i = 0; i < verses.size(); i++) {
            int n = verses.get(i).number;
            if (n == first && a1 < 0) a1 = i;
            if (n <= last && n >= first) a2 = i;
        }
        if (a1 < 0) return false;
        choose(a1, Math.max(a1, a2));
        reveal();
        return true;
    }

    // MARK: Вибір

    private void pickModule() {
        if (modules.isEmpty()) {
            ModulesScreen.open(a);
            return;
        }
        String[] names = new String[modules.size() + 1];
        int checked = -1;
        for (int i = 0; i < modules.size(); i++) {
            names[i] = modules.get(i).name;
            if (module != null && modules.get(i).id.equals(module.id)) checked = i;
        }
        names[modules.size()] = W.t("＋ Інші переклади…");
        Ui.pick(a, W.t("Переклад"), names, checked, i -> {
            if (i >= modules.size()) {
                ModulesScreen.open(a);
                return;
            }
            // Той самий вірш іншим перекладом: шукаємо книгу за номером канону.
            int canon = book == null ? 0 : book.canon, keepChapter = chapter;
            int keepFrom = from >= 0 && from < verses.size() ? verses.get(from).number : -1;
            int keepTo = to >= 0 && to < verses.size() ? verses.get(to).number : -1;
            Library.Module m = modules.get(i);
            module = m;
            Prefs.put("bibleModule", m.id);
            books = App.library.books(m.id);
            Library.Book same = null;
            for (Library.Book b : books) if (canon > 0 && b.canon == canon) same = b;
            if (same == null && book != null) for (Library.Book b : books) if (b.index == book.index) same = b;
            book = same != null ? same : books.isEmpty() ? null : books.get(0);
            openChapter(keepChapter);
            if (keepFrom > 0 && selectVerses(keepFrom, keepTo)) a.select(this, false);
        });
    }

    /// Книги сіткою: Старий Заповіт, Новий Заповіт та інші — різними кольорами.
    private void pickBook() {
        if (books.isEmpty()) return;
        GridView grid = new GridView(a);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(Ui.dp(96));
        grid.setHorizontalSpacing(Ui.dp(4));
        grid.setVerticalSpacing(Ui.dp(4));
        grid.setPadding(Ui.dp(8), Ui.dp(8), Ui.dp(8), Ui.dp(8));
        Dialog[] dialog = new Dialog[1];
        grid.setAdapter(new BaseAdapter() {
            @Override
            public int getCount() { return books.size(); }

            @Override
            public Object getItem(int i) { return books.get(i); }

            @Override
            public long getItemId(int i) { return i; }

            @Override
            public View getView(int i, View convert, ViewGroup parent) {
                TextView t = convert instanceof TextView ? (TextView) convert : Ui.label(a, "", 13, Ui.TEXT);
                Library.Book b = books.get(i);
                t.setText(b.name);
                t.setGravity(Gravity.CENTER);
                t.setMaxLines(2);
                t.setMinHeight(Ui.dp(46));
                t.setPadding(Ui.dp(3), Ui.dp(3), Ui.dp(3), Ui.dp(3));
                int color = b == book ? Ui.ACCENT : b.canon >= 470 && b.canon <= 730 ? 0xFF173A30
                    : b.canon > 0 && b.canon < 470 ? 0xFF1B2B4A : Ui.CARD2;
                t.setBackground(Ui.round(color, 10));
                return t;
            }
        });
        grid.setOnItemClickListener((p, v, i, id) -> {
            dialog[0].dismiss();
            book = books.get(i);
            openChapter(1);
            pickChapter();
        });
        dialog[0] = Ui.sheet(a, W.t("Книга"), grid);
    }

    private void pickChapter() {
        if (chapters.size() < 2) return;
        GridView grid = new GridView(a);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(Ui.dp(52));
        grid.setHorizontalSpacing(Ui.dp(4));
        grid.setVerticalSpacing(Ui.dp(4));
        grid.setPadding(Ui.dp(8), Ui.dp(8), Ui.dp(8), Ui.dp(8));
        Dialog[] dialog = new Dialog[1];
        grid.setAdapter(new BaseAdapter() {
            @Override
            public int getCount() { return chapters.size(); }

            @Override
            public Object getItem(int i) { return chapters.get(i); }

            @Override
            public long getItemId(int i) { return i; }

            @Override
            public View getView(int i, View convert, ViewGroup parent) {
                TextView t = convert instanceof TextView ? (TextView) convert : Ui.label(a, "", 16, Ui.TEXT);
                t.setText(String.valueOf(chapters.get(i)));
                t.setGravity(Gravity.CENTER);
                t.setMinHeight(Ui.dp(46));
                t.setTypeface(Typeface.DEFAULT_BOLD);
                t.setBackground(Ui.round(chapters.get(i) == chapter ? Ui.ACCENT : Ui.CARD2, 10));
                return t;
            }
        });
        grid.setOnItemClickListener((p, v, i, id) -> {
            dialog[0].dismiss();
            openChapter(chapters.get(i));
        });
        dialog[0] = Ui.sheet(a, book.name, grid);
    }

    private void moveChapter(int delta) {
        int at = chapters.indexOf(chapter) + delta;
        if (at >= 0 && at < chapters.size()) openChapter(chapters.get(at));
    }

    // MARK: Адреса й пошук

    /// Перейти за адресою: «Ів 3:16», «1 Кор 13 4-7», «Псалом 22», «3:16», «16».
    boolean go(String raw) {
        if (module == null || raw == null) return false;
        String text = raw.trim().replace('–', '-').replace('—', '-');
        if (text.isEmpty()) return false;
        // Числа з кінця: розділ, вірш, кінець діапазону; решта спереду — назва книги.
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("^(.*?)(\\d+)(?:\\s*[:.,\\s]\\s*(\\d+)(?:\\s*-\\s*(\\d+))?)?\\s*$").matcher(text);
        String name;
        int c = -1, v1 = -1, v2 = -1;
        if (m.matches()) {
            name = m.group(1).trim();
            c = Integer.parseInt(m.group(2));
            if (m.group(3) != null) v1 = Integer.parseInt(m.group(3));
            if (m.group(4) != null) v2 = Integer.parseInt(m.group(4));
        } else {
            name = text;
        }
        Library.Book target = book;
        if (!name.isEmpty()) {
            target = findBook(name);
            if (target == null) {
                Ui.toast(a, W.f("Книги «%s» у цьому перекладі не знайдено", name));
                return false;
            }
        } else if (v1 < 0 && c > 0) {
            // Саме число без книги — вірш поточного розділу.
            if (selectVerses(c, c)) {
                a.select(this, false);
                return true;
            }
            return false;
        }
        if (target == null) return false;
        book = target;
        openChapter(c > 0 ? c : 1);
        if (v1 > 0 && selectVerses(v1, v2 > 0 ? v2 : v1)) a.select(this, false);
        else if (v1 < 0 && c > 0 && !verses.isEmpty()) {
            choose(0, 0);
            a.select(this, false);
        }
        return true;
    }

    /// У модулях трапляються латинські літери замість схожих кириличних («Iв.», «Дiї») —
    /// для пошуку книги зводимо їх до одного вигляду.
    private static String plain(String name) {
        String s = Library.fold(name).replace(" ", "");
        String from = "aeiopcxyk", to = "аеіорсхук";
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            int at = from.indexOf(ch);
            out.append(at >= 0 ? to.charAt(at) : ch);
        }
        return out.toString();
    }

    private Library.Book findBook(String name) {
        String want = plain(name);
        if (want.isEmpty()) return null;
        Library.Book starts = null;
        for (Library.Book b : books) {
            String full = plain(b.name);
            if (full.equals(want)) return b;
            for (String shortForm : (b.shortName == null ? "" : b.shortName).split("\\s+")) {
                if (plain(shortForm).equals(want)) return b;
            }
            if (starts == null && full.startsWith(want)) starts = b;
        }
        return starts;
    }

    private void search(String raw) {
        String query = raw == null ? "" : raw.trim();
        if (module == null || query.isEmpty()) return;
        a.status(W.t("Шукаю…"));
        String id = module.id;
        new Thread(() -> {
            List<Modules.Hit> hits = Modules.searchVerses(id, query, 300);
            a.main.post(() -> {
                a.status("");
                showHits(hits, query);
            });
        }).start();
    }

    private void showHits(List<Modules.Hit> hits, String query) {
        if (hits.isEmpty()) {
            Ui.toast(a, W.f("«%s» — нічого не знайдено", query));
            return;
        }
        String[] lines = new String[hits.size()];
        for (int i = 0; i < hits.size(); i++) {
            Modules.Hit h = hits.get(i);
            Library.Book b = null;
            for (Library.Book x : books) if (x.index == h.book) b = x;
            lines[i] = (b == null ? "" : brief(b)) + " " + h.chapter + ":" + h.verse + "  " + h.text;
        }
        Ui.menu(a, W.f("Знайдено: %d", hits.size()), lines, i -> {
            Modules.Hit h = hits.get(i);
            for (Library.Book x : books) if (x.index == h.book) book = x;
            openChapter(h.chapter);
            if (selectVerses(h.verse, h.verse)) a.select(this, false);
        });
    }
}
