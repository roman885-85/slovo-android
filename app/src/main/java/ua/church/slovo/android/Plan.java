package ua.church.slovo.android;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/// План служіння — список відтворення з будь-чого: вірші, пісні, оголошення,
/// картинки, відео, ролики YouTube, презентації.
///
/// У плану свої правила показу: повтор (ні / по колу / один рядок),
/// автопоказ з інтервалом і ефекти переходу (свої або без них). Планів може
/// бути багато; кожен — файл JSON у теці програми, його можна переслати.
final class Plan {

    static final int REPEAT_OFF = 0, REPEAT_ALL = 1, REPEAT_ONE = 2;

    static final class Item {
        /// Ключ вкладки-джерела: bible, songs, text, images, media, deck.
        String kind = "";
        String title = "";
        JSONObject data = new JSONObject();
        /// Свій час автопоказу, с; 0 — як у плану.
        int seconds;

        JSONObject json() throws Exception {
            return new JSONObject().put("kind", kind).put("title", title).put("data", data).put("seconds", seconds);
        }

        static Item from(JSONObject o) {
            Item it = new Item();
            it.kind = o.optString("kind");
            it.title = o.optString("title");
            JSONObject d = o.optJSONObject("data");
            it.data = d == null ? new JSONObject() : d;
            it.seconds = o.optInt("seconds", 0);
            return it;
        }
    }

    String name = "";
    final ArrayList<Item> items = new ArrayList<>();
    int repeat = REPEAT_OFF;
    boolean auto;
    int seconds = 10;
    /// Ефект переходу: −1 — як у налаштуваннях програми, інакше номер ефекту (0 — без ефекту).
    int effect = -1;

    private static Plan current;

    static File folder() { return App.dir("plans"); }

    /// Поточний план (останній відкритий; першого разу — порожній «План»).
    static Plan current() {
        if (current == null) {
            String name = Prefs.s("plan", "");
            current = name.isEmpty() ? null : load(name);
            if (current == null) {
                current = new Plan();
                current.name = W.t("План");
            }
        }
        return current;
    }

    static void use(Plan plan) {
        current = plan;
        Prefs.put("plan", plan.name);
    }

    static List<String> names() {
        List<String> out = new ArrayList<>();
        String[] files = folder().list();
        if (files != null) {
            Arrays.sort(files);
            for (String f : files) if (f.endsWith(".json")) out.add(f.substring(0, f.length() - 5));
        }
        return out;
    }

    private static File file(String name) {
        return new File(folder(), name.replaceAll("[\\\\/:*?\"<>|]", "_") + ".json");
    }

    static Plan load(String name) {
        try {
            return parse(new String(ModuleReaders.readAll(file(name)), StandardCharsets.UTF_8), name);
        } catch (Exception e) {
            return null;
        }
    }

    static Plan parse(String json, String fallbackName) throws Exception {
        JSONObject o = new JSONObject(json);
        Plan p = new Plan();
        p.name = o.optString("name", fallbackName);
        p.repeat = o.optInt("repeat", REPEAT_OFF);
        p.auto = o.optBoolean("auto", false);
        p.seconds = Math.max(1, o.optInt("seconds", 10));
        p.effect = o.optInt("effect", -1);
        JSONArray list = o.optJSONArray("items");
        for (int i = 0; list != null && i < list.length(); i++) p.items.add(Item.from(list.getJSONObject(i)));
        return p;
    }

    String json() throws Exception {
        JSONArray list = new JSONArray();
        for (Item it : items) list.put(it.json());
        return new JSONObject().put("format", "slovo-android-plan").put("name", name).put("repeat", repeat)
            .put("auto", auto).put("seconds", seconds).put("effect", effect).put("items", list).toString(1);
    }

    void save() {
        try (FileOutputStream out = new FileOutputStream(file(name))) {
            out.write(json().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) { }
        // Збережений план — поточний і після перезапуску програми.
        if (this == current) Prefs.put("plan", name);
    }

    void delete() {
        //noinspection ResultOfMethodCallIgnored
        file(name).delete();
    }
}
