package ua.church.slovo.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/// Кадр зали з ефектом переходу між слайдами.
///
/// Тримає два кадри — попередній і новий — і малює перехід: розчинення, зсув,
/// наближення чи шторку. Для відео кадр прозорий: під цим видом лежить шар
/// відео, і слайд «розчиняється» у відео тим самим ефектом. Коли зал порожніє
/// («Сховати», «Чорний екран»), діє свій «ефект закриття».
///
/// Чому так, а не простіше (уроки, за які заплачено):
///  • новий кадр малюється у фоновому потоці — текст на 1280×720 з підгонкою
///    розміру займає десятки мілісекунд, і головний потік від цього гальмував
///    (гортання «тормозило», кнопки не відповідали);
///  • годинник переходу запускається з ПЕРШОГО показаного кадру, а не тоді,
///    коли перехід попросили: раніше, поки програма ще малювала новий слайд, час
///    ішов, і на екран потрапляли лише останні частки переходу — ефект виглядав
///    як різка зміна («ефекти не працюють»);
///  • свій відлік часу, а не аніматори Android: з вимкненими анімаціями телефона
///    (заощадження заряду) ті програються миттю;
///  • плавний розгін і гальмування (а не різкий старт): зміну видно всю.
final class HallView extends View implements Stage.Listener {

    static final int NONE = 0, FADE = 1, SLIDE = 2, RISE = 3, ZOOM = 4, WIPE = 5;
    /// Назви ефектів — у тому ж порядку, що й номери.
    static final String[] NAMES = {"Без ефекту", "Розчинення", "Зсув убік", "Зсув угору", "Наближення", "Шторка"};

    /// Типова тривалість переходу й закриття, мс.
    static final int DEFAULT_MS = 700, DEFAULT_CLOSE_MS = 800;

    /// Кадр більший за це не малюємо (екран 4K розтягне сам): два кадри 4K — це 66 МБ.
    private static final int MAX_SIDE = 1920;

