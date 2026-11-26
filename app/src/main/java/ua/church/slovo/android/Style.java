package ua.church.slovo.android;

import org.json.JSONObject;

/// Вигляд слайда: шрифт, кольори, тло, розміщення.
///
/// Чотири окремі вигляди — Біблія, пісні, текст (оголошення) і субтитри з
/// мовлення. Кожен зберігається в налаштуваннях і править окремо, як два
/// редактори Конструктора у «Слові» для комп'ютера.
final class Style {

    static final int BIBLE = 0, SONG = 1, TEXT = 2, CAPTION = 3;
    static final int KINDS = 4;

    int textColor = 0xFFFFFFFF;
    int titleColor = 0xFFFFD27F;
    /// Тло: градієнт згори вниз (однакові кольори — суцільне).
    int bgTop = 0xFF0B1E3A;
    int bgBottom = 0xFF02060F;
    /// Картинка тла (адреса); порожньо — градієнт.
    String bgImage = "";
    /// Затемнення картинки тла, % — щоб текст читався.
    int dim = 45;
    /// Найбільший кегль тексту, % висоти кадру. Довгий текст зменшується сам.
    float size = 9f;
    float titleSize = 4.6f;
    boolean bold = true;
    boolean shadow = true;
    boolean outline = false;
    boolean caps = false;
    /// 0 — ліворуч, 1 — по центру, 2 — праворуч.
    int align = 1;
    /// 0 — згори, 1 — посередині, 2 — знизу.
    int valign = 1;
    /// Заголовок: 0 — згори, 1 — знизу, 2 — не показувати.
    int titlePos = 0;
    /// Поля, % ширини.
    int margin = 6;
    /// sans, serif, condensed, mono.
    String font = "sans";
    /// Субтитри: скільки рядків тримати на екрані й чи малювати підкладку.
    int lines = 3;
    boolean band = true;

    private static final Style[] cache = new Style[KINDS];

    static Style get(int kind) {
        if (kind < 0 || kind >= KINDS) kind = TEXT;
        if (cache[kind] == null) {
            Style st = defaults(kind);
            String saved = Prefs.s("style" + kind, "");
            if (!saved.isEmpty()) {
                try { st.read(new JSONObject(saved)); } catch (Exception ignored) { }
            }
            cache[kind] = st;
        }
        return cache[kind];
    }

    // MARK: Тло порожнього екрана

    private static Style blank;

    /// Що бачить зал, коли нічого не показано: колір, перехід кольорів чи картинка (логотип). Спершу — чорне.
    static Style blank() {
        if (blank == null) {
            Style st = new Style();
            st.bgTop = 0xFF000000;
            st.bgBottom = 0xFF000000;
            st.dim = 0;
            String saved = Prefs.s("styleBlank", "");
            if (!saved.isEmpty()) {
                try { st.read(new JSONObject(saved)); } catch (Exception ignored) { }
            }
            blank = st;
        }
        return blank;
    }

    static void saveBlank(Style st) {
        blank = st;
        Prefs.put("styleBlank", st.json().toString());
    }

    /// Чи вибрано для порожнього залу щось, крім чорного.
    static boolean blankSet() {
        Style b = blank();
        return !b.bgImage.isEmpty() || b.bgTop != 0xFF000000 || b.bgBottom != 0xFF000000;
    }

    static void save(int kind, Style st) {
        cache[kind] = st;
        Prefs.put("style" + kind, st.json().toString());
    }

    static void reset(int kind) {
        cache[kind] = null;
        Prefs.remove("style" + kind);
    }

    static Style defaults(int kind) {
        Style st = new Style();
        switch (kind) {
            case BIBLE:
                st.size = 8.5f;
                break;
            case SONG:
                st.size = 10f;
                st.titlePos = 1;
                st.titleColor = 0xFF9FC1FF;
                st.titleSize = 3.6f;
                st.bgTop = 0xFF101A12;
                st.bgBottom = 0xFF020603;
                break;
            case CAPTION:
                st.size = 7f;
                st.valign = 2;
                st.titlePos = 2;
                st.bgTop = 0xFF000000;
                st.bgBottom = 0xFF000000;
                st.bold = false;
                break;
            default:
                st.size = 9f;
                st.bgTop = 0xFF1B1030;
                st.bgBottom = 0xFF05030A;
                break;
        }
        return st;
    }

    Style copy() {
        Style st = new Style();
        try { st.read(json()); } catch (Exception ignored) { }
        return st;
    }

    JSONObject json() {
        JSONObject o = new JSONObject();
        try {
            o.put("textColor", textColor).put("titleColor", titleColor).put("bgTop", bgTop).put("bgBottom", bgBottom)
                .put("bgImage", bgImage).put("dim", dim).put("size", size).put("titleSize", titleSize)
                .put("bold", bold).put("shadow", shadow).put("outline", outline).put("caps", caps)
                .put("align", align).put("valign", valign).put("titlePos", titlePos).put("margin", margin)
                .put("font", font).put("lines", lines).put("band", band);
        } catch (Exception ignored) { }
        return o;
    }

    void read(JSONObject o) {
        textColor = o.optInt("textColor", textColor);
        titleColor = o.optInt("titleColor", titleColor);
        bgTop = o.optInt("bgTop", bgTop);
        bgBottom = o.optInt("bgBottom", bgBottom);
        bgImage = o.optString("bgImage", bgImage);
        dim = o.optInt("dim", dim);
        size = (float) o.optDouble("size", size);
        titleSize = (float) o.optDouble("titleSize", titleSize);
        bold = o.optBoolean("bold", bold);
        shadow = o.optBoolean("shadow", shadow);
        outline = o.optBoolean("outline", outline);
        caps = o.optBoolean("caps", caps);
        align = o.optInt("align", align);
        valign = o.optInt("valign", valign);
        titlePos = o.optInt("titlePos", titlePos);
        margin = o.optInt("margin", margin);
        font = o.optString("font", font);
        lines = o.optInt("lines", lines);
        band = o.optBoolean("band", band);
    }
}
