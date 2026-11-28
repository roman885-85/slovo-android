package ua.church.slovo.android;

import android.view.View;

/// Вкладка програми — і водночас джерело слайдів.
///
/// Кожна вкладка (Біблія, Пісні, Текст, Зображення, Медіа, Презентація,
/// Субтитри) вміє одне й те саме: дати поточний слайд, перейти до сусіднього,
/// описати вибране рядком Плану й відкрити такий рядок знову. Тому стрілки,
/// «Показати», пульт, автопоказ і План працюють з усіма однаково.
abstract class Panel {

    final MainActivity a;
    private View view;

    Panel(MainActivity activity) { a = activity; }

    /// Назва вкладки поточною мовою.
    abstract String title();

    /// Коротка назва для смуги розділів (одне слово).
    String nav() { return title(); }

    /// Значок розділу.
    abstract int icon();

    /// Сталий ключ вкладки — ним позначаються рядки Плану.
    abstract String key();

    abstract View build();

    final View view() {
        if (view == null) view = build();
        return view;
    }

    /// Мову змінили — вигляд будується наново.
    void forget() { view = null; }

    /// Вкладку відкрили.
    void shown() { }

    /// Слайд для вибраного зараз; `null` — нічого не вибрано.
    Slide current() { return null; }

    /// Крок усередині слайда, що вже в залі (анімація презентації): `true` — з'їдено, на інший слайд не йти.
    /// Стрілки, клікер, пульт і автопоказ спершу питають це, і лише потім ведуть далі.
    boolean stepInside(int delta) { return false; }

    /// Перейти на `delta` кроків (вірш, куплет, сторінка, картинка). `false` — далі нема куди.
    boolean step(int delta) { return false; }

    /// Стати на початок (для повтору по колу).
    boolean rewind() { return false; }

    /// Вибране — рядком Плану; `null` — додавати нічого.
    Plan.Item item() { return null; }

    /// Відкрити рядок Плану. `true` — `current()` готовий до показу.
    boolean open(Plan.Item item) { return false; }

    /// Слайд пішов у зал із цієї вкладки (медіа тут запускає відтворення).
    void wentLive() { }

    /// «Показати», коли слайда немає: вкладка може зробити своє (медіа запускає звук). `true` — зроблено.
    boolean playWithoutSlide() { return false; }

    /// Кнопка «Назад». `true` — вкладка сама обробила (повернулась на рівень вище).
    boolean back() { return false; }

    /// Автопоказ чекає кінця доріжки, а не таймера (відео, звук).
    boolean endsItself() { return false; }

    /// Свій ефект переходу вкладки (−1 — як у налаштуваннях).
    int effect() { return -1; }

    /// «Показати», коли вкладка показує по-своєму (титри поверх картинки). `true` — зроблено.
    boolean showOwn() { return false; }

    /// «Сховати»: вкладка ховає своє (титри — ще й зупиняють мікрофон). `false` — очистити зал.
    boolean hide() { return false; }
}
