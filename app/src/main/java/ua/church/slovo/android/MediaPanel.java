package ua.church.slovo.android;

import android.net.Uri;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/// Вкладка «Медіа»: список відтворення з відео, звуку, мережевих потоків і YouTube.
///
/// Відео йде в зал; звук грає під тим, що вже показано (фонограма під
/// піснею, музика під слайд-шоу). Посилання YouTube грає офіційний
/// вбудований програвач — як у «Слові» для комп'ютера. Повтор — одного чи
/// всього списку, «далі сама» — наступна доріжка після кінця поточної.
final class MediaPanel extends Panel implements Media.Listener {

    static final class Entry {
        String uri = "", title = "", kind = "video";   // video, audio, youtube

        JSONObject json() throws Exception { return new JSONObject().put("uri", uri).put("title", title).put("kind", kind); }

        static Entry from(JSONObject o) {
            Entry e = new Entry();
            e.uri = o.optString("uri");
            e.title = o.optString("title");
            e.kind = o.optString("kind", "video");
            return e;
        }
    }

    private final ArrayList<Entry> entries = new ArrayList<>();
    private int index = -1;
    /// Доріжку відкрив План — тоді стрілки не гортають список медіа, а ведуть План далі.
    private boolean fromPlan;
    private boolean seeking;

    private ListView list;
    private android.widget.ImageView playBtn;
    private TextView timeLabel, repeatBtn, nextBtn, nowLabel, viaLabel;
    private View empty;
    private SeekBar seek, volume;
    private final Runnable tick = this::tick;

    private final Ui.Rows<Entry> rows = new Ui.Rows<Entry>() {
        @Override
        String title(Entry e) { return e.title; }

        @Override
        String badge(Entry e) { return "youtube".equals(e.kind) ? "YT" : "audio".equals(e.kind) ? "♫" : "▶"; }

        @Override
        String sub(Entry e) { return "youtube".equals(e.kind) ? e.uri : ""; }

        @Override
        int color(Entry e) { return playingEntry(e) ? 0xFF6FE3A1 : Ui.TEXT; }
    };

    MediaPanel(MainActivity a) {
        super(a);
        try {
            JSONArray saved = new JSONArray(Prefs.s("mediaList", "[]"));
            for (int i = 0; i < saved.length(); i++) entries.add(Entry.from(saved.getJSONObject(i)));
        } catch (Exception ignored) { }
        Media.I.add(this);
    }

    private static String icon(Entry e) {
        return "youtube".equals(e.kind) ? "▶" : "audio".equals(e.kind) ? "♫" : "🎬";
    }

    private boolean playingEntry(Entry e) {
        Media m = Media.I;
        if (!m.loaded()) return false;
        return "youtube".equals(e.kind) ? m.onYoutube() && m.ytId.equals(Yt.id(e.uri)) : !m.onYoutube() && m.uri.equals(e.uri);
    }

    @Override
    String title() { return W.t("Медіа"); }

    @Override
    String key() { return "media"; }

    @Override
    int icon() { return R.drawable.ic_media; }

