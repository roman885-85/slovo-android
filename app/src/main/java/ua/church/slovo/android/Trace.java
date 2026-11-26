package ua.church.slovo.android;

/// Стенд: мітки часу на шляху кадру (зміна в залі → намальовано → кадр відеокарти → вихід кодера → мережа),
/// щоб бачити, де саме кадр чекає. Вмикається командою перевірки `trace:on`; у звичайній роботі мовчить.
final class Trace {

    static volatile boolean on;
    private static volatile long changedAt;
    private static volatile int stage;

    private Trace() { }

    /// Зал змінився — почати відлік.
    static void change() {
        if (!on) return;
        changedAt = System.nanoTime();
        stage = 1;
        android.util.Log.i("SlovoTrace", "0 мс: зміна в залі");
    }

    /// Етап `n` (по порядку): записується лише перший раз після зміни.
    static void step(int n, String what) {
        if (!on || stage != n) return;
        stage = n + 1;
        android.util.Log.i("SlovoTrace", (System.nanoTime() - changedAt) / 1_000_000 + " мс: " + what);
    }
}
