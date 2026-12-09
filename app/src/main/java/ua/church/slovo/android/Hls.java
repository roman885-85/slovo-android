package ua.church.slovo.android;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.Locale;

/// Потік зали шматками (HLS) — для приймачів, що не беруть безперервного
/// MPEG-TS: Chromecast (стандартний приймач медіа) і Apple TV.
///
/// Це той самий MPEG-TS, що йде в `/live.ts` і SRT, лише нарізаний по
/// ключових кадрах на шматки близько секунди: кожен шматок починається з
/// таблиць PAT/PMT і ключового кадру з SPS/PPS, тож програвач може почати
/// з будь-якого. Перелік (`/live.m3u8`) тримає останні ~12 с шматків;
/// приймач перечитує його й забирає нові (`/hls/<номер>.ts`).
///
/// Перелік — за правилами HLS (RFC 8216), інакше приймач стоїть із порожнім екраном: тривалість-ціль
/// незмінна, у переліку не менше трьох таких тривалостей, старт — із запасом від краю ефіру. Раніше шматки
/// були по пів секунди, перелік тримав 4–5 с, ціль скакала 1↔2, а старт був за 1 с від краю — на нерівному
/// Wi-Fi програвач раз у раз вискакував за перелік: кадрів не було, лише перескоки (Chromecast: «пусто,
/// інколи мигне частина картинки»; перевірено Shaka з затримками мережі 08.12).
///
/// Шматки нарізаються, лише поки хтось їх просить (останні 30 с), — інакше
/// кодер не витрачає часу на TS. Поки просять, кодер дає ключовий кадр щосекунди.
final class Hls {

    /// Скільки шматків тримати: на ~8 с більше, ніж у переліку (приймач, що відстав, ще встигне забрати).
    private static final int KEEP = 20;
    /// Скільки шматків у переліку (~12 с).
    private static final int LIST = 12;
    /// Найкоротший шматок — 0,9 с (у тактах 90 кГц): ключовий кадр просимо щосекунди.
    private static final long MIN = 81_000;
    /// Тривалість-ціль — незмінна (RFC: не міняється між оновленнями); шматки до 2,4 с округлюються в неї.
    private static final int TARGET = 2;
    /// Звідки починати приймачу — за стільки секунд до краю ефіру (запас на нерівну мережу).
    private static final double START = 5.0;
    /// Перелік віддаємо, коли набралось стільки секунд (чи скінчилось чекання).
    private static final double WARM_SECONDS = 5.5;

    private static final class Segment {
        int seq;
        double seconds;
        byte[] data;
        long readyAt;
    }

    private final ArrayDeque<Segment> done = new ArrayDeque<>();
    private ByteArrayOutputStream current;
    private long currentStart;
    /// Номери ростуть і між перезапусками потоку — приймач не плутається.
    private int next = (int) (System.currentTimeMillis() / 1000 % 1_000_000);
    private volatile long askedAt;
    /// Тривалість-ціль — лише зростає за сеанс (RFC: не міняється між оновленнями переліку).
    private int targetSeen = TARGET;

    /// Чи хтось зараз дивиться HLS.
    boolean wanted() { return System.currentTimeMillis() - askedAt < 30_000; }

    /// Почати нарізати заздалегідь — приймач от-от попросить (його підключають).
    synchronized void warm() {
        freshen();
        askedAt = System.currentTimeMillis();
    }

    /// Нарізка стояла без глядачів (понад 30 с) — те, що лежить, застаріле: до 17 с старої картинки, а відкритий шматок
    /// «тягнувся» б від давнього початку до першого нового ключового кадру (у переліку — шматок на десятки секунд, у ньому
    /// пів секунди відео). Приймач, якого підключали по тому, грав «збережений слайд із таймером» і висів по пів хвилини.
    /// Тому на першому ж запиті після простою — з чистого.
    private void freshen() {
        if (System.currentTimeMillis() - askedAt < 30_000) return;
        done.clear();
        current = null;
        targetSeen = TARGET;
    }

    synchronized int ready() { return done.size(); }

    /// Скільки секунд уже нарізано.
    synchronized double seconds() {
        double t = 0;
        for (Segment s : done) t += s.seconds;
        return t;
    }

    synchronized void video(byte[] packets, long pts90, boolean keyframe) {
        // Відкритий шматок старший за 8 с — нарізка стояла (кадрів не було): не випускати «шматок на десятки секунд».
        if (current != null && pts90 - currentStart > 720_000) current = null;
        if (keyframe && current != null && pts90 - currentStart >= MIN) close(pts90);
        if (current == null) {
            if (!keyframe) return;   // шматок починається лише з ключового кадру
            current = new ByteArrayOutputStream(256 * 1024);
            currentStart = pts90;
        }
        current.write(packets, 0, packets.length);
        if (current.size() > 16 * 1024 * 1024) current = null;   // ключового кадру нема дуже довго — почати заново
    }

