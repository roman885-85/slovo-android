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
/// з будь-якого. Перелік (`/live.m3u8`) тримає кілька останніх шматків;
/// приймач перечитує його й забирає нові (`/hls/<номер>.ts`).
///
/// Шматки нарізаються, лише поки хтось їх просить (останні 30 с), — інакше
/// кодер не витрачає часу на TS. Поки просять, кодер дає ключовий кадр щосекунди:
/// коротші шматки — менша затримка на приймачі (він тримає запас у 3 шматки).
final class Hls {

    /// Скільки шматків тримати (приймач, що відстав, ще встигне забрати).
    private static final int KEEP = 8;
    /// Скільки шматків у переліку.
    private static final int LIST = 6;
    /// Найкоротший шматок — 0,45 с (у тактах 90 кГц): коротші шматки — менша затримка в приймачі.
    private static final long MIN = 40_500;

    private static final class Segment {
        int seq;
        double seconds;
        byte[] data;
    }

    private final ArrayDeque<Segment> done = new ArrayDeque<>();
    private ByteArrayOutputStream current;
    private long currentStart;
    /// Номери ростуть і між перезапусками потоку — приймач не плутається.
    private int next = (int) (System.currentTimeMillis() / 1000 % 1_000_000);
    private volatile long askedAt;

    /// Чи хтось зараз дивиться HLS.
    boolean wanted() { return System.currentTimeMillis() - askedAt < 30_000; }

    /// Почати нарізати заздалегідь — приймач от-от попросить (його підключають).
    void warm() { askedAt = System.currentTimeMillis(); }

    synchronized int ready() { return done.size(); }

    synchronized void video(byte[] packets, long pts90, boolean keyframe) {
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
        current = null;
        done.addLast(s);
        while (done.size() > KEEP) done.removeFirst();
        notifyAll();
    }

    /// Перелік шматків (`/live.m3u8`); перший запит чекає, доки наріжуться перші три. `null` — шматків немає.
    synchronized String playlist(long waitMs) {
        askedAt = System.currentTimeMillis();
        long until = System.currentTimeMillis() + waitMs;
        while (done.size() < 3 && System.currentTimeMillis() < until) {
            try {
                wait(Math.max(1, until - System.currentTimeMillis()));
            } catch (InterruptedException e) {
                break;
            }
        }
        if (done.isEmpty()) return null;
        Segment[] all = done.toArray(new Segment[0]);
        int from = Math.max(0, all.length - LIST);
        double longest = 1;
        for (int i = from; i < all.length; i++) longest = Math.max(longest, all[i].seconds);
        StringBuilder b = new StringBuilder();
        // EXT-X-START — підказка програвачу починати за секунду від краю ефіру, а не за три шматки.
        b.append("#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-START:TIME-OFFSET=-1.0\n#EXT-X-TARGETDURATION:").append((int) Math.ceil(longest))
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
