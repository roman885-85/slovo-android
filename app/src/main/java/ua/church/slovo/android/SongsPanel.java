package ua.church.slovo.android;

import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/// Вкладка «Пісні»: пісенник, пошук і частини пісні.
///
/// Пошук — за номером, назвою чи словами з тексту. Частини (куплет, приспів,
/// міст) показуються по одній; стрілки гортають частини, а довга частина
/// сама ділиться на сторінки.
final class SongsPanel extends Panel {

    private List<Library.Module> modules = new ArrayList<>();
    private Library.Module module;
    private Library.Song song;
    private List<Library.Part> parts = new ArrayList<>();
    private final List<String> partNames = new ArrayList<>();
    private int part = -1;
    private List<String> pages = new ArrayList<>();
    private int page;
    private int searchRun;

    private TextView moduleBtn, songTitle;
    private EditText query;
    private ListView songList, partList;
    private LinearLayout partBox;
    private View empty;

    private final Ui.Rows<Library.Song> songRows = new Ui.Rows<Library.Song>() {
        @Override
        String title(Library.Song s) { return s.title; }

        @Override
        String badge(Library.Song s) { return String.valueOf(s.index + 1); }
    };
    private final Ui.Rows<Library.Part> partRows = new Ui.Rows<Library.Part>() {
        @Override
        String title(Library.Part p) {
            int i = parts.indexOf(p);
            return i >= 0 && i < partNames.size() ? partNames.get(i) : p.kind;
        }

        @Override
        String sub(Library.Part p) { return Slide.firstLine(clean(p.text)); }

        @Override
        int color(Library.Part p) { return isChorus(p.kind) ? 0xFFFFD27F : Ui.TEXT; }
    };

    SongsPanel(MainActivity a) { super(a); }

    @Override
    String title() { return W.t("Пісні"); }

    @Override
    String key() { return "songs"; }

    @Override
    int icon() { return R.drawable.ic_song; }

    @Override
    View build() {
        android.widget.FrameLayout frame = new android.widget.FrameLayout(a);
        LinearLayout root = Ui.col(a);
        LinearLayout top = Ui.row(a);
        top.setPadding(Ui.dp(8), Ui.dp(2), Ui.dp(8), Ui.dp(2));
        moduleBtn = Ui.button(a, R.drawable.ic_song, "", Ui.CARD2, this::pickModule);
        moduleBtn.setMaxLines(1);
        query = Ui.search(a, W.t("Номер, назва або слова"));
        query.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) { }

