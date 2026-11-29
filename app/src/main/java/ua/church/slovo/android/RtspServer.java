package ua.church.slovo.android;

import android.util.Base64;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// RTSP-сервер живого потоку H.264 — як у IP-камери: адреса `rtsp://<пристрій>:8554/slovo`.
///
/// Це найпоширеніший спосіб завести відео в програму трансляції: RTSP беруть
/// vMix («Stream / SRT» → RTSP), Wirecast (джерело «IP-камера / RTSP»), OBS
/// («Медіаджерело» з адресою), VLC, ffmpeg, відеореєстратори й апаратні декодери.
///
/// Розмова RTSP і нарізка H.264 на пакети RTP (RFC 6184: одиночний NAL, STAP-A з
/// SPS/PPS перед ключовим кадром, FU-A для великих) — за зразком відкритої
/// бібліотеки libstreaming (© 2011–2015 GUIGUI Simon, Apache License 2.0:
/// RtspServer, H264Packetizer, RtpSocket, SenderReport), перероблено для одного
/// кодера на багатьох приймачів і для малої затримки.
///
/// Транспорт — що попросить приймач: RTP по UDP (найменша затримка) або
/// всередині з'єднання RTSP по TCP (проходить будь-яку мережу, не губить пакетів).
///
/// Звук — друга доріжка: AAC-LC 48 кГц стерео, RTP за RFC 3640 (mpeg4-generic,
/// AAC-hbr, по кадру AAC у пакеті). Мітки обох доріжок рахуються від одного
/// годинника, а звіти RTCP пов'язують їх із часом NTP — приймач зводить
/// картинку й звук сам.
/// Повільному приймачеві черга не росте: забагато в черзі — скидаємо й чекаємо
/// наступного ключового кадру, тож затримка не накопичується.
final class RtspServer {

    interface Host {
        /// Попросити кодер про ключовий кадр — новий приймач почне з нього.
        void requestKeyFrame();
        byte[] sps();
        byte[] pps();
        int fps();
        int kbps();
        /// Чи є в потоці звук (доріжка AAC).
        boolean sound();
    }

    private static final int MTU = 1400;
    /// Більше цього в черзі приймача по TCP — він не встигає: скидаємо до наступного ключового кадру.
    private static final int QUEUE_LIMIT = 768 * 1024;

    private final Host host;
    private final int port;
    private ServerSocket server;
    private DatagramSocket rtpUdp, rtcpUdp;
    private volatile boolean running;
    private final CopyOnWriteArrayList<Client> clients = new CopyOnWriteArrayList<>();
    private final int ssrc = (int) (Math.random() * Integer.MAX_VALUE);
    private int seq = (int) (Math.random() * 30000);
    private long packetsSent, octetsSent, lastReport, lastRtpTime;
    // Доріжка звуку — свій номер джерела й лічильники.
    private final int ssrcAudio = (int) (Math.random() * Integer.MAX_VALUE);
    private int seqAudio = (int) (Math.random() * 30000);
    private long packetsAudio, octetsAudio, lastReportAudio;
    String problem = "";

    RtspServer(Host host, int port) {
        this.host = host;
        this.port = port;
    }

    int port() { return port; }

    /// Хто дивиться: адреса й спосіб доставки (для «Хто підключений»).
    java.util.List<String> who() {
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        for (Client c : clients) {
            if (!c.playing) continue;
            InetAddress at = c.address != null ? c.address : c.socket.getInetAddress();
            out.add((at == null ? "?" : at.getHostAddress()) + (c.tcp ? " · TCP" : " · UDP"));
        }
        return out;
    }

    int clients() {
        int n = 0;
        for (Client c : clients) if (c.playing) n++;
        return n;
    }

    /// RTSP по UDP (найменша затримка) — типово так (власник 29.11: «rtsp заработал, добавь udp»). Брандмауер
    /// комп'ютера може не пускати вхідних пакетів UDP (Windows — часто): тоді VLC за 10 с, а ffmpeg (OBS, vMix) за
    /// своїм тайм-аутом самі перепитують через TCP. Вимкнути — «Виводи» → «Потік H.264» → «RTSP по UDP».
    static boolean udpAllowed() { return Prefs.b("rtspUdp", true); }

