package ua.church.slovo.android;

import android.graphics.Bitmap;

/// Слайд — те, що бачить зал: текст із заголовком, картинка, сторінка
/// презентації, відео чи ролик YouTube. Один і той самий слайд малюють і
/// передпоказ, і зовнішній екран, і кадр для мережевих виводів.
final class Slide {

    static final int BLANK = 0, TEXT = 1, IMAGE = 2, VIDEO = 3, YOUTUBE = 4, PAGE = 5;

    private static long counter;

    final long id = ++counter;
    int kind = BLANK;
    /// Який вигляд брати: Style.BIBLE, SONG, TEXT чи CAPTION.
    int style = Style.TEXT;
    /// Адреса місця Писання, назва пісні чи заголовок оголошення.
    String title = "";
    String text = "";
    /// Дрібний підпис поруч із заголовком: переклад, «2/3».
    String footer = "";
    /// Назва для Історії, Плану й заглушки відео.
    String label = "";
    /// IMAGE, VIDEO: адреса файла (content://, file://) чи потоку (http).
    String uri = "";
    String youtube = "";
    /// PAGE та IMAGE — уже розкодована картинка.
    Bitmap bitmap;
    /// Лише тло, без тексту («Сховати текст»).
    boolean bare;
    /// Показувати без ефекту переходу (субтитри, що дописуються на льоту).
    boolean instant;
    /// Порожній слайд від кнопки «Чорний екран» — завжди чорний (на відміну від порожнього залу, де може бути своє тло).
    boolean black;
    /// Кадр анімації презентації (PresentationPlayer): іде тридцять разів на секунду, тож кнопки й приймачам-«штовхальникам»
    /// (Chromecast, DLNA кадрами) він не потрібен — вони чекають остаточної картинки.
    boolean frame;
    /// Слайд сам веде свій показ кадрами (перехід презентації): `Stage.show` не ставить його, а передає ведення.
    Takeover takeover;

    interface Takeover {
        /// `before` — те, що зараз у залі. `true` — перехід узято: слайд з'явиться кадрами, `Stage.show` більше нічого не робить.
        boolean enter(Slide before);
    }

    static Slide text(int style, String title, String text, String footer) {
        Slide s = new Slide();
        s.kind = TEXT;
        s.style = style;
        s.title = title == null ? "" : title;
        s.text = text == null ? "" : text;
        s.footer = footer == null ? "" : footer;
        s.label = s.title.isEmpty() ? firstLine(s.text) : s.title;
        return s;
    }

    static Slide image(Bitmap bitmap, String uri, String label) {
        Slide s = new Slide();
        s.kind = IMAGE;
        s.bitmap = bitmap;
        s.uri = uri == null ? "" : uri;
        s.label = label == null ? "" : label;
        return s;
    }

    static Slide page(Bitmap bitmap, String label) {
        Slide s = new Slide();
        s.kind = PAGE;
        s.bitmap = bitmap;
        s.label = label == null ? "" : label;
        return s;
    }

    static Slide video(String uri, String label) {
        Slide s = new Slide();
        s.kind = VIDEO;
        s.uri = uri;
        s.label = label == null ? "" : label;
        return s;
    }

    static Slide youtube(String id, String label) {
        Slide s = new Slide();
        s.kind = YOUTUBE;
        s.youtube = id;
        s.label = label == null || label.isEmpty() ? "YouTube " + id : label;
        return s;
    }

    /// Той самий слайд без тексту — саме тло.
    Slide withoutText() {
        Slide s = new Slide();
        s.kind = TEXT;
        s.style = style;
        s.bare = true;
        s.label = label;
        return s;
    }

    boolean isMedia() { return kind == VIDEO || kind == YOUTUBE; }

    static String firstLine(String text) {
        if (text == null) return "";
        String t = text.trim();
        int cut = t.indexOf('\n');
        if (cut >= 0) t = t.substring(0, cut).trim();
        return t.length() > 60 ? t.substring(0, 60) + "…" : t;
    }
}
