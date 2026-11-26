package ua.church.slovo.android;

import java.util.ArrayList;

/// Історія: усе, що вже показували в залі, найновіше згори.
/// Рядок Історії можна відкрити знову або перенести до Плану.
final class History {

    static final class Entry {
        String title = "";
        Plan.Item item;
        long at;
    }

    static final ArrayList<Entry> list = new ArrayList<>();
    static Runnable onChange;

    private History() { }

    static void add(Panel source, Slide slide) {
        Plan.Item item = source == null ? null : source.item();
        if (item == null) return;
        // Гортання того самого (сторінки вірша, куплети пісні) — один рядок, а не десять.
        if (!list.isEmpty() && list.get(0).title.equals(item.title)) {
            list.get(0).item = item;
            list.get(0).at = System.currentTimeMillis();
            return;
        }
        Entry e = new Entry();
        e.title = item.title;
        e.item = item;
        e.at = System.currentTimeMillis();
        list.add(0, e);
        while (list.size() > 200) list.remove(list.size() - 1);
        if (onChange != null) onChange.run();
    }
}
