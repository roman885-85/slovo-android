package ua.church.slovo.android;

import android.content.Intent;
import android.os.Build;
import android.provider.Settings;

/// «Звіт про стан» — щоб розробник бачив саме цей телефон, а не вгадував.
///
/// Одним дотиком (Налаштування → Про програму, або «Виводи» → NDI) надсилає
/// текстом: пристрій і Android, відеокарту й чи працює кадр зали на ній, яким
/// шляхом іде NDI (відеокарта чи процесор, друге джерело), потік (кодер, його
/// затримка, приймачі), ефекти й чи вимкнено анімації телефона, приймачі та
/// хвіст їхнього журналу. Особистого — ні тексту слайдів, ні ключів — немає.
final class Report {

    private Report() { }

    static String text(MainActivity a) {
        StringBuilder b = new StringBuilder();
        b.append("Слово для Android ").append(App.version()).append('\n');
        b.append("Пристрій: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(", Android ").append(Build.VERSION.RELEASE)
            .append(" (API ").append(Build.VERSION.SDK_INT).append("), ").append(Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "").append('\n');
        b.append("Відеокарта: ").append(Program.renderer).append('\n');
        Program p = Program.get();
        b.append("Кадр зали на відеокарті: ").append(p != null ? "працює " + p.width() + "×" + p.height() + ", кадрів " + p.frames()
            : "НЕ працює: " + Program.lastProblem + (Prefs.b("gpuProgram", true) ? "" : " (вимкнено в налаштуваннях)")).append('\n');
        b.append("Роздільність зали: ").append(Program.hallName()).append('\n');
        b.append("Без фону: ").append(Keying.summary()).append(p != null && p.keyedOpen() ? "; кадр без фону на відеокарті: кадрів " + p.keyFrames() : "").append('\n');
        b.append("Ефекти: перехід ").append(Prefs.i("effect", HallView.FADE)).append(" / ").append(Prefs.i("effectMs", HallView.DEFAULT_MS))
            .append(" мс; закриття ").append(Prefs.i("effectClose", HallView.FADE)).append(" / ").append(Prefs.i("effectCloseMs", HallView.DEFAULT_CLOSE_MS))
            .append(" мс; анімації телефона: ").append(Settings.Global.getFloat(a.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f)).append('\n');
        b.append("NDI: ").append(Ndi.available() ? Ndi.on() ? "увімкнено" : "вимкнено" : "недоступний").append("; шлях: ")
            .append(Ndi.fast() ? "відеокарта" : Ndi.on() && Ndi.mainKeyed ? (Ndi.alphaGpu ? "відеокарта (без фону, UYVA)" : "процесор (без фону, прозоре)") : Ndi.on() ? "ПРОЦЕСОР (" + Program.ndiProblem() + ")" : "—")
            .append("; дивляться ").append(Ndi.connections).append("; кадрів ").append(Ndi.frames)
            .append("; друге (прозоре) джерело: ").append(Ndi.keySource() ? "так, дивляться " + Ndi.keyConnections : "ні")
            .append("; Wi-Fi-режим: ").append(Prefs.b("ndiWifi", false) ? "так" : "ні")
            .append("; ").append(Prefs.i("ndiW", 1280)).append(" ").append(Prefs.i("ndiFps", 25)).append(" к/с")
            .append(Ndi.problem.isEmpty() ? "" : "; проблема: " + Ndi.problem).append('\n');
        b.append("Wi-Fi телефона: ").append(NetInfo.wifi(a).isEmpty() ? "немає" : NetInfo.wifi(a) + " (" + NetInfo.verdict(a) + ")").append('\n');
        LiveStream l = LiveStream.current();
        b.append("Потік H.264: ").append(l == null ? "вимкнено" : l.width + "×" + l.height + " " + l.fps + " к/с, межа " + l.kbps + " кбіт/с, кодер зараз " + l.rateNow() + ", віддається "
            + l.kbpsNow() + "; кодер " + l.encoder() + "; затримка кодера (сер./найб.) " + l.encoderLag() + " мс; відеокарта чекала (кодер/NDI) " + Program.waits() + " мс; RTSP " + l.rtspClients()
            + ", SRT " + l.srtClients() + ", HTTP " + l.httpClients() + ", живий для телевізора (WebSocket) " + l.wsClients() + "; RTSP по UDP: " + (RtspServer.udpAllowed() ? "так" : "ні (лише TCP)")
            + (l.problems().isEmpty() ? "" : "; проблеми: " + l.problems()) + "; звук: " + l.soundState()).append('\n');
        b.append("Звук програми: ").append(SoundTap.state()).append('\n');
        b.append("Приймачі: режим ").append(Outputs.mode()).append("; ").append(Outputs.summary()).append('\n');
        for (Outputs.Device d : Outputs.devices) {
            b.append("  ").append(d.kind).append(" «").append(d.name).append("» ").append(d.model).append(d.connected ? " [показує]" : "")
                .append(d.state.isEmpty() ? "" : " — " + d.state).append(d.latency >= 0 && d.connected ? (d.latencyExact ? "; затримка екрана від ефіру " : "; відставання HLS від краю потоку (справжня затримка більша) ") + String.format(java.util.Locale.ROOT, "%.2f", d.latency) + " с" : "").append('\n');
        }
        if (!Outputs.tvLast.isEmpty()) b.append("Живий потік на телевізорі (останній замір сторінки): ").append(Outputs.tvLast).append('\n');
        String[] journal = Outputs.journalText().split("\n");
        b.append("Журнал приймачів (останнє):\n");
        for (int i = Math.max(0, journal.length - 40); i < journal.length; i++) b.append("  ").append(journal[i]).append('\n');
        b.append("Титри: рушій ").append(CaptionsPanel.engineName()).append("; режим: ").append(a.captions == null ? "?" : a.captions.modeName())
            .append("; стирати: ").append(CaptionsPanel.clearName()).append('\n');
        b.append("Хто підключений: ").append(Who.summary(a)).append('\n');
        b.append("Оновлення: ").append(Updates.auto() ? "самостійно" : "лише вручну").append("; ").append(Updates.state.isEmpty() ? "ще не перевіряли" : Updates.state)
            .append("; DLNA живий потік: ").append(LiveStream.dlnaLive() ? "так" : "ні").append('\n');
        return b.toString();
    }

    static void send(MainActivity a) {
        String text = text(a);
        a.startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, W.t("Звіт про стан «Слова»")).putExtra(Intent.EXTRA_TEXT, text), W.t("Надіслати звіт про стан")));
    }
}