    /// Один фоновий потік на всі зали: кадри малюються по черзі, у порядку зміни слайдів.
    private static final ExecutorService painter = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "slovo-hall-paint");
        t.setPriority(Thread.NORM_PRIORITY + 1);
        return t;
    });

    /// Чи є під нами шар відео. Монітор у вікні, коли він не головний, малює заглушку.
    boolean overMedia = true;
    /// «Без фону»: текст слайда без тла на прозорому кадрі — під ним колір зали (чорний чи колір для ключа).
    volatile boolean keyed;

    private Bitmap prev, cur;
    /// Картинка, що вже зійшла з екрана, — для наступного кадру анімації презентації: тридцять нових картинок на секунду
    /// (8 МБ кожна на 1920×1080) змушували збирача сміття зупиняти програму.
    private Bitmap spare;
    private boolean curClear;
    private float t = 1f;
    private int effect = NONE;
    /// Перехід: 0 — немає; −1 — чекає першого кадру; інакше — коли почався (uptimeMillis).
    private long animStart;
    private int animMs;
    private final Runnable step = this::step;
    /// Номер стану зали, який малюється чи намальований.
    private volatile int wantedSeq = -1;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF dst = new RectF();
    private volatile int bgRetries;

    HallView(Context context) {
        super(context);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        Stage.add((Stage.Listener) this);
        refresh(false);
    }

    @Override
    protected void onDetachedFromWindow() {
        Stage.remove((Stage.Listener) this);
        stopAnim();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        wantedSeq = -1;
        refresh(false);
    }

    @Override
    public void onStage() { refresh(true); }

    /// Перемалювати той самий слайд наново (змінився вигляд чи роль виводу).
    void redraw() {
        wantedSeq = -1;
        refresh(false);
    }

    /// Зал змінився: намалювати новий кадр у фоні й показати його з ефектом (`animate`).
    void refresh(boolean animate) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0 || wantedSeq == Stage.seq) return;
        int seq = Stage.seq;
        wantedSeq = seq;
        float k = Math.min(1f, (float) MAX_SIDE / Math.max(w, h));
        int bw = Math.max(2, Math.round(w * k)), bh = Math.max(2, Math.round(h * k));
        Slide s = Stage.shown();
        boolean over = overMedia, noBg = keyed;
        int fx = Stage.effectFor(s), ms = Stage.effectMs(s);
        painter.execute(() -> {
            if (seq != wantedSeq) return;   // поки чекали черги, слайд уже змінився — малювати нема чого
            Bitmap next;
            boolean[] missed = Render.bgMissed.get();
            missed[0] = false;
            try {
                Bitmap reused = s.frame ? takeSpare(bw, bh) : null;
                next = reused != null ? reused : Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                Render.draw(new Canvas(next), bw, bh, s, over, noBg);
            } catch (Throwable error) {
                return;
            }
            // Картинка тла не відкрилась (файл саме переписується, бракує пам'яті) — не лишати зал без тла:
            // перемалювати той самий слайд за пів секунди, до трьох разів.
            if (missed[0] && bgRetries < 3) {
                bgRetries++;
                postDelayed(() -> { if (Stage.seq == seq) redraw(); }, 500);
            } else if (!missed[0]) {
                bgRetries = 0;
            }
            if (getDisplay() != null && getDisplay().getDisplayId() != 0) Trace.step(1, "кадр зали намальовано (фон)");
            post(() -> {
                if (seq != wantedSeq) {
                    next.recycle();
                    return;
                }
                show(next, s, animate, fx, ms);
                if (getDisplay() != null && getDisplay().getDisplayId() != 0) Trace.step(2, "поставлено в зал (головний потік)");
            });
        });
    }

    /// Готова картинка потрібного розміру з тих, що зійшли з екрана (лише для кадрів анімації: вони малюються на все поле).
    private synchronized Bitmap takeSpare(int w, int h) {
        Bitmap b = spare;
        spare = null;
        if (b != null && (b.isRecycled() || b.getWidth() != w || b.getHeight() != h)) {
            b.recycle();
            b = null;
        }
        return b;
    }

    private synchronized void giveSpare(Bitmap b) {
        if (spare != null && spare != b) spare.recycle();
        spare = b;
    }

    /// Новий кадр готовий — поставити його й почати перехід.
    private void show(Bitmap next, Slide s, boolean animate, int fx, int ms) {
        stopAnim();
        if (prev != null && prev != cur) {
            // Кадр анімації, що йде за кадром, — без переходу: старий більше не малюється, його картинка піде під наступний.
            if (s.frame && s.instant) giveSpare(prev);
            else prev.recycle();
        }
        prev = cur;
        cur = next;
        // Новий кадр прозорий (відео під ним чи «без фону») — старий гасне, а не лежить під ним.
        curClear = keyed || overMedia && s.isMedia();
        effect = fx;
        if (!animate || s.instant || effect == NONE || ms <= 0 || prev == null || !isShown()) {
            t = 1f;
            invalidate();
            return;
        }
        t = 0f;
        animMs = ms;
        animStart = -1;   // відлік — з першого кадру, який справді покажеться
        invalidate();
        postOnAnimation(step);
    }

    private void stopAnim() {
        animStart = 0;
        removeCallbacks(step);
    }

    /// Крок переходу: частка шляху — з годинника, плавний розгін і гальмування.
    private void step() {
        if (animStart == 0) return;
        long now = SystemClock.uptimeMillis();
        if (animStart < 0) animStart = now;
        float x = (now - animStart) / (float) Math.max(1, animMs);
        if (x >= 1f) {
            t = 1f;
            animStart = 0;
            invalidate();
            return;
        }
        t = ease(x);
        invalidate();
        postOnAnimation(step);
    }

    @Override
    protected void onDraw(Canvas c) {
        if (cur == null) return;
        drawTransition(c, getWidth(), getHeight(), prev, cur, t, effect, curClear, paint, dst);
    }

    /// Перехід між двома кадрами на частці шляху `t` (0…1) — спільний для зали й для кадрів, які малює процесор
    /// (NDI без відеокарти, прозоре джерело NDI): той самий ефект усюди.
    static void drawTransition(Canvas c, int w, int h, Bitmap prev, Bitmap cur, float t, int effect, boolean curClear, Paint paint, RectF dst) {
        dst.set(0, 0, w, h);
        if (t >= 1f || prev == null || prev.isRecycled()) {
            paint.setAlpha(255);
            c.drawBitmap(cur, null, dst, paint);
            return;
        }
        switch (effect) {
            case SLIDE:
                c.save();
                c.translate(-t * w, 0);
                paint.setAlpha(255);
                c.drawBitmap(prev, null, dst, paint);
                c.translate(w, 0);
                c.drawBitmap(cur, null, dst, paint);
                c.restore();
                break;
            case RISE:
                c.save();
                c.translate(0, -t * h);
                paint.setAlpha(255);
                c.drawBitmap(prev, null, dst, paint);
                c.translate(0, h);
                c.drawBitmap(cur, null, dst, paint);
                c.restore();
                break;
            case ZOOM:
                paint.setAlpha(curClear ? Math.round(255 * (1 - t)) : 255);
                c.drawBitmap(prev, null, dst, paint);
                c.save();
                float k = 0.86f + 0.14f * t;
                c.scale(k, k, w / 2f, h / 2f);
                paint.setAlpha(Math.round(255 * t));
                c.drawBitmap(cur, null, dst, paint);
                c.restore();
                break;
            case WIPE:
                c.save();
                c.clipRect(t * w, 0, w, h);
                paint.setAlpha(255);
                c.drawBitmap(prev, null, dst, paint);
                c.restore();
                c.save();
                c.clipRect(0, 0, t * w, h);
                c.drawBitmap(cur, null, dst, paint);
                c.restore();
                break;
            default:
                // Розчинення. Новий кадр прозорий (відео чи прозоре тло) — старий гасне, а не лежить під ним.
                paint.setAlpha(curClear ? Math.round(255 * (1 - t)) : 255);
                c.drawBitmap(prev, null, dst, paint);
                paint.setAlpha(Math.round(255 * t));
                c.drawBitmap(cur, null, dst, paint);
                break;
        }
        paint.setAlpha(255);
    }

    /// Та сама крива, що й у зали (плавний розгін і гальмування).
    static float ease(float x) {
        if (x <= 0f) return 0f;
        if (x >= 1f) return 1f;
        return x * x * (3f - 2f * x);
    }
}
