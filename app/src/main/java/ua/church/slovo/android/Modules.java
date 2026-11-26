package ua.church.slovo.android;

import android.content.Context;
import android.database.Cursor;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/// Модулі програми: переклади Біблії, пісенники й фони — з GitHub і з файлів.
///
/// Джерело в мережі — той самий каталог ресурсів, що й у «Слова» для
/// комп'ютера (`roman885-85/slovo-resources`, файл catalog.json): у кожного
/// ресурсу є версія, тож видно, що оновилось, і оновити можна одним дотиком
/// або автоматично. З файла береться все, що читає «Слово»: модулі «Цитати
/// з Біблії» (zip), MyBible (.SQLite3), пісенники .songbook і .vbm.
final class Modules {

    static final String CATALOG = "https://raw.githubusercontent.com/roman885-85/slovo-resources/main/catalog.json";
    /// Версія перекладу Куліша, вкладеного в пакет, — за каталогом на день збірки.
    private static final String BUNDLED_ID = "bible:UA_Kulish", BUNDLED_VERSION = "adb6e2c43eca";

    static final class Item {
        String id = "", kind = "", title = "", subtitle = "", language = "", url = "", version = "", fileName = "";
        long size;
    }

    interface Progress { void on(String text); }

    private Modules() { }

    // MARK: Перший запуск

    /// Вкласти переклад із пакета (щоб Біблія працювала одразу й без мережі)
    /// і забрати файли з теки «Inbox» — туди модулі можна скинути кабелем.
    static void firstRun(Context context, Progress progress) {
        Library lib = App.library;
        if (!Prefs.b("bundled", false)) {
            File zip = new File(context.getCacheDir(), "UA_Kulish.zip");
            try {
                progress.on(W.t("Готую переклад Біблії…"));
                try (InputStream in = context.getAssets().open("UA_Kulish.zip"); OutputStream out = new FileOutputStream(zip)) {
                    copy(in, out, null, 0);
                }
                ModuleReaders.importBibleQuoteZip(lib, zip, BUNDLED_ID, "bundled", context.getCacheDir());
                Prefs.put("ver:" + BUNDLED_ID, BUNDLED_VERSION);
                Prefs.put("bundled", true);
            } catch (Exception e) {
                progress.on(W.t("Переклад із пакета не прочитався: ") + e.getMessage());
            } finally {
                //noinspection ResultOfMethodCallIgnored
                zip.delete();
            }
        }
        File inbox = inbox(context);
        File[] files = inbox == null ? null : inbox.listFiles();
        if (files != null) {
            for (File f : files) {
                if (!f.isFile()) continue;
                try {
                    progress.on(W.f("Читаю «%s»…", f.getName()));
                    importFile(context, f, f.getName(), "file");
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                } catch (Exception e) {
                    progress.on("«" + f.getName() + "»: " + e.getMessage());
                }
            }
        }
    }

    /// Тека, куди модулі можна покласти кабелем чи файловим менеджером:
    /// Android/data/ua.church.slovo.android/files/Inbox.
    static File inbox(Context context) {
        File f = context.getExternalFilesDir("Inbox");
        if (f != null) {
            //noinspection ResultOfMethodCallIgnored
            f.mkdirs();
        }
        return f;
    }

    // MARK: З файла

    /// Узяти модуль із файла будь-якого знайомого формату. Повертає назву модуля.
    static String importFile(Context context, File file, String name, String source) throws IOException {
        return importFile(context, file, name, source, null);
    }

    private static String importFile(Context context, File file, String name, String source, String forcedId) throws IOException {
        Library lib = App.library;
        String lower = name.toLowerCase(Locale.ROOT);
        String base = name.replaceAll("(?i)\\.(zip|songbook|vbm|sqlite3|sqlite)$", "");
        if (lower.endsWith(".songbook")) {
            String id = forcedId != null ? forcedId : "songbook:" + base;
            return songbook(lib, ModuleReaders.readAll(file), base, id, source);
        }
        if (lower.endsWith(".vbm")) {
            String id = ModuleReaders.importVbm(lib, ModuleReaders.readAll(file), base, source, "");
            return title(id);
        }
        if (lower.endsWith(".sqlite3") || lower.endsWith(".sqlite")) {
            String id = forcedId != null ? forcedId : "bible:" + base;
            ModuleReaders.importMyBible(lib, file, id, source);
            return title(id);
        }
        if (lower.endsWith(".zip")) {
            File folder = new File(context.getCacheDir(), "mod-" + System.nanoTime());
            try {
                ModuleReaders.unzip(file, folder);
                File ini = ModuleReaders.findIni(folder, 0);
                if (ini != null) {
                    String id = forcedId != null ? forcedId : "bible:" + base;
                    ModuleReaders.importBibleQuoteFolder(lib, ini, id, source, "");
                    return title(id);
                }
                List<File> inner = new ArrayList<>();
                collect(folder, inner, 0);
                String done = null;
                for (File f : inner) {
                    String n = f.getName().toLowerCase(Locale.ROOT);
                    if (n.endsWith(".songbook") || n.endsWith(".vbm") || n.endsWith(".sqlite3")) {
                        done = importFile(context, f, f.getName(), source, forcedId);
                    }
                }
                if (done == null) throw new ModuleReaders.Refused(W.t("В архіві немає ні перекладу, ні пісенника"));
                return done;
            } finally {
                ModuleReaders.deleteTree(folder);
            }
        }
        throw new ModuleReaders.Refused(W.t("Незнайомий формат файла. Підходять: .zip («Цитата з Біблії»), .SQLite3 (MyBible), .songbook, .vbm"));
    }

