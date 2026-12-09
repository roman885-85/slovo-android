package ua.church.slovo.android;

import android.content.Context;
import android.util.Log;

import org.webrtc.CandidatePairChangeEvent;
import org.webrtc.DataChannel;
import org.webrtc.EncodedImage;
import org.webrtc.IceCandidate;
import org.webrtc.JavaI420Buffer;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RTCStats;
import org.webrtc.RtpParameters;
import org.webrtc.RtpReceiver;
import org.webrtc.RtpSender;
import org.webrtc.RtpTransceiver;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.VideoCodecInfo;
import org.webrtc.VideoCodecStatus;
import org.webrtc.VideoDecoder;
import org.webrtc.VideoDecoderFactory;
import org.webrtc.VideoEncoder;
import org.webrtc.VideoEncoderFactory;
import org.webrtc.VideoFrame;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;
import org.webrtc.audio.JavaAudioDeviceModule;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/// Живий потік на телевізор через WebRTC — по UDP (SRTP), замість WebSocket по TCP.
///
/// Чому: TCP при втраті пакета зупиняє все, що за ним, а Wi-Fi телевізора то відпускає, то душить — на екрані «слайди».
/// WebRTC втрачений пакет перепитує (NACK) лише тоді, коли встигне, сам міряє пропускну здатність мережі (GCC) і кажe
/// кодеру, скільки віддавати, а зіпсований кадр лікує запитом нового ключового (PLI) — без зупинки всього потоку.
///
/// Як: кодер H.264 залишається нашим (MediaCodec із поверхні, один на всі виходи). До WebRTC кадри йдуть без
/// перекодування — «наскрізним кодером» (`PassEncoder`): сторінка з бібліотеки бачить звичайний VideoEncoder, а він
/// віддає їй готовий кадр Annex-B, що вийшов із нашого кодера. Скільки мережа тягне (setRates), каже кодеру
/// `LiveStream.rtcRate`. Телефон — той, хто пропонує з'єднання (offer): тоді він «керуючий» у ICE і з'єднання
/// складається й за NAT емулятора, й коли телевізор ховає свою адресу за mDNS (.local).
///
/// Звук іде окремо, WebSocket-ом (AAC), як і раніше: власного захоплення звуку програми в WebRTC немає.
/// Бібліотеки в збірці немає чи вона не завантажилась — `ready()` дає false, потік іде WebSocket-ом.
final class RtcOut {
    private static final String TAG = "SlovoRtc";
    private static final List<Peer> peers = new CopyOnWriteArrayList<>();
    private static PeerConnectionFactory factory;
    private static boolean tried;
    private static volatile boolean ok;

    private RtcOut() { }