    void start() {
        try {
            server = new ServerSocket();
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(port));
            // Пара портів RTP/RTCP для приймачів по UDP — спільна для всіх.
            rtpUdp = new DatagramSocket(0);
            rtcpUdp = new DatagramSocket(rtpUdp.getLocalPort() + 1);
        } catch (Exception e) {
            try {
                if (rtpUdp != null && rtcpUdp == null) {
                    rtpUdp.close();
                    rtpUdp = new DatagramSocket();
                    rtcpUdp = new DatagramSocket();
                }
            } catch (Exception ignored) { }
            if (server == null || !server.isBound()) {
                problem = W.f("порт %d зайнятий", port);
                return;
            }
        }
        running = true;
        Thread t = new Thread(this::accept, "slovo-rtsp");
        t.setDaemon(true);
        t.start();
    }

    void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (Exception ignored) { }
        for (Client c : clients) c.close();
        clients.clear();
        if (rtpUdp != null) rtpUdp.close();
        if (rtcpUdp != null) rtcpUdp.close();
    }

    private void accept() {
        while (running) {
            try {
                Socket s = server.accept();
                s.setTcpNoDelay(true);
                Client c = new Client(s);
                clients.add(c);
                Thread t = new Thread(c::talk, "slovo-rtsp-client");
                t.setDaemon(true);
                t.start();
            } catch (Exception e) {
                return;
            }
        }
    }

    // MARK: Нарізка кадру на пакети RTP

    /// Кадр H.264 з кодера (Annex B), мітка — 90 кГц; `wallMs` — коли кадр знято (для звітів RTCP).
    synchronized void video(byte[] unit, long pts90k, boolean keyframe, long wallMs) {
        if (clients.isEmpty()) return;
        int rtpTime = (int) pts90k;
        lastRtpTime = pts90k;
        ArrayList<byte[]> packets = new ArrayList<>();
        ArrayList<int[]> nals = TsMuxer.nals(unit);
        boolean hasSps = false;
        for (int[] n : nals) if ((unit[n[0]] & 0x1F) == 7) hasSps = true;
        if (keyframe && !hasSps) {
            // SPS і PPS одним пакетом STAP-A перед ключовим кадром — приймач почне й без SDP.
            byte[] sps = host.sps(), pps = host.pps();
            if (sps != null && pps != null) {
                byte[] stap = new byte[1 + 2 + sps.length + 2 + pps.length];
                stap[0] = (byte) ((sps[0] & 0x60) | 24);
                stap[1] = (byte) (sps.length >> 8);
                stap[2] = (byte) sps.length;
                System.arraycopy(sps, 0, stap, 3, sps.length);
                stap[3 + sps.length] = (byte) (pps.length >> 8);
                stap[4 + sps.length] = (byte) pps.length;
                System.arraycopy(pps, 0, stap, 5 + sps.length, pps.length);
                packets.add(rtp(stap, 0, stap.length, rtpTime, false));
            }
        }
        for (int i = 0; i < nals.size(); i++) {
            int start = nals.get(i)[0], length = nals.get(i)[1];
            int type = unit[start] & 0x1F;
            if (type == 9 || length <= 0) continue;   // роздільник AUD у RTP не потрібен
            boolean last = i == nals.size() - 1;
            if (length <= MTU) {
                packets.add(rtp(unit, start, length, rtpTime, last));
                continue;
            }
            // FU-A: перший байт NAL — у заголовок, решта — шматками.
            byte indicator = (byte) ((unit[start] & 0x60) | 28);
            int at = start + 1, end = start + length;
            boolean first = true;
            while (at < end) {
                int size = Math.min(MTU - 2, end - at);
                boolean final_ = at + size >= end;
                byte[] fu = new byte[2 + size];
                fu[0] = indicator;
                fu[1] = (byte) ((first ? 0x80 : 0) | (final_ ? 0x40 : 0) | type);
                System.arraycopy(unit, at, fu, 2, size);
                packets.add(rtp(fu, 0, fu.length, rtpTime, last && final_));
                at += size;
                first = false;
            }
        }
        for (Client c : clients) if (c.playing) c.deliver(packets, keyframe);
        long now = System.currentTimeMillis();
        if (now - lastReport > 5000) {
            lastReport = now;
            byte[] sr = senderReport(ssrc, rtpTime, wallMs, packetsSent, octetsSent);
            for (Client c : clients) if (c.playing) c.report(sr, false);
        }
    }

    /// Кадр AAC без заголовка (як дає кодер), мітка — 48 кГц.
    synchronized void audio(byte[] aac, int rtpTime, long wallMs) {
        if (clients.isEmpty() || aac.length == 0 || aac.length > 8191) return;
        // RFC 3640, AAC-hbr: довжина заголовків AU (16 біт), заголовок AU — розмір (13 біт) і номер (3 біти), далі кадр.
        byte[] p = new byte[12 + 4 + aac.length];
        p[0] = (byte) 0x80;
        p[1] = (byte) (0x80 | 97);   // кожен пакет — цілий кадр, тож маркер завжди
        seqAudio = (seqAudio + 1) & 0xFFFF;
        p[2] = (byte) (seqAudio >> 8);
        p[3] = (byte) seqAudio;
        put(p, 4, rtpTime);
        put(p, 8, ssrcAudio);
        p[12] = 0;
        p[13] = 16;
        p[14] = (byte) (aac.length >> 5);
        p[15] = (byte) ((aac.length & 0x1F) << 3);
        System.arraycopy(aac, 0, p, 16, aac.length);
        packetsAudio++;
        octetsAudio += 4 + aac.length;
        for (Client c : clients) if (c.playing) c.deliverAudio(p);
        long now = System.currentTimeMillis();
        if (now - lastReportAudio > 5000) {
            lastReportAudio = now;
            byte[] sr = senderReport(ssrcAudio, rtpTime, wallMs, packetsAudio, octetsAudio);
            for (Client c : clients) if (c.playing) c.report(sr, true);
        }
    }

    private byte[] rtp(byte[] data, int offset, int length, int rtpTime, boolean marker) {
        byte[] p = new byte[12 + length];
        p[0] = (byte) 0x80;
        p[1] = (byte) ((marker ? 0x80 : 0) | 96);
        seq = (seq + 1) & 0xFFFF;
        p[2] = (byte) (seq >> 8);
        p[3] = (byte) seq;
        p[4] = (byte) (rtpTime >> 24);
        p[5] = (byte) (rtpTime >> 16);
        p[6] = (byte) (rtpTime >> 8);
        p[7] = (byte) rtpTime;
        p[8] = (byte) (ssrc >> 24);
        p[9] = (byte) (ssrc >> 16);
        p[10] = (byte) (ssrc >> 8);
        p[11] = (byte) ssrc;
        System.arraycopy(data, offset, p, 12, length);
        packetsSent++;
        octetsSent += length;
        return p;
    }

    /// RTCP Sender Report: відповідність годинника NTP і міток RTP — для синхронізації в приймачі.
    /// Час NTP — коли знято саме цей кадр (не коли пішов звіт): так картинка й звук зводяться точно.
    private static byte[] senderReport(int source, int rtpTime, long wallMs, long packets, long octets) {
        byte[] p = new byte[28];
        p[0] = (byte) 0x80;
        p[1] = (byte) 200;
        p[3] = 6;   // довжина в 32-бітних словах мінус один
        put(p, 4, source);
        long ms = wallMs + 2208988800000L;   // NTP рахує від 1900 року
        long seconds = ms / 1000, fraction = ((ms % 1000) << 32) / 1000;
        put(p, 8, (int) seconds);
        put(p, 12, (int) fraction);
        put(p, 16, rtpTime);
        put(p, 20, (int) packets);
        put(p, 24, (int) octets);
        return p;
    }

    private static void put(byte[] p, int at, int v) {
        p[at] = (byte) (v >> 24);
        p[at + 1] = (byte) (v >> 16);
        p[at + 2] = (byte) (v >> 8);
        p[at + 3] = (byte) v;
    }

    // MARK: Один приймач

    private final class Client {
        private final Socket socket;
        private OutputStream out;
        private final String session = Long.toHexString(Double.doubleToLongBits(Math.random())).substring(0, 12).toUpperCase(Locale.ROOT);
        volatile boolean playing;
        private boolean tcp;
        private int rtpChannel, rtcpChannel;
        private InetAddress address;
        private int rtpPort, rtcpPort;
        // Доріжка звуку: свої канали (TCP) чи порти (UDP); -1 — приймач звуку не просив.
        private int audioChannel = -1, audioRtcpChannel = -1, audioPort = -1, audioRtcpPort = -1;
        /// Чекаємо ключового кадру: на початку й після скидання черги.
        private volatile boolean needsKey = true;
        private final ArrayList<byte[]> queue = new ArrayList<>();
        private int queued;
        private Thread writer;

        Client(Socket s) { socket = s; }

        void close() {
            playing = false;
            try { socket.close(); } catch (Exception ignored) { }
            synchronized (queue) { queue.notifyAll(); }
        }

        /// Помилок відправки UDP підряд. Одна-дві на Wi-Fi — звична річ (ключовий кадр — сотня пакетів разом,
        /// буфер мережі на мить повний); раніше перша ж помилка назавжди відключала приймача — RTSP «не працював».
        private int udpErrors;

        // Позначки пакетів у черзі для UDP (замість каналу TCP): куди слати.
        private static final int UDP_RTP = 0, UDP_RTCP = 1, UDP_AUDIO = 2, UDP_AUDIO_RTCP = 3;

        /// Пакет по UDP (з потоку відправлення, не з кодера): не вийшло — коротко почекати й спробувати ще;
        /// відключаємо лише після довгої серії помилок.
        private void sendUdp(byte[] framed) {
            int tag = framed[1];
            int port = tag == UDP_RTP ? rtpPort : tag == UDP_RTCP ? rtcpPort : tag == UDP_AUDIO ? audioPort : audioRtcpPort;
            if (port < 0) return;
            DatagramSocket via = tag == UDP_RTCP || tag == UDP_AUDIO_RTCP ? rtcpUdp : rtpUdp;
            for (int attempt = 0; attempt < 3; attempt++) {
                try {
                    via.send(new DatagramPacket(framed, 4, framed.length - 4, address, port));
                    udpErrors = 0;
                    return;
                } catch (Exception e) {
                    try { Thread.sleep(2); } catch (InterruptedException ignored) { }
                }
            }
            if (++udpErrors > 200) close();
        }

        /// Пакет з чотирма байтами спереду: '$', канал (TCP) чи позначка (UDP), довжина.
        private byte[] frame(int channel, byte[] p) {
            byte[] framed = new byte[4 + p.length];
            framed[0] = '$';
            framed[1] = (byte) channel;
            framed[2] = (byte) (p.length >> 8);
            framed[3] = (byte) p.length;
            System.arraycopy(p, 0, framed, 4, p.length);
            return framed;
        }

        /// Пакети одного кадру — у чергу; у мережу їх пише окремий потік (і TCP, і UDP).
        /// Раніше UDP слався просто з потоку кодера: коли мережа не встигала, відправка чекала, кодер ставав,
        /// а за ним відеокарта, NDI, усі потоки й навіть кнопки програми.
        void deliver(ArrayList<byte[]> packets, boolean keyframe) {
            if (needsKey) {
                if (!keyframe) return;
                needsKey = false;
            }
            synchronized (queue) {
                if (queued > QUEUE_LIMIT) {
                    // Приймач не встигає (слабкий Wi-Fi): не копичити затримку — скинути все й почати з ключового кадру.
                    queue.clear();
                    queued = 0;
                    needsKey = true;
                    host.requestKeyFrame();
                    return;
                }
                for (byte[] p : packets) {
                    byte[] framed = frame(tcp ? rtpChannel : UDP_RTP, p);
                    queue.add(framed);
                    queued += framed.length;
                }
                queue.notifyAll();
            }
        }

        /// Пакет звуку — лише коли приймач узяв доріжку звуку й уже показує картинку (після ключового кадру).
        void deliverAudio(byte[] p) {
            if (needsKey) return;
            if (tcp ? audioChannel < 0 : audioPort < 0) return;
            byte[] framed = frame(tcp ? audioChannel : UDP_AUDIO, p);
            synchronized (queue) {
                if (queued > QUEUE_LIMIT) return;   // черга переповнена — скине її кадр відео
                queue.add(framed);
                queued += framed.length;
                queue.notifyAll();
            }
        }

        void report(byte[] sr, boolean audio) {
            if (audio && audioChannel < 0 && audioPort < 0) return;
            byte[] framed = frame(tcp ? (audio ? audioRtcpChannel : rtcpChannel) : (audio ? UDP_AUDIO_RTCP : UDP_RTCP), sr);
            synchronized (queue) {
                queue.add(framed);
                queued += framed.length;
                queue.notifyAll();
            }
        }

        /// Окремий потік пише в мережу (TCP чи UDP): повільний приймач не гальмує кодер і інших.
        private void write() {
            ArrayList<byte[]> batch = new ArrayList<>();
            while (playing) {
                synchronized (queue) {
                    while (playing && queue.isEmpty()) {
                        try { queue.wait(1000); } catch (InterruptedException e) { return; }
                    }
                    batch.addAll(queue);
                    queue.clear();
                    queued = 0;
                }
                try {
                    if (tcp) {
                        synchronized (this) {
                            for (byte[] b : batch) out.write(b);
                            out.flush();
                        }
                    } else {
                        for (byte[] b : batch) {
                            if (!playing) break;
                            sendUdp(b);
                        }
                    }
                } catch (Exception e) {
                    close();
                    return;
                }
                batch.clear();
            }
        }

        void talk() {
            try {
                socket.setSoTimeout(0);
                InputStream in = new BufferedInputStream(socket.getInputStream());
                out = socket.getOutputStream();
                while (true) {
                    int first = in.read();
                    if (first < 0) break;
                    if (first == '$') {
                        // Звіти RTCP від приймача всередині TCP — читаємо й відкидаємо.
                        in.read();
                        int length = (in.read() << 8) | in.read();
                        for (int i = 0; i < length && in.read() >= 0; i++) { /* пропускаємо */ }
                        continue;
                    }
                    String request = readRequest(in, first);
                    if (request == null) break;
                    if (!answer(request)) break;
                }
            } catch (Exception ignored) {
                // приймач пішов
            } finally {
                close();
                clients.remove(this);
            }
        }

        private String readRequest(InputStream in, int first) throws Exception {
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            head.write(first);
            int state = 0, b;
            while (head.size() < 8192 && (b = in.read()) >= 0) {
                head.write(b);
                state = b == '\r' ? (state == 2 ? 3 : 1) : b == '\n' ? (state == 1 ? 2 : state == 3 ? 4 : 0) : 0;
                if (state == 4) break;
            }
            String text = head.toString("UTF-8");
            Matcher m = Pattern.compile("(?i)Content-Length:\\s*(\\d+)").matcher(text);
            if (m.find()) {
                int n = Integer.parseInt(m.group(1));
                for (int i = 0; i < n && in.read() >= 0; i++) { /* тіло запиту не потрібне */ }
            }
            return state == 4 ? text : null;
        }

        private String header(String request, String name) {
            Matcher m = Pattern.compile("(?im)^" + name + ":\\s*(.+?)\\s*$").matcher(request);
            return m.find() ? m.group(1) : "";
        }

        private boolean answer(String request) throws Exception {
            String line = request.substring(0, request.indexOf('\r') > 0 ? request.indexOf('\r') : request.length());
            String[] parts = line.split(" ");
            String method = parts[0].toUpperCase(Locale.ROOT), uri = parts.length > 1 ? parts[1] : "";
            String cseq = header(request, "CSeq");
            StringBuilder extra = new StringBuilder();
            String body = "";
            int code = 200;
            switch (method) {
                case "OPTIONS":
                    extra.append("Public: OPTIONS, DESCRIBE, SETUP, PLAY, PAUSE, TEARDOWN, GET_PARAMETER\r\n");
                    break;
                case "DESCRIBE": {
                    byte[] sps = host.sps(), pps = host.pps();
                    if (sps == null || pps == null) {
                        code = 503;   // кодер ще не запустився — приймач спробує ще
                        break;
                    }
                    String ip = socket.getLocalAddress().getHostAddress();
                    String base = "rtsp://" + ip + ":" + port + "/" + path(uri) + "/";
                    body = sdp(ip, sps, pps);
                    extra.append("Content-Base: ").append(base).append("\r\n");
                    extra.append("Content-Type: application/sdp\r\n");
                    break;
                }
                case "SETUP": {
                    String transport = header(request, "Transport");
                    // Доріжка 1 — звук; усе інше (trackID=0 чи без номера) — картинка.
                    boolean audio = uri.contains("trackID=1");
                    int source = audio ? ssrcAudio : ssrc;
                    Matcher interleaved = Pattern.compile("interleaved=(\\d+)(?:-(\\d+))?").matcher(transport);
                    Matcher ports = Pattern.compile("client_port=(\\d+)(?:-(\\d+))?").matcher(transport);
                    if (audio && !host.sound()) {
                        code = 404;
                    } else if (transport.toUpperCase(Locale.ROOT).contains("TCP") || interleaved.find()) {
                        tcp = true;
                        interleaved.reset();
                        int rtp = interleaved.find() ? Integer.parseInt(interleaved.group(1)) : audio ? 2 : 0;
                        int rtcp = interleaved.group(2) != null ? Integer.parseInt(interleaved.group(2)) : rtp + 1;
                        if (audio) {
                            audioChannel = rtp;
                            audioRtcpChannel = rtcp;
                        } else {
                            rtpChannel = rtp;
                            rtcpChannel = rtcp;
                        }
                        extra.append("Transport: RTP/AVP/TCP;unicast;interleaved=").append(rtp).append('-').append(rtcp)
                            .append(";ssrc=").append(String.format("%08X", source)).append("\r\n");
                    } else if (ports.find() && udpAllowed()) {
                        tcp = false;
                        address = socket.getInetAddress();
                        int rtp = Integer.parseInt(ports.group(1));
                        int rtcp = ports.group(2) != null ? Integer.parseInt(ports.group(2)) : rtp + 1;
                        if (audio) {
                            audioPort = rtp;
                            audioRtcpPort = rtcp;
                        } else {
                            rtpPort = rtp;
                            rtcpPort = rtcp;
                        }
                        extra.append("Transport: RTP/AVP;unicast;client_port=").append(rtp).append('-').append(rtcp)
                            .append(";server_port=").append(rtpUdp.getLocalPort()).append('-').append(rtcpUdp.getLocalPort())
                            .append(";ssrc=").append(String.format("%08X", source)).append("\r\n");
                    } else {
                        // Unsupported Transport: UDP вимкнено в налаштуваннях — на цю відповідь VLC, OBS, vMix і ffmpeg
                        // самі перепитують через TCP. Багатоадресну розсилку не даємо — Wi-Fi її не любить.
                        code = 461;
                    }
                    extra.append("Session: ").append(session).append(";timeout=60\r\n");
                    break;
                }
                case "PLAY":
                    extra.append("Session: ").append(session).append("\r\n");
                    extra.append("Range: npt=0.000-\r\n");
                    needsKey = true;
                    playing = true;
                    if (writer == null || !writer.isAlive()) {   // після PAUSE потік запису закінчився — новий
                        writer = new Thread(this::write, "slovo-rtsp-writer");
                        writer.setDaemon(true);
                        writer.start();
                    }
                    host.requestKeyFrame();
                    break;
                case "PAUSE":
                    playing = false;
                    extra.append("Session: ").append(session).append("\r\n");
                    break;
                case "TEARDOWN":
                    respond(200, cseq, "Session: " + session + "\r\n", "");
                    return false;
                case "GET_PARAMETER":
                case "SET_PARAMETER":
                    extra.append("Session: ").append(session).append("\r\n");
                    break;
                default:
                    code = 405;
                    break;
            }
            respond(code, cseq, extra.toString(), body);
            return true;
        }

        private void respond(int code, String cseq, String extra, String body) throws Exception {
            String reason = code == 200 ? "OK" : code == 461 ? "Unsupported Transport" : code == 503 ? "Service Unavailable"
                : code == 404 ? "Not Found" : "Method Not Allowed";
            byte[] content = body.getBytes(StandardCharsets.UTF_8);
            String head = "RTSP/1.0 " + code + " " + reason + "\r\nCSeq: " + cseq + "\r\nServer: Slovo for Android\r\n"
                + extra + "Content-Length: " + content.length + "\r\n\r\n";
            synchronized (this) {
                out.write(head.getBytes(StandardCharsets.UTF_8));
                out.write(content);
                out.flush();
            }
        }
    }

    /// Шлях з адреси (`rtsp://ip:8554/slovo/trackID=0` → `slovo`); порожній — `slovo`.
    private static String path(String uri) {
        String p = uri.replaceFirst("(?i)^rtsp://[^/]+", "").replaceAll("^/+|/+$", "");
        int cut = p.indexOf('/');
        if (cut > 0) p = p.substring(0, cut);
        return p.isEmpty() || p.startsWith("trackID") ? "slovo" : p;
    }

    private String sdp(String ip, byte[] sps, byte[] pps) {
        String profile = sps.length >= 4 ? String.format("%02X%02X%02X", sps[1] & 0xFF, sps[2] & 0xFF, sps[3] & 0xFF) : "42E01F";
        return "v=0\r\n"
            + "o=- " + ssrc + " 1 IN IP4 " + ip + "\r\n"
            + "s=Slovo\r\n"
            + "i=Slovo for Android live\r\n"
            + "c=IN IP4 0.0.0.0\r\n"
            + "t=0 0\r\n"
            + "a=tool:Slovo for Android\r\n"
            + "a=type:broadcast\r\n"
            + "a=range:npt=0-\r\n"
            + "a=control:*\r\n"
            + "m=video 0 RTP/AVP 96\r\n"
            + "b=AS:" + host.kbps() + "\r\n"
            + "a=rtpmap:96 H264/90000\r\n"
            + "a=fmtp:96 packetization-mode=1;profile-level-id=" + profile + ";sprop-parameter-sets="
            + Base64.encodeToString(sps, Base64.NO_WRAP) + "," + Base64.encodeToString(pps, Base64.NO_WRAP) + "\r\n"
            + "a=framerate:" + host.fps() + "\r\n"
            + "a=control:trackID=0\r\n"
            + (host.sound()
                // AAC-LC, 48 кГц, стерео: AudioSpecificConfig = 0x1190.
                ? "m=audio 0 RTP/AVP 97\r\n"
                + "b=AS:" + LiveStream.AUDIO_KBPS + "\r\n"
                + "a=rtpmap:97 MPEG4-GENERIC/48000/2\r\n"
                + "a=fmtp:97 streamtype=5;profile-level-id=41;mode=AAC-hbr;config=1190;SizeLength=13;IndexLength=3;IndexDeltaLength=3\r\n"
                + "a=control:trackID=1\r\n"
                : "");
    }
}