    private static void collect(File folder, List<File> out, int depth) {
        File[] files = folder.listFiles();
        if (files == null || depth > 4) return;
        for (File f : files) {
            if (f.isDirectory()) collect(f, out, depth + 1); else out.add(f);
        }
    }

    private static String title(String id) {
        Library.Module m = App.library.module(id);
        return m == null ? id : m.name;
    }

    /// Пісенник у форматі «Слова» (.songbook, JSON).
    private static String songbook(Library lib, byte[] data, String base, String id, String source) throws IOException {
        JSONObject o;
        try {
            o = new JSONObject(new String(data, StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new ModuleReaders.Refused("«" + base + W.t("»: файл пошкоджено"));
        }
        if (!"slovo-songbook".equals(o.optString("format"))) throw new ModuleReaders.Refused("«" + base + W.t("»: це не пісенник «Слова»"));
        String title = o.optString("title");
        Library.Writer w = lib.write(id, Library.SONGS, title.isEmpty() ? base : title, o.optString("shortName"), source, "");
        try {
            JSONArray songs = o.optJSONArray("songs");
            for (int i = 0; songs != null && i < songs.length(); i++) {
                JSONObject s = songs.getJSONObject(i);
                w.song(i, s.optString("title"));
                JSONArray parts = s.optJSONArray("parts");
                for (int p = 0; parts != null && p < parts.length(); p++) {
                    JSONObject part = parts.getJSONObject(p);
                    w.part(i, p, part.optString("kind"), part.optString("text"));
                }
            }
            if (w.songs == 0) throw new ModuleReaders.Refused("«" + base + W.t("»: у пісеннику немає пісень"));
            w.commit();
        } catch (IOException e) {
            w.abort();
            throw e;
        } catch (Exception e) {
            w.abort();
            throw new ModuleReaders.Refused("«" + base + W.t("»: файл пошкоджено"));
        }
        return title.isEmpty() ? base : title;
    }

    // MARK: Каталог на GitHub

    private static File catalogFile() { return new File(App.dir("catalog"), "catalog.json"); }

    /// Каталог із мережі; копія лягає на диск — щоб список було видно й без зв'язку.
    static List<Item> fetchCatalog() throws IOException {
        byte[] data = http(CATALOG);
        List<Item> items = parse(new String(data, StandardCharsets.UTF_8));
        if (items.isEmpty()) throw new IOException(W.t("Каталог порожній або пошкоджений"));
        try (FileOutputStream out = new FileOutputStream(catalogFile())) { out.write(data); }
        Prefs.put("catalogAt", System.currentTimeMillis());
        return items;
    }

    static List<Item> cachedCatalog() {
        try {
            return parse(new String(ModuleReaders.readAll(catalogFile()), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private static List<Item> parse(String json) {
        List<Item> out = new ArrayList<>();
        try {
            JSONArray items = new JSONObject(json).optJSONArray("items");
            for (int i = 0; items != null && i < items.length(); i++) {
                JSONObject o = items.getJSONObject(i);
                Item it = new Item();
                it.id = o.optString("id");
                it.kind = o.optString("kind");
                it.title = o.optString("title");
                it.subtitle = o.optString("subtitle");
                it.language = o.optString("language");
                it.url = o.optString("url");
                it.version = o.optString("version");
                it.fileName = o.optString("fileName");
                it.size = o.optLong("size");
                if (!it.id.isEmpty() && !it.url.isEmpty()) out.add(it);
            }
        } catch (Exception ignored) { }
        return out;
    }

    static String installedVersion(String id) { return Prefs.s("ver:" + id, ""); }

    static boolean installed(Item it) {
        if ("backgrounds".equals(it.kind)) return !installedVersion(it.id).isEmpty();
        return App.library.module(it.id) != null;
    }

    static boolean hasUpdate(Item it) {
        // Модуль, узятий із файла, версії не має — «оновленням» його не вважаємо, поки людина сама не поставить з каталогу.
        String have = installedVersion(it.id);
        return installed(it) && !it.version.isEmpty() && !have.isEmpty() && !it.version.equals(have);
    }

    /// Скільки встановлених модулів мають новішу версію в каталозі.
    static int updates(List<Item> catalog) {
        int n = 0;
        for (Item it : catalog) if (supported(it) && hasUpdate(it)) n++;
        return n;
    }

    static boolean supported(Item it) {
        return "bible".equals(it.kind) || "songbook".equals(it.kind) || "backgrounds".equals(it.kind);
    }

    /// Завантажити й поставити ресурс (або оновити встановлений).
    static void install(Context context, Item it, Progress progress) throws IOException {
        File zip = new File(context.getCacheDir(), "dl-" + System.nanoTime() + ".zip");
        try {
            download(it.url, zip, progress, it.size);
            progress.on(W.t("Встановлюю…"));
            if ("backgrounds".equals(it.kind)) {
                File target = backgrounds();
                File tmp = new File(context.getCacheDir(), "bg-" + System.nanoTime());
                try {
                    ModuleReaders.unzip(zip, tmp);
                    List<File> files = new ArrayList<>();
                    collect(tmp, files, 0);
                    for (File f : files) {
                        String n = f.getName().toLowerCase(Locale.ROOT);
                        if (!(n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp"))) continue;
                        try (InputStream in = new java.io.FileInputStream(f); OutputStream out = new FileOutputStream(new File(target, f.getName()))) {
                            copy(in, out, null, 0);
                        }
                    }
                } finally {
                    ModuleReaders.deleteTree(tmp);
                }
            } else {
                String name = "songbook".equals(it.kind) ? it.fileName + ".zip" : it.fileName + ".zip";
                importFile(context, zip, name, "github", it.id);
            }
            Prefs.put("ver:" + it.id, it.version);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            zip.delete();
        }
    }

    /// Тека з картинками тла (з каталогу й свої).
    static File backgrounds() { return App.dir("backgrounds"); }

    // MARK: Мережа

    static byte[] http(String address) throws IOException {
        HttpURLConnection c = open(address);
        try (InputStream in = c.getInputStream()) {
            return ModuleReaders.readAll(in);
        } finally {
            c.disconnect();
        }
    }

    private static HttpURLConnection open(String address) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "Slovo-Android/" + App.version());
        int code = c.getResponseCode();
        if (code != 200) {
            c.disconnect();
            throw new IOException(W.f("сервер відповів %d", code));
        }
        return c;
    }

    static void download(String address, File target, Progress progress, long expected) throws IOException {
        HttpURLConnection c = open(address);
        long total = c.getContentLength() > 0 ? c.getContentLength() : expected;
        try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(target)) {
            copy(in, out, progress, total);
        } finally {
            c.disconnect();
        }
    }

    private static void copy(InputStream in, OutputStream out, Progress progress, long total) throws IOException {
        byte[] buffer = new byte[65536];
        long done = 0, shown = 0;
        int n;
        while ((n = in.read(buffer)) > 0) {
            out.write(buffer, 0, n);
            done += n;
            if (progress != null && done - shown > 200_000) {
                shown = done;
                progress.on(total > 0 ? W.f("Завантажую… %d %%", (int) (done * 100 / total))
                    : W.f("Завантажую… %d КБ", (int) (done / 1024)));
            }
        }
    }

    // MARK: Пошук у текстах

    static final class Hit {
        int book, chapter, verse, song, part;
        String text = "";
    }

    /// Вірші перекладу, де є всі слова запиту.
    static List<Hit> searchVerses(String module, String query, int limit) {
        List<Hit> out = new ArrayList<>();
        String[] words = Library.fold(query).split(" ");
        if (words.length == 0 || words[0].isEmpty()) return out;
        try (Cursor c = App.library.getReadableDatabase().rawQuery(
                "SELECT book, chapter, verse, text FROM verses WHERE module = ? ORDER BY book, chapter, verse", new String[] {module})) {
            while (c.moveToNext() && out.size() < limit) {
                String text = c.getString(3);
                if (!matches(Library.fold(text), words)) continue;
                Hit h = new Hit();
                h.book = c.getInt(0);
                h.chapter = c.getInt(1);
                h.verse = c.getInt(2);
                h.text = text;
                out.add(h);
            }
        }
        return out;
    }

    /// Пісні, у тексті яких є всі слова запиту (одна пісня — один рядок).
    static List<Hit> searchSongText(String module, String query, int limit) {
        List<Hit> out = new ArrayList<>();
        String[] words = Library.fold(query).split(" ");
        if (words.length == 0 || words[0].isEmpty()) return out;
        int last = -1;
        try (Cursor c = App.library.getReadableDatabase().rawQuery(
                "SELECT song, idx, text FROM parts WHERE module = ? ORDER BY song, idx", new String[] {module})) {
            while (c.moveToNext() && out.size() < limit) {
                int song = c.getInt(0);
                if (song == last) continue;
                String text = c.getString(2);
                if (!matches(Library.fold(text), words)) continue;
                Hit h = new Hit();
                h.song = song;
                h.part = c.getInt(1);
                h.text = text;
                out.add(h);
                last = song;
            }
        }
        return out;
    }

    private static boolean matches(String folded, String[] words) {
        for (String w : words) if (!w.isEmpty() && !folded.contains(w)) return false;
        return true;
    }
}