    /// Бібліотека є й завантажилась.
    static synchronized boolean ready(Context c) {
        if (tried) return ok;
        tried = true;
        try {
            Context app = c.getApplicationContext();
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(app).createInitializationOptions());
            factory = PeerConnectionFactory.builder()
                .setVideoEncoderFactory(new Encoders())
                .setVideoDecoderFactory(new NoDecoders())
                .setAudioDeviceModule(JavaAudioDeviceModule.builder(app).createAudioDeviceModule())
                .createPeerConnectionFactory();
            ok = true;
        } catch (Throwable t) {
            Log.w(TAG, "WebRTC недоступний: " + t);
            ok = false;
        }
        return ok;
    }

    /// Є хоч одне з'єднання (кодеру тоді керує WebRTC, а не черга WebSocket).
    static boolean active() { return !peers.isEmpty(); }

    static int count() { return peers.size(); }

    /// Найменша оцінка мережі серед з'єднань, кбіт/с; 0 — ще не було.
    static int targetKbps() {
        int best = 0;
        for (Peer p : peers) if (p.targetKbps > 0 && (best == 0 || p.targetKbps < best)) best = p.targetKbps;
        return best;
    }

    /// Рядок для журналу й стенда.
    static String diag() {
        StringBuilder b = new StringBuilder();
        for (Peer p : peers) b.append(p.ip).append(' ').append(p.state).append(" ціль ").append(p.targetKbps).append(" кбіт/с · ")
            .append(p.stats).append(" | ");
        return b.toString();
    }

    // MARK: Домовленість (SDP)

    /// Пропозиція для сторінки телевізора (чекає, поки зберуться адреси, до 3 с). Повертає SDP.
    static String[] offer(Context ctx, String ip, int width, int height, int maxKbps, int startKbps) throws Exception {
        if (!ready(ctx)) throw new IllegalStateException("WebRTC недоступний у цій збірці");
        for (Peer old : peers) if (old.ip.equals(ip)) old.close("новий запит із тієї ж адреси");
        Peer p = new Peer(ip, width, height);
        PeerConnection.RTCConfiguration cfg = new PeerConnection.RTCConfiguration(new ArrayList<>());
        cfg.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        cfg.continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE;
        cfg.tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.DISABLED;
        cfg.bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE;
        cfg.rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE;
        cfg.disableIPv6OnWifi = true;
        p.pc = factory.createPeerConnection(cfg, p.observer);
        if (p.pc == null) throw new IllegalStateException("не вдалося створити з'єднання WebRTC");
        peers.add(p);
        try {
            p.src = factory.createVideoSource(false);
            p.src.getCapturerObserver().onCapturerStarted(true);
            p.track = factory.createVideoTrack("hall", p.src);
            RtpTransceiver t = p.pc.addTransceiver(p.track,
                new RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY));
            p.sender = t.getSender();
            RtpParameters rp = p.sender.getParameters();
            // Картинку не зменшувати й кадри не вилучати «для економії»: розмір і частоту кадрів задає наш кодер.
            rp.degradationPreference = RtpParameters.DegradationPreference.DISABLED;
            for (RtpParameters.Encoding e : rp.encodings) {
                e.maxBitrateBps = maxKbps * 1000;
                e.minBitrateBps = 150_000;
                e.maxFramerate = 60;
                e.scaleResolutionDownBy = 1.0;
            }
            p.sender.setParameters(rp);
            p.pc.setBitrate(150_000, startKbps * 1000, maxKbps * 1000);
            Sdp created = new Sdp();
            p.pc.createOffer(created, new MediaConstraints());
            if (!created.await() || created.sdp == null) throw new IllegalStateException("не вдалося скласти пропозицію: " + created.error);
            Sdp set = new Sdp();
            p.pc.setLocalDescription(set, created.sdp);
            if (!set.await() || set.error != null) throw new IllegalStateException("не вдалося прийняти пропозицію: " + set.error);
            p.gathered.await(3, TimeUnit.SECONDS);
            SessionDescription local = p.pc.getLocalDescription();
            if (local == null) throw new IllegalStateException("немає опису з'єднання");
            Log.i(TAG, "пропозиція для " + ip + ": " + candidates(local.description));
            Log.i(TAG, "кодеки пропозиції: " + codecs(local.description));
            return new String[] {p.id, local.description};
        } catch (Throwable t) {
            p.close("помилка пропозиції: " + t);
            throw t;
        }
    }

    /// Перелік NAL у кадрі Annex-B: «тип:розмір[байти]» (SPS і PPS — повністю, решта — перші 6 байтів).
    static String nals(byte[] d) {
        StringBuilder b = new StringBuilder();
        int n = d.length, last = -1, lastType = 0;
        for (int i = 0; i + 3 < n; i++) {
            if (d[i] == 0 && d[i + 1] == 0 && (d[i + 2] == 1 || (d[i + 2] == 0 && d[i + 3] == 1))) {
                int at = i + (d[i + 2] == 1 ? 3 : 4);
                if (last >= 0) nal(b, d, last, i, lastType);
                last = at;
                lastType = at < n ? d[at] & 0x1F : -1;
                i = at - 1;
            }
        }
        if (last >= 0) nal(b, d, last, n, lastType);
        return b.toString().trim();
    }

    private static void nal(StringBuilder b, byte[] d, int from, int to, int type) {
        b.append(type).append(':').append(to - from).append('[');
        int cap = type == 7 || type == 8 ? to : Math.min(to, from + 6);
        for (int k = from; k < cap; k++) b.append(String.format(java.util.Locale.ROOT, "%02x", d[k] & 0xFF));
        b.append("] ");
    }

    /// Кодеки з SDP (рядки m=video, rtpmap, fmtp) — для журналу: що саме домовлено.
    private static String codecs(String sdp) {
        StringBuilder b = new StringBuilder();
        for (String l : sdp.split("\r\n")) if (l.startsWith("m=video") || l.startsWith("a=rtpmap:") && (l.contains("H264") || l.contains("rtx")) || l.startsWith("a=fmtp:") && l.contains("profile-level-id")) b.append(l).append(" | ");
        return b.toString();
    }

    private static String candidates(String sdp) {
        StringBuilder b = new StringBuilder();
        for (String l : sdp.split("\r\n")) if (l.startsWith("a=candidate:")) b.append(l.substring(12)).append("; ");
        return b.toString();
    }

    /// Відповідь телевізора. Його адреси браузер ховає за «ім'я.local» (mDNS), а бібліотека телефона їх не розкриє — підставляємо
    /// адресу, з якої телевізор прийшов по HTTP (на стенді — `rtcPeerIp`).
    static void answer(String id, String sdp, String ip) throws Exception {
        Peer p = find(id);
        if (p == null) throw new IllegalStateException("з'єднання вже закрито");
        String host = Prefs.s("rtcPeerIp", "");
        if (host.isEmpty()) host = ip;
        String fixed = sdp.replaceAll("(a=candidate:\\S+ \\d+ \\S+ \\d+ )[^ ]+\\.local( \\d+ typ)", "$1" + host + "$2");
        Log.i(TAG, "відповідь від " + ip + ": " + candidates(fixed));
        Log.i(TAG, "кодеки відповіді: " + codecs(fixed));
        Sdp set = new Sdp();
        p.pc.setRemoteDescription(set, new SessionDescription(SessionDescription.Type.ANSWER, fixed));
        if (!set.await() || set.error != null) {
            p.close("відповідь не прийнято: " + set.error);
            throw new IllegalStateException("відповідь не прийнято: " + set.error);
        }
        p.state = "з'єднуюсь";
    }

    private static Peer find(String id) {
        for (Peer p : peers) if (p.id.equals(id)) return p;
        return null;
    }

    static void closeAll(String why) {
        for (Peer p : peers) p.close(why);
    }

    // MARK: Кадри з кодера

    /// Кадр Annex-B (ключовий — із SPS/PPS) від кодера: у чергу кожного з'єднання й поштовх бібліотеці.
    static void video(byte[] annexB, long ptsUs, boolean key) {
        for (Peer p : peers) p.push(annexB, ptsUs, key);
    }

    // MARK: З'єднання з одним телевізором

    private static final class Pending {
        final byte[] data;
        final boolean key;

        Pending(byte[] data, boolean key) {
            this.data = data;
            this.key = key;
        }
    }

    private static final class Peer {
        final String id = UUID.randomUUID().toString().substring(0, 8), ip;
        final int width, height;
        PeerConnection pc;
        VideoSource src;
        VideoTrack track;
        RtpSender sender;
        JavaI420Buffer dummy;
        final ArrayDeque<Pending> queue = new ArrayDeque<>();
        final CountDownLatch gathered = new CountDownLatch(1);
        volatile PassEncoder encoder;
        volatile boolean started, closed;
        volatile int targetKbps;
        volatile String state = "готую", stats = "";
        volatile long disconnectedAt;
        long statsAt, lastKeyAsk;
        /// Лічильники кадрів — для журналу: де саме губиться картинка.
        volatile long nKey, nDelta, nSkip, nOverflow, nOut, nEmpty;

        Peer(String ip, int width, int height) {
            this.ip = ip;
            this.width = width;
            this.height = height;
            dummy = JavaI420Buffer.allocate(width, height);
        }

        final PeerConnection.Observer observer = new PeerConnection.Observer() {
            @Override public void onSignalingChange(PeerConnection.SignalingState s) { }

            @Override public void onIceConnectionChange(PeerConnection.IceConnectionState s) {
                Log.i(TAG, ip + " ICE: " + s);
            }

            @Override public void onIceConnectionReceivingChange(boolean b) { }

            @Override public void onIceGatheringChange(PeerConnection.IceGatheringState s) {
                if (s == PeerConnection.IceGatheringState.COMPLETE) gathered.countDown();
            }

            @Override public void onIceCandidate(IceCandidate c) { }

            @Override public void onIceCandidatesRemoved(IceCandidate[] c) { }

            @Override public void onAddStream(MediaStream m) { }

            @Override public void onRemoveStream(MediaStream m) { }

            @Override public void onDataChannel(DataChannel d) { }

            @Override public void onRenegotiationNeeded() { }

            @Override public void onSelectedCandidatePairChanged(CandidatePairChangeEvent e) {
                Log.i(TAG, ip + " пара: " + e.reason);
            }

            @Override public void onConnectionChange(PeerConnection.PeerConnectionState s) {
                Log.i(TAG, ip + " з'єднання: " + s);
                state = s.name().toLowerCase();
                if (s == PeerConnection.PeerConnectionState.CONNECTED) {
                    disconnectedAt = 0;
                    askKey(true);
                } else if (s == PeerConnection.PeerConnectionState.DISCONNECTED) {
                    disconnectedAt = System.currentTimeMillis();
                } else if (s == PeerConnection.PeerConnectionState.FAILED || s == PeerConnection.PeerConnectionState.CLOSED) {
                    close("з'єднання " + s);
                }
            }
        };

        /// Ключовий кадр від нашого кодера (бібліотека просить його, коли приймач втратив кадр).
        void askKey(boolean force) {
            long now = System.currentTimeMillis();
            if (!force && now - lastKeyAsk < 400) return;
            lastKeyAsk = now;
            LiveStream.keyFrame();
        }

        void push(byte[] data, long ptsUs, boolean key) {
            if (closed || src == null) return;
            if (!started) {
                if (!key) {
                    nSkip++;
                    return;
                }
                started = true;
            }
            synchronized (queue) {
                if (queue.size() >= 8) {
                    // Бібліотека не бере кадрів (пауза через малу швидкість чи перевантаження): чекати нового ключового.
                    queue.clear();
                    started = false;
                    nOverflow++;
                    askKey(true);
                    return;
                }
                queue.add(new Pending(data, key));
                if (key) {
                    nKey++;
                    if (nKey <= 3) Log.i(TAG, ip + ": ключовий кадр " + data.length + " Б, NAL " + nals(data));
                } else {
                    nDelta++;
                    if (nDelta <= 12) Log.i(TAG, ip + ": кадр " + data.length + " Б, NAL " + nals(data));
                }
            }
            long now = System.currentTimeMillis();
            if (disconnectedAt != 0 && now - disconnectedAt > 10_000) {
                close("телевізор не відповідає понад 10 с");
                return;
            }
            try {
                dummy.retain();
                VideoFrame f = new VideoFrame(dummy, 0, ptsUs * 1000);
                src.getCapturerObserver().onFrameCaptured(f);
                f.release();
            } catch (Throwable t) {
                Log.w(TAG, "кадр не прийнято: " + t);
            }
            if (now - statsAt > 2000) {
                statsAt = now;
                sample();
            }
        }

        void sample() {
            PeerConnection c = pc;
            if (c == null || closed) return;
            try {
                c.getStats(report -> {
                    long sent = 0, nack = 0, pli = 0, retx = 0, enc = 0, keyEnc = 0, frSent = 0, pkts = 0, huge = 0;
                    double rtt = 0, avail = 0;
                    for (RTCStats s : report.getStatsMap().values()) {
                        Map<String, Object> m = s.getMembers();
                        if ("outbound-rtp".equals(s.getType())) {
                            sent = num(m.get("bytesSent"));
                            nack = num(m.get("nackCount"));
                            pli = num(m.get("pliCount"));
                            retx = num(m.get("retransmittedPacketsSent"));
                            enc = num(m.get("framesEncoded"));
                            keyEnc = num(m.get("keyFramesEncoded"));
                            frSent = num(m.get("framesSent"));
                            pkts = num(m.get("packetsSent"));
                            huge = num(m.get("hugeFramesSent"));
                        } else if ("candidate-pair".equals(s.getType()) && Boolean.TRUE.equals(m.get("nominated"))) {
                            rtt = m.get("currentRoundTripTime") instanceof Number ? ((Number) m.get("currentRoundTripTime")).doubleValue() : rtt;
                            avail = m.get("availableOutgoingBitrate") instanceof Number ? ((Number) m.get("availableOutgoingBitrate")).doubleValue() : avail;
                        }
                    }
                    stats = "надіслано " + sent / 1024 + " КБ, NACK " + nack + ", PLI " + pli + ", повторів " + retx
                        + ", RTT " + (int) (rtt * 1000) + " мс, мережа ≈ " + (int) (avail / 1000) + " кбіт/с"
                        + " · кадри: ключових " + nKey + ", інших " + nDelta + ", до ключового пропущено " + nSkip
                        + ", черга скинута " + nOverflow + ", віддано " + nOut + ", порожніх " + nEmpty
                        + " · бібліотека: закодовано " + enc + " (ключових " + keyEnc + "), надіслано кадрів " + frSent + ", пакетів " + pkts + ", завеликих " + huge;
                    Log.d(TAG, ip + ": " + stats + " · ціль " + targetKbps);
                });
            } catch (Throwable ignored) { }
        }

        private static long num(Object o) {
            return o instanceof Number ? ((Number) o).longValue() : 0;
        }

        void close(String why) {
            if (closed) return;
            closed = true;
            peers.remove(this);
            Log.i(TAG, "закрито " + ip + ": " + why);
            try { if (pc != null) pc.close(); } catch (Throwable ignored) { }
            try { if (pc != null) pc.dispose(); } catch (Throwable ignored) { }
            try { if (track != null) track.dispose(); } catch (Throwable ignored) { }
            try { if (src != null) src.dispose(); } catch (Throwable ignored) { }
            try { dummy.release(); } catch (Throwable ignored) { }
            LiveStream.rtcClosed();
        }
    }

    /// Результат SDP-операції бібліотеки.
    private static final class Sdp implements SdpObserver {
        final CountDownLatch done = new CountDownLatch(1);
        volatile SessionDescription sdp;
        volatile String error;

        @Override public void onCreateSuccess(SessionDescription d) {
            sdp = d;
            done.countDown();
        }

        @Override public void onSetSuccess() { done.countDown(); }

        @Override public void onCreateFailure(String e) {
            error = e;
            done.countDown();
        }

        @Override public void onSetFailure(String e) {
            error = e;
            done.countDown();
        }

        boolean await() throws InterruptedException { return done.await(5, TimeUnit.SECONDS); }
    }

    // MARK: Наскрізний кодер

    /// Бібліотека питає «яку відео вмієте»: лише H.264 — із профілем, який справді в нашому потоці (з SPS), і запасним
    /// «constrained baseline». Профіль у SDP лише домовляє кодек: декодер телевізора читає справжній SPS із кадрів.
    private static final class Encoders implements VideoEncoderFactory {
        @Override public VideoCodecInfo[] getSupportedCodecs() {
            List<VideoCodecInfo> l = new ArrayList<>();
            String actual = LiveStream.profileLevelId();
            if (actual != null) l.add(h264(actual));
            if (!"42e01f".equals(actual)) l.add(h264("42e01f"));
            return l.toArray(new VideoCodecInfo[0]);
        }

        private static VideoCodecInfo h264(String profileLevelId) {
            Map<String, String> p = new HashMap<>();
            p.put("level-asymmetry-allowed", "1");
            p.put("packetization-mode", "1");
            p.put("profile-level-id", profileLevelId);
            return new VideoCodecInfo("H264", p, new ArrayList<>());
        }

        @Override public VideoEncoder createEncoder(VideoCodecInfo info) {
            return "H264".equalsIgnoreCase(info.name) ? new PassEncoder() : null;
        }
    }

    /// Декодерів не потрібно: телефон лише шле.
    private static final class NoDecoders implements VideoDecoderFactory {
        @Override public VideoDecoder createDecoder(VideoCodecInfo info) { return null; }

        @Override public VideoCodecInfo[] getSupportedCodecs() { return new VideoCodecInfo[0]; }
    }

    /// «Кодер», що кодує нічого: бібліотека дає йому порожній кадр-привід (розмір потоку, мітка часу), а він віддає
    /// їй готовий кадр H.264 від нашого кодера. Мітка кадру в результаті мусить збігатися з міткою кадру-приводу.
    private static final class PassEncoder implements VideoEncoder {
        private Callback callback;
        private Peer peer;
        private int width, height;

        @Override public VideoCodecStatus initEncode(Settings s, Callback c) {
            callback = c;
            // З'єднання, чия черга вже має кадри, а кодера ще нема (створення кодера бібліотекою — ліниве).
            for (Peer p : peers) {
                if (p.encoder == null && !p.closed) {
                    p.encoder = this;
                    peer = p;
                    break;
                }
            }
            if (peer == null) return VideoCodecStatus.ERROR;
            width = peer.width;
            height = peer.height;
            return VideoCodecStatus.OK;
        }

        @Override public VideoCodecStatus release() {
            if (peer != null) peer.encoder = null;
            peer = null;
            callback = null;
            return VideoCodecStatus.OK;
        }

        @Override public VideoCodecStatus encode(VideoFrame frame, EncodeInfo info) {
            Peer p = peer;
            Callback cb = callback;
            if (p == null || cb == null) return VideoCodecStatus.UNINITIALIZED;
            boolean wantKey = false;
            if (info != null && info.frameTypes != null) {
                for (EncodedImage.FrameType t : info.frameTypes) if (t == EncodedImage.FrameType.VideoFrameKey) wantKey = true;
            }
            Pending item;
            synchronized (p.queue) { item = p.queue.pollFirst(); }
            if (wantKey && (item == null || !item.key)) p.askKey(false);
            if (item == null) {
                p.nEmpty++;
                return VideoCodecStatus.OK;
            }
            p.nOut++;
            ByteBuffer b = ByteBuffer.allocateDirect(item.data.length);
            b.put(item.data);
            b.flip();
            EncodedImage image = EncodedImage.builder()
                .setBuffer(b, () -> { })
                .setEncodedWidth(width)
                .setEncodedHeight(height)
                .setCaptureTimeNs(frame.getTimestampNs())
                .setFrameType(item.key ? EncodedImage.FrameType.VideoFrameKey : EncodedImage.FrameType.VideoFrameDelta)
                .setRotation(0)
                .createEncodedImage();
            cb.onEncodedFrame(image, new CodecSpecificInfo());
            return VideoCodecStatus.OK;
        }

        @Override public VideoCodecStatus setRateAllocation(BitrateAllocation a, int framerate) {
            return setRates(new RateControlParameters(a, framerate));
        }

        @Override public VideoCodecStatus setRates(RateControlParameters r) {
            Peer p = peer;
            if (p != null && r != null && r.bitrate != null) {
                int kbps = r.bitrate.getSum() / 1000;
                if (kbps > 0) {
                    p.targetKbps = kbps;
                    LiveStream.rtcRate(RtcOut.targetKbps());
                }
            }
            return VideoCodecStatus.OK;
        }

        @Override public ScalingSettings getScalingSettings() { return ScalingSettings.OFF; }

        @Override public String getImplementationName() { return "slovo-passthrough"; }

        @Override public boolean isHardwareEncoder() { return true; }
    }
}
