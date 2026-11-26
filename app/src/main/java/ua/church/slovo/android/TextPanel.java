package ua.church.slovo.android;

import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/// Вкладка «Текст»: оголошення із заголовком і будь-який текст на екран.
///
/// Порожній рядок ділить текст на сторінки; довга сторінка ділиться сама.
/// Збережені тексти лежать у програмі й відкриваються одним дотиком.
final class TextPanel extends Panel {

    private EditText titleField, bodyField;
    private TextView pageLabel;
    private final List<String> pages = new ArrayList<>();
    private int page;
    private String title = "", body = "";
    /// Поля заповнює сама програма — на ці зміни не реагуємо (інакше одне поле затирає друге).
    private boolean loading;

    TextPanel(MainActivity a) {
        super(a);
        title = Prefs.s("textTitle", "");
        body = Prefs.s("textBody", "");
        repage();
    }

    @Override
    String title() { return W.t("Текст"); }

    @Override
    String key() { return "text"; }

    @Override
    int icon() { return R.drawable.ic_text; }

    @Override
    View build() {
        LinearLayout root = Ui.col(a);
        titleField = Ui.field(a, W.t("Заголовок (не обов'язково)"), false);
        bodyField = Ui.field(a, W.t("Текст. Порожній рядок — нова сторінка"), true);
        titleField.setText(title);
        bodyField.setText(body);
        TextWatcher watch = new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) { }

            @Override
            public void afterTextChanged(Editable s) {
                if (loading) return;
                title = titleField.getText().toString();
                body = bodyField.getText().toString();
                Prefs.put("textTitle", title);
                Prefs.put("textBody", body);
                repage();
                a.select(TextPanel.this, false);
            }
        };
        titleField.addTextChangedListener(watch);
        bodyField.addTextChangedListener(watch);
        LinearLayout row = Ui.row(a);
        row.setPadding(Ui.dp(8), 0, Ui.dp(8), Ui.dp(6));
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        pageLabel = Ui.label(a, "", 13.5f, Ui.DIM);
        pageLabel.setPadding(Ui.dp(8), 0, Ui.dp(8), 0);
        row.addView(pageLabel, Ui.lp(0, Ui.WRAP, 1));
        row.addView(Ui.button(a, R.drawable.ic_save, W.t("Зберегти"), Ui.CARD2, this::save), Ui.lp(Ui.WRAP, Ui.dp(46), 0, 3));
        row.addView(Ui.button(a, R.drawable.ic_folder, W.t("Збережені"), Ui.CARD2, this::saved), Ui.lp(Ui.WRAP, Ui.dp(46), 0, 3));
        row.addView(Ui.iconButton(a, R.drawable.ic_delete, Ui.CARD2, () -> set("", "")), Ui.lp(Ui.dp(46), Ui.dp(46), 0, 3));
        root.addView(titleField, Ui.lp(Ui.FILL, Ui.dp(50), 0, 11, 4, 11, 4));
        root.addView(bodyField, Ui.lp(Ui.FILL, 0, 1, 11, 4, 11, 6));
        root.addView(row);
        labels();
        return root;
    }

    @Override
    void shown() {
        if (current() != null) a.select(this, false);
    }

    void set(String newTitle, String newBody) {
        title = newTitle;
        body = newBody;
        Prefs.put("textTitle", title);
        Prefs.put("textBody", body);
        page = 0;
        repage();
        if (titleField != null) {
            loading = true;
            titleField.setText(title);
            bodyField.setText(body);
            loading = false;
        }
        a.select(this, false);
    }

    private void repage() {
        pages.clear();
        for (String block : body.replace("\r", "").split("\n[ \t]*\n")) {
            if (block.trim().isEmpty()) continue;
            pages.addAll(Render.pages(block, title, Style.TEXT));
        }
        if (page >= pages.size()) page = Math.max(0, pages.size() - 1);
        labels();
    }

    private void labels() {
        if (pageLabel == null) return;
        pageLabel.setText(pages.size() > 1 ? W.f("Сторінка %d з %d", page + 1, pages.size()) : "");
    }

    @Override
    Slide current() {
        if (pages.isEmpty()) return title.trim().isEmpty() ? null : Slide.text(Style.TEXT, "", title.trim(), "");
        return Slide.text(Style.TEXT, title.trim(), pages.get(page), pages.size() > 1 ? (page + 1) + "/" + pages.size() : "");
    }

    @Override
    boolean step(int delta) {
        int next = page + (delta > 0 ? 1 : -1);
        if (next < 0 || next >= pages.size()) return false;
        page = next;
        labels();
        return true;
    }

    @Override
    boolean rewind() {
        if (pages.isEmpty()) return false;
        page = 0;
        labels();
        return true;
    }

    @Override
    Plan.Item item() {
        if (pages.isEmpty() && title.trim().isEmpty()) return null;
        Plan.Item it = new Plan.Item();
        it.kind = key();
        it.title = "✎ " + (title.trim().isEmpty() ? Slide.firstLine(body) : title.trim());
        try {
            it.data = new JSONObject().put("title", title).put("body", body);
        } catch (Exception ignored) { }
        return it;
    }

    @Override
    boolean open(Plan.Item it) {
        view();
        set(it.data.optString("title"), it.data.optString("body"));
        return current() != null;
    }

    // MARK: Збережені тексти

    private static File file() { return new File(App.dir("texts"), "texts.json"); }

    private static JSONArray load() {
        try {
            return new JSONArray(new String(ModuleReaders.readAll(file()), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    private static void store(JSONArray list) {
        try (FileOutputStream out = new FileOutputStream(file())) {
            out.write(list.toString(1).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) { }
    }

    private void save() {
        if (body.trim().isEmpty() && title.trim().isEmpty()) return;
        try {
            JSONArray list = load();
            String name = title.trim().isEmpty() ? Slide.firstLine(body) : title.trim();
            JSONArray kept = new JSONArray();
            for (int i = 0; i < list.length(); i++) {
                if (!name.equals(list.getJSONObject(i).optString("name"))) kept.put(list.getJSONObject(i));
            }
            kept.put(new JSONObject().put("name", name).put("title", title).put("body", body));
            store(kept);
            Ui.toast(a, W.f("Збережено: %s", name));
        } catch (Exception ignored) { }
    }

    private void saved() {
        JSONArray list = load();
        if (list.length() == 0) {
            Ui.toast(a, W.t("Збережених текстів ще немає"));
            return;
        }
        String[] names = new String[list.length()];
        for (int i = 0; i < names.length; i++) names[i] = list.optJSONObject(i).optString("name");
        Ui.menu(a, W.t("Збережені тексти"), names, i -> {
            JSONObject o = list.optJSONObject(i);
            Ui.menu(a, names[i], new String[] {W.t("Відкрити"), W.t("Вилучити")}, action -> {
                if (action == 0) {
                    set(o.optString("title"), o.optString("body"));
                } else {
                    JSONArray kept = new JSONArray();
                    for (int k = 0; k < list.length(); k++) if (k != i) kept.put(list.opt(k));
                    store(kept);
                }
            });
        });
    }
}