    @Override
    View build() {
        LinearLayout root = Ui.col(a);
        LinearLayout top = Ui.row(a);
        top.setPadding(Ui.dp(8), Ui.dp(2), Ui.dp(8), Ui.dp(2));
        top.addView(Ui.button(a, R.drawable.ic_folder, W.t("Файли"), Ui.CARD2, this::addFiles), Ui.lp(0, Ui.dp(46), 1, 3));
        top.addView(Ui.button(a, R.drawable.ic_link, W.t("Посилання, YouTube"), Ui.CARD2, this::askLink), Ui.lp(0, Ui.dp(46), 1.7f, 3));
        top.addView(Ui.iconButton(a, R.drawable.ic_delete, Ui.CARD2, () -> {
            if (!entries.isEmpty()) Ui.confirm(a, W.t("Прибрати все зі списку медіа?"), () -> {
                entries.clear();
                index = -1;
                store();
            });
        }), Ui.lp(Ui.dp(46), Ui.dp(46), 0, 3));
        android.widget.FrameLayout middle = new android.widget.FrameLayout(a);
        list = Ui.list(a, rows);
        list.setOnItemClickListener((p, v, i, id) -> {
            boolean again = index == i;
            fromPlan = false;
            index = i;
            rows.select(i);
            if (again) start(); else a.select(this, false);
        });
        list.setOnItemLongClickListener((p, v, i, id) -> {
            itemMenu(i);
            return true;
        });
        empty = Ui.empty(a, R.drawable.ic_media, W.t("Список медіа порожній"),
            W.t("Додайте відео чи звук з пристрою або вставте посилання — YouTube, потік чи файл у мережі. Посиланням можна й «Поділитися» з YouTube просто в «Слово»."),
            null, null);
        middle.addView(list, Ui.fill());
        middle.addView(empty, Ui.fill());

        // Програвач: картка з назвою, смугою часу й кнопками.
        LinearLayout player = Ui.card(a);
        player.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(8));
        nowLabel = Ui.label(a, "", 13.5f, Ui.TEXT);
        nowLabel.setTypeface(Ui.MEDIUM);
        nowLabel.setPadding(Ui.dp(6), 0, Ui.dp(6), 0);
        nowLabel.setMaxLines(1);
        nowLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        seek = new SeekBar(a);
        seek.setMax(1000);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean user) {
                if (user) timeLabel.setText(Ui.clock((int) ((long) Media.I.duration() * progress / 1000)) + " / " + Ui.clock(Media.I.duration()));
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) { seeking = true; }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                seeking = false;
                Media.I.seekTo((int) ((long) Media.I.duration() * bar.getProgress() / 1000));
            }
        });
        LinearLayout transport = Ui.row(a);
        transport.setGravity(android.view.Gravity.CENTER_VERTICAL);
        // Час — у рядку з назвою, праворуч, одним рядком: поруч із кнопками на вузькому екрані (планшетна розкладка
        // на телефоні) він стискався до «0:0 / 0 / 0:0 / 0» у чотири рядки.
        timeLabel = Ui.label(a, "0:00 / 0:00", 12.5f, Ui.DIM);
        timeLabel.setMaxLines(1);
        timeLabel.setPadding(Ui.dp(6), 0, Ui.dp(6), 0);
        View lead = new View(a);
        transport.addView(lead, Ui.lp(0, 1, 1));
        transport.addView(Ui.iconButton(a, R.drawable.ic_prev, Ui.CARD2, () -> jump(-1)), Ui.lp(Ui.dp(46), Ui.dp(46), 0, 3));
        playBtn = Ui.iconButton(a, R.drawable.ic_play, Ui.ACCENT, this::playPause);
        playBtn.setBackground(Ui.ripple(Ui.gradient(Ui.ACCENT, Ui.ACCENT2, 28), 28));
        transport.addView(playBtn, Ui.lp(Ui.dp(56), Ui.dp(56), 0, 5));
        transport.addView(Ui.iconButton(a, R.drawable.ic_next, Ui.CARD2, () -> jump(1)), Ui.lp(Ui.dp(46), Ui.dp(46), 0, 3));
        transport.addView(Ui.iconButton(a, R.drawable.ic_stop, Ui.CARD2, this::stopAll), Ui.lp(Ui.dp(46), Ui.dp(46), 0, 3));
        View spacer = new View(a);
        transport.addView(spacer, Ui.lp(0, 1, 1));

        // Повтор і «далі саме» — двома плитками на всю ширину, гучність — окремим рядом:
        // на вузькому екрані жодна з них не стискається до нуля.
        LinearLayout rules = Ui.row(a);
        rules.setGravity(android.view.Gravity.CENTER_VERTICAL);
        LinearLayout loud = Ui.row(a);
        loud.setGravity(android.view.Gravity.CENTER_VERTICAL);
        repeatBtn = Ui.chip(a, R.drawable.ic_repeat, "", () -> {
            Prefs.put("mediaRepeat", (Prefs.i("mediaRepeat", 0) + 1) % 3);
            labels();
        });
        nextBtn = Ui.chip(a, R.drawable.ic_next, "", () -> {
            Prefs.put("mediaAutoNext", !Prefs.b("mediaAutoNext", true));
            labels();
        });
        repeatBtn.setEllipsize(android.text.TextUtils.TruncateAt.END);
        nextBtn.setEllipsize(android.text.TextUtils.TruncateAt.END);
        rules.addView(repeatBtn, Ui.lp(0, Ui.dp(38), 1, 0, 0, 3, 0));
        rules.addView(nextBtn, Ui.lp(0, Ui.dp(38), 1, 3, 0, 0, 0));
        loud.addView(Ui.image(a, R.drawable.ic_volume, Ui.DIM, 20), Ui.lp(Ui.dp(26), Ui.dp(36), 0));
        volume = new SeekBar(a);
        volume.setMax(100);
        volume.setProgress(Media.I.volumePercent());
        volume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean user) {
                if (user) Media.I.setVolume(progress);
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) { }

            @Override
            public void onStopTrackingTouch(SeekBar bar) { }
        });
        loud.addView(volume, Ui.lp(0, Ui.dp(36), 1));
        LinearLayout nowRow = Ui.row(a);
        nowRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        nowRow.addView(nowLabel, Ui.lp(0, Ui.WRAP, 1));
        nowRow.addView(timeLabel, Ui.lp(Ui.WRAP, Ui.WRAP, 0));
        player.addView(nowRow, Ui.lp(Ui.FILL, Ui.WRAP, 0));
        // Чим грає ролик YouTube: «yt-dlp · 720p» (повна картинка скрізь) чи вбудованим програвачем — і чому.
        viaLabel = Ui.label(a, "", 12, Ui.DIM);
        viaLabel.setPadding(Ui.dp(6), Ui.dp(1), Ui.dp(6), 0);
        viaLabel.setMaxLines(2);
        viaLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        viaLabel.setVisibility(View.GONE);
        player.addView(viaLabel, Ui.lp(Ui.FILL, Ui.WRAP, 0));
        player.addView(seek, Ui.lp(Ui.FILL, Ui.dp(30), 0));
        player.addView(transport);
        player.addView(rules);
        player.addView(loud);

        root.addView(top);
        root.addView(middle, Ui.lp(Ui.FILL, 0, 1));
        root.addView(player, Ui.lp(Ui.FILL, Ui.WRAP, 0, 8, 2, 8, 8));
        rows.set(entries);
        rows.select(index);
        empty.setVisibility(entries.isEmpty() ? View.VISIBLE : View.GONE);
        labels();
        return root;
    }

    @Override
    void shown() {
        a.main.removeCallbacks(tick);
        a.main.post(tick);
    }

    private void labels() {
        if (repeatBtn == null) return;
        String[] repeats = {W.t("Без повтору"), W.t("Повтор списку"), W.t("Повтор однієї")};
        int repeat = Prefs.i("mediaRepeat", 0);
        Ui.chipState(repeatBtn, repeats[repeat], repeat > 0, Ui.ACCENT);
        Ui.chipState(nextBtn, W.t("Далі сама"), Prefs.b("mediaAutoNext", true), Ui.GREEN);
    }

    private void tick() {
        a.main.removeCallbacks(tick);
        if (playBtn == null) return;
        Media m = Media.I;
        playBtn.setImageDrawable(Ui.icon(a, m.playing() ? R.drawable.ic_pause : R.drawable.ic_play, 0xFFFFFFFF, 28));
        int dur = m.duration(), pos = m.position();
        if (!seeking) {
            seek.setProgress(dur > 0 ? (int) ((long) pos * 1000 / dur) : 0);
            timeLabel.setText(Ui.clock(pos) + " / " + Ui.clock(dur));
        }
        nowLabel.setText(m.error.isEmpty() ? m.title : W.t("Помилка відтворення: ") + explain(m.error));
        nowLabel.setTextColor(m.error.isEmpty() ? Ui.TEXT : Ui.LIVE);
        // Власник заборонив вбудовування — ролик усе одно можна відкрити в самому YouTube (на цьому пристрої, не в залі).
        boolean blocked = m.youtube && !m.ytId.isEmpty() && (m.error.equals("YouTube 101") || m.error.equals("YouTube 150"));
        nowLabel.setMaxLines(blocked ? 3 : 1);
        nowLabel.setOnClickListener(blocked ? v -> {
            try {
                a.startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse("https://www.youtube.com/watch?v=" + m.ytId)));
            } catch (Exception ignored) { }
        } : null);
        if (m.error.isEmpty() && m.title.isEmpty()) nowLabel.setText(W.t("Нічого не грає"));
        boolean via = m.onYoutube() && !m.ytVia.isEmpty();
        viaLabel.setVisibility(via ? View.VISIBLE : View.GONE);
        if (via) {
            viaLabel.setText(m.ytVia);
            viaLabel.setTextColor(m.ytStream ? Ui.GREEN : Ui.DIM);
        }
        if (a.active == this) a.main.postDelayed(tick, 500);
    }

    private static String explain(String error) {
        if (error.equals("YouTube 101") || error.equals("YouTube 150")) return W.t("власник ролика заборонив показ поза YouTube — торкніться, щоб відкрити в самому YouTube");
        if (error.equals("YouTube 100")) return W.t("ролик вилучено або він закритий");
        if (error.equals("YouTube -1")) return W.t("немає зв'язку з YouTube");
        return error;
    }

    @Override
    public void onMedia() {
        rows.notifyDataSetChanged();
        if (a.active == this) tick();
    }

    private void store() {
        JSONArray out = new JSONArray();
        try {
            for (Entry e : entries) out.put(e.json());
        } catch (Exception ignored) { }
        Prefs.put("mediaList", out.toString());
        rows.set(entries);
        rows.select(index);
        if (empty != null) empty.setVisibility(entries.isEmpty() ? View.VISIBLE : View.GONE);
    }

    // MARK: Додавання

    private void addFiles() {
        a.pickFiles(new String[] {"video/*", "audio/*"}, true, data -> {
            for (String uri : a.uris(data)) {
                Entry e = new Entry();
                e.uri = uri;
                e.title = a.fileName(uri);
                e.kind = Server.mime(uri).startsWith("audio") || isAudioName(e.title) ? "audio" : "video";
                entries.add(e);
            }
            store();
        });
    }

    private static boolean isAudioName(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".mp3") || n.endsWith(".m4a") || n.endsWith(".wav") || n.endsWith(".flac") || n.endsWith(".ogg") || n.endsWith(".aac") || n.endsWith(".opus");
    }

    private void askLink() {
        Ui.prompt(a, W.t("Посилання: YouTube, потік або файл у мережі"), "", false, this::addLink);
    }

    /// Додати посилання (також із «Поділитися» в YouTube чи браузері).
    void addLink(String text) {
        String link = text.trim();
        int at = link.indexOf("http");
        if (at > 0) link = link.substring(at);
        int end = link.indexOf(' ');
        if (end > 0) link = link.substring(0, end);
        if (!link.startsWith("http")) {
            Ui.toast(a, W.t("Це не схоже на посилання"));
            return;
        }
        Entry e = new Entry();
        e.uri = link;
        String id = Yt.id(link);
        if (id != null) {
            e.kind = "youtube";
            e.title = "YouTube " + id;
            fetchTitle(e);
        } else {
            e.kind = isAudioName(link) ? "audio" : "video";
            String last = Uri.parse(link).getLastPathSegment();
            e.title = last == null || last.isEmpty() ? link : last;
        }
        entries.add(e);
        index = entries.size() - 1;
        fromPlan = false;
        store();
        a.select(this, false);
    }

    /// Назва ролика — з відкритої довідки YouTube (oEmbed), без ключів.
    private void fetchTitle(Entry e) {
        new Thread(() -> {
            try {
                String json = new String(Modules.http("https://www.youtube.com/oembed?format=json&url="
                    + java.net.URLEncoder.encode(e.uri, "UTF-8")), StandardCharsets.UTF_8);
                String title = new JSONObject(json).optString("title");
                if (!title.isEmpty()) a.main.post(() -> {
                    e.title = title;
                    store();
                });
            } catch (Exception ignored) { }
        }).start();
    }

    /// Для перевірок: додати файл за шляхом і вибрати його.
    void probe(String path) {
        view();
        Entry e = new Entry();
        e.uri = path;
        e.title = new java.io.File(path).getName();
        e.kind = isAudioName(e.title) ? "audio" : "video";
        entries.add(e);
        index = entries.size() - 1;
        fromPlan = false;
        store();
        a.select(this, false);
    }

    private void itemMenu(int i) {
        Entry e = entries.get(i);
        Ui.menu(a, e.title, new String[] {W.t("Вище"), W.t("Нижче"), W.t("Перейменувати…"), W.t("Вилучити")}, action -> {
            if (action == 0 && i > 0) {
                entries.remove(i);
                entries.add(i - 1, e);
            } else if (action == 1 && i + 1 < entries.size()) {
                entries.remove(i);
                entries.add(i + 1, e);
            } else if (action == 2) {
                Ui.prompt(a, W.t("Назва"), e.title, false, name -> {
                    if (!name.trim().isEmpty()) e.title = name.trim();
                    store();
                });
                return;
            } else if (action == 3) {
                entries.remove(i);
                if (index >= entries.size()) index = entries.size() - 1;
            }
            store();
        });
    }

    // MARK: Відтворення

    private Entry chosen() { return index >= 0 && index < entries.size() ? entries.get(index) : null; }

    /// Запустити вибране: відео й YouTube — у зал, звук — під тим, що в залі.
    private void start() {
        Entry e = chosen();
        if (e == null) return;
        if ("audio".equals(e.kind)) {
            Media.I.onEnd = this::ended;
            Media.I.open(e.uri, e.title, false, true);
        } else {
            a.select(this, true);
        }
    }

    private void playPause() {
        Media m = Media.I;
        Entry e = chosen();
        if (m.loaded() && (e == null || playingEntry(e))) m.toggle();
        else start();
    }

    private void stopAll() {
        Media.I.stop();
        if (Stage.live != null && Stage.live.isMedia()) Stage.clear();
    }

    private void jump(int delta) {
        if (entries.isEmpty()) return;
        fromPlan = false;
        index = Math.max(0, Math.min(entries.size() - 1, index + delta));
        rows.select(index);
        start();
    }

    @Override
    void wentLive() {
        Entry e = chosen();
        if (e == null) return;
        Media.I.onEnd = this::ended;
        if ("youtube".equals(e.kind)) {
            String id = Yt.id(e.uri);
            if (id != null) Media.I.openYoutube(id, e.title, Yt.start(e.uri));
        } else if (!"audio".equals(e.kind)) {
            Media.I.open(e.uri, e.title, true, true);
        }
    }

    /// Доріжка скінчилась: повтор, наступна або далі за Планом.
    private void ended() {
        if (a.planRunning && fromPlan) {
            a.mediaEnded();
            return;
        }
        int repeat = Prefs.i("mediaRepeat", 0);
        if (repeat == 2) {
            start();
            return;
        }
        if (!Prefs.b("mediaAutoNext", true)) return;
        if (index + 1 < entries.size()) index++;
        else if (repeat == 1 && !entries.isEmpty()) index = 0;
        else return;
        rows.select(index);
        start();
    }

    @Override
    boolean endsItself() { return true; }

    @Override
    boolean playWithoutSlide() {
        Entry e = chosen();
        if (e == null || !"audio".equals(e.kind)) return false;
        start();
        return true;
    }

    @Override
    Slide current() {
        Entry e = chosen();
        if (e == null || "audio".equals(e.kind)) return null;
        if ("youtube".equals(e.kind)) {
            String id = Yt.id(e.uri);
            // Вибрали в «Далі» — yt-dlp дістає потік заздалегідь, щоб «Показати» пішло одразу.
            YtDlp.prefetch(id);
            return id == null ? null : Slide.youtube(id, e.title);
        }
        return Slide.video(e.uri, e.title);
    }

    @Override
    boolean step(int delta) {
        if (fromPlan) return false;
        int next = index + (delta > 0 ? 1 : -1);
        if (next < 0 || next >= entries.size()) return false;
        index = next;
        rows.select(index);
        Entry e = chosen();
        if (e != null && "audio".equals(e.kind)) start();
        return e != null && !"audio".equals(e.kind);
    }

    @Override
    Plan.Item item() {
        Entry e = chosen();
        if (e == null) return null;
        Plan.Item it = new Plan.Item();
        it.kind = key();
        it.title = icon(e) + " " + e.title;
        try {
            it.data = e.json();
        } catch (Exception ignored) { }
        return it;
    }

    @Override
    boolean open(Plan.Item it) {
        view();
        Entry want = Entry.from(it.data);
        int at = -1;
        for (int i = 0; i < entries.size(); i++) if (entries.get(i).uri.equals(want.uri)) at = i;
        if (at < 0) {
            entries.add(want);
            at = entries.size() - 1;
            store();
        }
        index = at;
        fromPlan = true;
        rows.select(index);
        if ("audio".equals(want.kind)) {
            // Звук зі слайдом не пов'язаний: грає одразу, зал лишається як був.
            start();
            return true;
        }
        return current() != null;
    }

    List<Entry> entries() { return entries; }
}