    synchronized void audio(byte[] packets) {
        if (current != null) current.write(packets, 0, packets.length);
    }

    private void close(long pts90) {
        Segment s = new Segment();
        s.seq = next++;
        s.seconds = (pts90 - currentStart) / 90_000.0;
        s.data = current.toByteArray();
        s.readyAt = System.currentTimeMillis();
        current = null;
        done.addLast(s);
        while (done.size() > KEEP) done.removeFirst();
        notifyAll();
    }

    /// Скільки секунд відео новіші за шматок `seq` (-1 — такого шматка немає): так видно, наскільки приймач відстав від ефіру.
    /// Вік шматка тут не годиться — довгий шматок (2–4 с) сам по собі «старий».
    synchronized long age(int seq) {
        double newer = 0;
        boolean found = false;
        for (Segment s : done) {
            if (s.seq == seq) found = true;
            else if (found) newer += s.seconds;
        }
        return found ? (long) (newer * 1000) : -1;
    }

    /// Приймач `client` забрав шматок віком `ageMs`. Відстав більш як на 6 с — далі йому лише свіжі шматки (перелік коротший):
    /// кадри, які він не встиг, пропускаємо, але він не годує хвіст старого й наздоганяє ефір. Раніше такий приймач (Chromecast
    /// на слабкому Wi-Fi) качав накопичене по 12–15 с і ніколи не наздоганяв — «статичні кадри з паузами».
    synchronized void behind(String client, long ageMs) {
        lagAt.put(client, System.currentTimeMillis());
        lagAge.put(client, ageMs);
    }

    private final java.util.HashMap<String, Long> lagAt = new java.util.HashMap<>(), lagAge = new java.util.HashMap<>();

    private boolean slow(String client) {
        if (System.currentTimeMillis() < forcedUntil) return true;
        Long at = lagAt.get(client), age = lagAge.get(client);
        return at != null && age != null && System.currentTimeMillis() - at < 20_000 && age > BEHIND_MS;
    }

    /// Відстає більш як на стільки мс від ефіру — це вже відставання, а не звичайний запас приймача (він сам тримає ~5 с).
    static final long BEHIND_MS = 9000;

    private volatile long forcedUntil;

    /// Швидкість кодера щойно зменшили: у переліку ще лежать важкі шматки старої швидкості (до 17 с) — на ці секунди всім
    /// віддаємо лише свіже, щоб приймач не качав хвіст по повільній мережі.
    void catchUpFor(long ms) { forcedUntil = System.currentTimeMillis() + ms; }

    /// Перелік шматків (`/live.m3u8`); перший запит чекає, доки набереться запас. `null` — шматків немає.
    synchronized String playlist(long waitMs, String client) {
        freshen();
        askedAt = System.currentTimeMillis();
        long until = System.currentTimeMillis() + waitMs;
        while (seconds() < WARM_SECONDS && System.currentTimeMillis() < until) {
            try {
                wait(Math.max(1, until - System.currentTimeMillis()));
            } catch (InterruptedException e) {
                break;
            }
        }
        if (done.isEmpty()) return null;
        Segment[] all = done.toArray(new Segment[0]);
        boolean catchUp = slow(client);
        int from = Math.max(0, all.length - LIST);
        if (catchUp) {
            // Лише свіже: останні ~6 с (не менше двох шматків), решта списку — важкий хвіст, який приймач не встигне.
            double acc = 0;
            from = all.length;
            while (from > 0 && (acc < 6 || all.length - from < 2)) acc += all[--from].seconds;
        }
        for (int i = from; i < all.length; i++) targetSeen = Math.max(targetSeen, (int) Math.round(all[i].seconds));
        int target = targetSeen;
        double total = 0;
        for (int i = from; i < all.length; i++) total += all[i].seconds;
        StringBuilder b = new StringBuilder();
        // EXT-X-START — починати з запасом від краю; перелік іще коротший — з його початку.
        b.append("#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-START:TIME-OFFSET=-").append(String.format(Locale.ROOT, "%.1f", Math.min(catchUp ? 1.5 : START, total)))
            .append("\n#EXT-X-TARGETDURATION:").append(target)
            .append("\n#EXT-X-MEDIA-SEQUENCE:").append(all[from].seq).append('\n');
        for (int i = from; i < all.length; i++) {
            b.append("#EXTINF:").append(String.format(Locale.ROOT, "%.3f", all[i].seconds)).append(",\nhls/").append(all[i].seq).append(".ts\n");
        }
        return b.toString();
    }

    /// Шматок за номером; `null` — такого вже (чи ще) немає.
    synchronized byte[] segment(int seq) {
        askedAt = System.currentTimeMillis();
        for (Segment s : done) if (s.seq == seq) return s.data;
        return null;
    }
}