            @Override
            public void afterTextChanged(Editable s) { find(); }
        });
        top.addView(moduleBtn, Ui.lp(0, Ui.dp(46), 1, 3));
        top.addView(query, Ui.lp(0, Ui.dp(46), 1.5f, 3));
        root.addView(top);

        // На широкому екрані пісні й частини стоять поруч, на телефоні — одне над одним.
        boolean side = a.isWide();
        LinearLayout lists = side ? Ui.row(a) : Ui.col(a);
        songList = Ui.list(a, songRows);
        songList.setOnItemClickListener((p, v, i, id) -> {
            Ui.hideKeyboard(query);
            openSong(songRows.items.get(i), 0);
            a.select(this, false);
        });
        partBox = Ui.card(a);
        songTitle = Ui.label(a, "", 14, Ui.TEXT);
        songTitle.setTypeface(Ui.MEDIUM);
        songTitle.setPadding(Ui.dp(16), Ui.dp(10), Ui.dp(16), Ui.dp(4));
        songTitle.setMaxLines(1);
        songTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        partList = Ui.list(a, partRows);
        partList.setOnItemClickListener((p, v, i, id) -> {
            boolean again = part == i;
            choosePart(i);
            a.select(this, again);
        });
        partBox.addView(songTitle);
        partBox.addView(partList, Ui.lp(Ui.FILL, 0, 1));
        partBox.setVisibility(song == null ? View.GONE : View.VISIBLE);
        if (side) {
            lists.addView(songList, Ui.lp(0, Ui.FILL, 1));
            lists.addView(partBox, Ui.lp(0, Ui.FILL, 1.25f, 0, 2, 8, 8));
        } else {
            lists.addView(songList, Ui.lp(Ui.FILL, 0, 1));
            lists.addView(partBox, Ui.lp(Ui.FILL, 0, 1.15f, 8, 2, 8, 8));
        }
        root.addView(lists, Ui.lp(Ui.FILL, 0, 1));
        empty = Ui.empty(a, R.drawable.ic_song, W.t("Пісенників ще немає"),
            W.t("Завантажте пісенники з GitHub або візьміть свій файл (.songbook, .vbm) — і пісні з'являться тут."),
            W.t("Вибрати пісенники"), () -> ModulesScreen.open(a));
        frame.addView(root, Ui.fill());
        frame.addView(empty, Ui.fill());
        reload();
        return frame;
    }

    void reload() {
        modules = App.library.modules(Library.SONGS);
        String wanted = Prefs.s("songModule", "");
        Library.Module pick = null;
        for (Library.Module m : modules) if (m.id.equals(wanted)) pick = m;
        if (pick == null && !modules.isEmpty()) pick = modules.get(0);
        // Вибраний пісенник лишається вибраним і тоді, коли згодом додадуть інші.
        if (pick != null && wanted.isEmpty()) Prefs.put("songModule", pick.id);
        if (module != null && pick != null && !module.id.equals(pick.id)) {
            song = null;
            parts = new ArrayList<>();
            part = -1;
        }
        module = pick;
        if (moduleBtn == null) return;
        Ui.setText(moduleBtn, module == null ? W.t("Пісенники…") : name(module));
        empty.setVisibility(module == null ? View.VISIBLE : View.GONE);
        ((View) moduleBtn.getParent().getParent()).setVisibility(module == null ? View.INVISIBLE : View.VISIBLE);
        find();
    }

    private static String name(Library.Module m) {
        return m.shortName == null || m.shortName.isEmpty() ? m.name : m.shortName;
    }

    static String clean(String text) {
        return text == null ? "" : text.replace("\r\n", "\n").replace('\r', '\n').trim();
    }

    private static boolean isChorus(String kind) {
        String k = kind == null ? "" : kind.toLowerCase(Locale.ROOT);
        return k.contains("присп") || k.contains("припев") || k.contains("chorus") || k.contains("refrain");
    }

    /// Список пісень за запитом: спершу номер і назва, потім — слова з тексту.
    private void find() {
        if (module == null) {
            songRows.set(new ArrayList<>());
            return;
        }
        String q = query == null ? "" : query.getText().toString().trim();
        List<Library.Song> found = App.library.songs(module.id, q, 4000);
        songRows.set(found);
        songRows.select(song == null ? -1 : indexOf(found, song.index));
        if (q.length() < 3 || q.matches("\\d+")) return;
        int run = ++searchRun;
        String id = module.id;
        new Thread(() -> {
            List<Modules.Hit> hits = Modules.searchSongText(id, q, 200);
            a.main.post(() -> {
                if (run != searchRun || module == null || !module.id.equals(id)) return;
                HashSet<Integer> have = new HashSet<>();
                for (Library.Song s : songRows.items) have.add(s.index);
                List<Library.Song> all = new ArrayList<>(songRows.items);
                List<Library.Song> titles = App.library.songs(id, "", 100000);
                for (Modules.Hit h : hits) {
                    if (have.contains(h.song)) continue;
                    for (Library.Song s : titles) if (s.index == h.song) all.add(s);
                }
                songRows.set(all);
            });
        }).start();
    }

    private static int indexOf(List<Library.Song> list, int songIndex) {
        for (int i = 0; i < list.size(); i++) if (list.get(i).index == songIndex) return i;
        return -1;
    }

    private void openSong(Library.Song s, int startPart) {
        song = s;
        parts = App.library.parts(module.id, s.index);
        partNames.clear();
        int verse = 0;
        for (Library.Part p : parts) {
            String kind = p.kind == null || p.kind.trim().isEmpty() ? W.t("Куплет") : p.kind.trim();
            // Куплети нумеруємо самі, якщо в пісеннику вони без номерів.
            if (!isChorus(kind) && !kind.matches(".*\\d.*") && kind.toLowerCase(Locale.ROOT).matches("(куплет|verse|strophe|vers).*")) {
                verse++;
                kind = kind + " " + verse;
            }
            partNames.add(kind);
        }
        partRows.set(parts);
        songRows.select(indexOf(songRows.items, s.index));
        if (songTitle != null) {
            songTitle.setText((s.index + 1) + ". " + s.title);
            partBox.setVisibility(View.VISIBLE);
        }
        choosePart(parts.isEmpty() ? -1 : Math.max(0, Math.min(startPart, parts.size() - 1)));
    }

    private void choosePart(int index) {
        part = index;
        page = 0;
        pages = new ArrayList<>();
        // Назви пісні в залі немає (лише «Куплет 1», «Приспів»), тож місце під заголовок не резервуємо.
        if (index >= 0 && index < parts.size()) pages = Render.pages(clean(parts.get(index).text), "", Style.SONG);
        partRows.select(index);
        if (partList != null && index >= 0) partList.smoothScrollToPosition(index);
    }

    private String heading() { return song == null ? "" : (song.index + 1) + ". " + song.title; }

    @Override
    Slide current() {
        if (song == null || part < 0 || pages.isEmpty()) return null;
        String footer = partNames.get(part) + (pages.size() > 1 ? " " + (page + 1) + "/" + pages.size() : "");
        // Назву пісні зал не бачить: вона лише в назві слайда (Історія, План, передпоказ під картинкою).
        Slide s = Slide.text(Style.SONG, "", pages.get(page), footer);
        s.label = heading();
        return s;
    }

    @Override
    boolean step(int delta) {
        if (song == null || parts.isEmpty()) return false;
        if (delta > 0 && page + 1 < pages.size()) {
            page++;
            return true;
        }
        if (delta < 0 && page > 0) {
            page--;
            return true;
        }
        int next = part + (delta > 0 ? 1 : -1);
        if (next < 0 || next >= parts.size()) return false;
        choosePart(next);
        if (delta < 0) page = Math.max(0, pages.size() - 1);
        return true;
    }

    @Override
    boolean rewind() {
        if (song == null || parts.isEmpty()) return false;
        choosePart(0);
        return true;
    }

    @Override
    Plan.Item item() {
        if (module == null || song == null) return null;
        Plan.Item it = new Plan.Item();
        it.kind = key();
        it.title = "♪ " + heading() + " · " + name(module);
        try {
            it.data = new JSONObject().put("module", module.id).put("song", song.index).put("title", song.title);
        } catch (Exception ignored) { }
        return it;
    }

    @Override
    boolean open(Plan.Item it) {
        view();
        Library.Module m = App.library.module(it.data.optString("module"));
        if (m == null) return false;
        if (module == null || !m.id.equals(module.id)) {
            module = m;
            Prefs.put("songModule", m.id);
            Ui.setText(moduleBtn, name(m));
            if (query.getText().length() > 0) query.setText(""); else find();
        }
        int index = it.data.optInt("song", -1);
        for (Library.Song s : App.library.songs(m.id, "", 100000)) {
            if (s.index == index) {
                openSong(s, 0);
                int at = indexOf(songRows.items, s.index);
                if (at >= 0) songList.setSelection(at);
                return !parts.isEmpty();
            }
        }
        return false;
    }

    /// Для перевірок: вибрати пісенник за його номером у бібліотеці.
    void use(String id) {
        view();
        Prefs.put("songModule", id);
        reload();
    }

    /// Для перевірок: знайти пісню за запитом і відкрити першу.
    void probe(String text) {
        view();
        query.setText(text);
        a.main.postDelayed(() -> {
            if (songRows.items.isEmpty()) return;
            openSong(songRows.items.get(0), 0);
            a.select(this, false);
        }, 600);
    }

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
        names[modules.size()] = W.t("＋ Інші пісенники…");
        Ui.pick(a, W.t("Пісенник"), names, checked, i -> {
            if (i >= modules.size()) {
                ModulesScreen.open(a);
                return;
            }
            module = modules.get(i);
            Prefs.put("songModule", module.id);
            Ui.setText(moduleBtn, name(module));
            song = null;
            parts = new ArrayList<>();
            partRows.set(parts);
            part = -1;
            songTitle.setText("");
            find();
        });
    }
}
