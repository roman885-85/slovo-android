package ua.church.slovo.android;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;

/// MPEG-TS для живого потоку (SRT і HTTP) — перенесено з «Слова» для Windows
/// (Core/Media/HlsTsSegmenter.cs), лише без нарізки на шматки HLS: тут потік суцільний.
///
/// Як і там: кожен ключовий кадр іде за таблицями PAT/PMT і з SPS/PPS, тож
/// приймач починає з будь-якого ключового кадру; PCR — на кожному кадрі;
/// перед кадром — роздільник AUD (його вимагають частина апаратних декодерів).
/// Відмінність для малої затримки: мітка показу випереджає PCR лише на 0,2 с
/// (у HLS було 0,7 с — там затримка однаково секунди).
///
/// Звук — як і там: AAC з заголовком ADTS, PID 0x101, тип 0x0F, PES з довжиною;
/// PCR лишається на відео.
final class TsMuxer {

    private static final int VIDEO_PID = 0x100, AUDIO_PID = 0x101, PMT_PID = 0x1000;
    /// Кадр іде на 0,2 с попереду PCR — запас декодерові на розгойдування мережі.
    private static final long PTS_OFFSET = 18_000;
    /// Таблиці — не рідше ніж раз на 0,5 с: приймач, що під'єднався, швидше знаходить потік.
    private static final long PSI_EVERY = 45_000;

    private int ccPat, ccPmt, ccVideo, ccAudio;
    /// Чи є в потоці звук (тоді в PMT — друга доріжка).
    private final boolean hasAudio;

    TsMuxer(boolean audio) { hasAudio = audio; }
    private byte[] sps, pps;
    private long lastPsi = Long.MIN_VALUE;

    /// Кадр H.264 (Annex B: 00 00 00 01 …), мітка — 90 кГц. Повертає пакети по 188 байт підряд.
    synchronized byte[] video(byte[] unit, long pts90k, boolean keyframe) {
        ArrayList<int[]> nals = nals(unit);
        boolean hasAud = false, hasSps = false;
        for (int[] n : nals) {
            int type = unit[n[0]] & 0x1F;
            if (type == 9 && n == nals.get(0)) hasAud = true;
            else if (type == 7) {
                hasSps = true;
                sps = java.util.Arrays.copyOfRange(unit, n[0], n[0] + n[1]);
            } else if (type == 8) {
                pps = java.util.Arrays.copyOfRange(unit, n[0], n[0] + n[1]);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(unit.length + unit.length / 180 * 4 + 1024);
        if (keyframe || pts90k - lastPsi >= PSI_EVERY || pts90k < lastPsi) {
            psi(out, 0, pat(), true);
            psi(out, PMT_PID, pmt(), false);
            lastPsi = pts90k;
        }
        // Одиниця доступу: AUD, потім (на ключовому, якщо їх немає) SPS/PPS, потім сам кадр.
        ByteArrayOutputStream au = new ByteArrayOutputStream(unit.length + 64);
        if (!hasAud) au.write(new byte[] {0, 0, 0, 1, 0x09, (byte) 0xF0}, 0, 6);
        if (keyframe && !hasSps && sps != null && pps != null) {
            au.write(new byte[] {0, 0, 0, 1}, 0, 4);
            au.write(sps, 0, sps.length);
            au.write(new byte[] {0, 0, 0, 1}, 0, 4);
            au.write(pps, 0, pps.length);
        }
        au.write(unit, 0, unit.length);
        byte[] pes = pes(0xE0, au.toByteArray(), pts90k + PTS_OFFSET, false);
        ccVideo = packets(out, VIDEO_PID, ccVideo, pes, pts90k, keyframe);
        return out.toByteArray();
    }

    /// Кадр AAC з заголовком ADTS, мітка — 90 кГц (той самий годинник, що й у відео).
    synchronized byte[] audio(byte[] adts, long pts90k) {
        if (!hasAudio) return new byte[0];
        ByteArrayOutputStream out = new ByteArrayOutputStream(adts.length + 400);
        byte[] pes = pes(0xC0, adts, pts90k + PTS_OFFSET, true);
        ccAudio = packets(out, AUDIO_PID, ccAudio, pes, -1, false);
        return out.toByteArray();
    }

    /// Заголовок ADTS (7 байт) перед кадром AAC-LC, 48 кГц, стерео — так AAC іде в MPEG-TS.
    static byte[] adts(byte[] aac) {
        int len = aac.length + 7;
        byte[] out = new byte[len];
        out[0] = (byte) 0xFF;
        out[1] = (byte) 0xF1;                       // MPEG-4, без CRC
        out[2] = (byte) ((1 << 6) | (3 << 2) | 0);   // AAC-LC, 48 кГц, канали (старший біт) 0
        out[3] = (byte) ((2 << 6) | (len >> 11));    // стерео
        out[4] = (byte) (len >> 3);
        out[5] = (byte) (((len & 7) << 5) | 0x1F);
        out[6] = (byte) 0xFC;
        System.arraycopy(aac, 0, out, 7, aac.length);
        return out;
    }

    /// Параметри потоку з виходу кодера (csd-0 / csd-1) — щоб вставляти їх перед ключовими кадрами.
    synchronized void parameters(byte[] spsNal, byte[] ppsNal) {
        sps = spsNal;
        pps = ppsNal;
    }

    // MARK: Розбір Annex B

    /// Межі NAL: {початок даних (після стартового коду), довжина}.
    static ArrayList<int[]> nals(byte[] data) {
        ArrayList<int[]> result = new ArrayList<>();
        int i = 0, start = -1;
        while (i + 3 <= data.length) {
            if (data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1) {
                if (start >= 0) result.add(new int[] {start, trimZeros(data, start, i) - start});
                start = i + 3;
                i += 3;
                continue;
            }
            i++;
        }
        if (start >= 0 && start < data.length) result.add(new int[] {start, data.length - start});
        return result;
    }

    /// Кінець NAL перед наступним стартовим кодом: зайві нулі (00 00 00 01) — не його.
    private static int trimZeros(byte[] data, int start, int end) {
        while (end > start && data[end - 1] == 0) end--;
        return end;
    }

    // MARK: PES і пакети

    private static byte[] pes(int streamId, byte[] payload, long pts, boolean bounded) {
        byte[] pes = new byte[14 + payload.length];
        pes[2] = 1;
        pes[3] = (byte) streamId;
        // Довжина 0 — для відео без меж (дозволено стандартом); звук — з довжиною.
        if (bounded) {
            int length = Math.min(65535, 8 + payload.length);
            pes[4] = (byte) (length >> 8);
            pes[5] = (byte) length;
        }
        pes[6] = (byte) (streamId == 0xE0 ? 0x84 : 0x80);   // '10', відео — вирівняне
        pes[7] = (byte) 0x80;   // лише PTS: B-кадрів немає, DTS = PTS
        pes[8] = 5;
        timestamp(pes, 9, 0x2, pts);
        System.arraycopy(payload, 0, pes, 14, payload.length);
        return pes;
    }

    private static void timestamp(byte[] to, int at, int prefix, long ts) {
        ts &= 0x1FFFFFFFFL;
        to[at] = (byte) ((prefix << 4) | (int) ((ts >> 29) & 0x0E) | 1);
        to[at + 1] = (byte) (ts >> 22);
        to[at + 2] = (byte) (((ts >> 14) & 0xFE) | 1);
        to[at + 3] = (byte) (ts >> 7);
        to[at + 4] = (byte) (((ts << 1) & 0xFE) | 1);
    }

    /// Пакети по 188 байт одного PES; `pcr` < 0 — без PCR. Повертає новий лічильник неперервності.
    private static int packets(ByteArrayOutputStream output, int pid, int cc, byte[] pes, long pcr, boolean randomAccess) {
        byte[] packet = new byte[188];
        int offset = 0;
        boolean first = true;
        while (offset < pes.length) {
            java.util.Arrays.fill(packet, (byte) 0xFF);
            int remaining = pes.length - offset;
            boolean withPcr = first && pcr >= 0;
            int flags = (first && randomAccess ? 0x40 : 0) | (withPcr ? 0x10 : 0);
            int adaptation = withPcr || flags != 0 ? 2 + (withPcr ? 6 : 0) : 0;
            int space = 184 - adaptation;
            if (remaining < space) {
                int stuffing = space - remaining;
                adaptation = adaptation == 0 ? stuffing : adaptation + stuffing;
                space = remaining;
            }
            packet[0] = 0x47;
            packet[1] = (byte) ((first ? 0x40 : 0) | ((pid >> 8) & 0x1F));
            packet[2] = (byte) pid;
            packet[3] = (byte) ((adaptation > 0 ? 0x30 : 0x10) | (cc & 0x0F));
            cc = (cc + 1) & 0x0F;
            int p = 4;
            if (adaptation > 0) {
                packet[p] = (byte) (adaptation - 1);
                if (adaptation > 1) {
                    packet[p + 1] = (byte) flags;
                    if (withPcr) {
                        long b = pcr & 0x1FFFFFFFFL;
                        packet[p + 2] = (byte) (b >> 25);
                        packet[p + 3] = (byte) (b >> 17);
                        packet[p + 4] = (byte) (b >> 9);
                        packet[p + 5] = (byte) (b >> 1);
                        packet[p + 6] = (byte) (((b & 1) << 7) | 0x7E);
                        packet[p + 7] = 0;
                    }
                }
                p += adaptation;
            }
            System.arraycopy(pes, offset, packet, p, space);
            offset += space;
            output.write(packet, 0, 188);
            first = false;
        }
        return cc;
    }

    private void psi(ByteArrayOutputStream output, int pid, byte[] section, boolean pat) {
        byte[] packet = new byte[188];
        java.util.Arrays.fill(packet, (byte) 0xFF);
        packet[0] = 0x47;
        packet[1] = (byte) (0x40 | ((pid >> 8) & 0x1F));
        packet[2] = (byte) pid;
        int cc = pat ? ccPat : ccPmt;
        packet[3] = (byte) (0x10 | (cc & 0x0F));
        if (pat) ccPat = (ccPat + 1) & 0x0F; else ccPmt = (ccPmt + 1) & 0x0F;
        packet[4] = 0;   // pointer_field
        System.arraycopy(section, 0, packet, 5, section.length);
        output.write(packet, 0, 188);
    }

    private static byte[] pat() {
        return section(0x00, new byte[] {0x00, 0x01, (byte) 0xC1, 0x00, 0x00, 0x00, 0x01,
            (byte) (0xE0 | (PMT_PID >> 8)), (byte) PMT_PID});
    }

    private byte[] pmt() {
        byte high = (byte) (0xE0 | (VIDEO_PID >> 8)), low = (byte) VIDEO_PID;
        byte audioHigh = (byte) (0xE0 | (AUDIO_PID >> 8)), audioLow = (byte) AUDIO_PID;
        byte[] video = {0x00, 0x01, (byte) 0xC1, 0x00, 0x00, high, low, (byte) 0xF0, 0x00, 0x1B, high, low, (byte) 0xF0, 0x00};
        if (!hasAudio) return section(0x02, video);
        byte[] both = java.util.Arrays.copyOf(video, video.length + 5);
        System.arraycopy(new byte[] {0x0F, audioHigh, audioLow, (byte) 0xF0, 0x00}, 0, both, video.length, 5);
        return section(0x02, both);
    }

    /// Таблиця: table_id, синтаксис і довжина, тіло, CRC32 (MPEG-2).
    private static byte[] section(int tableId, byte[] body) {
        int length = body.length + 4;
        byte[] section = new byte[3 + length];
        section[0] = (byte) tableId;
        section[1] = (byte) (0xB0 | (length >> 8));
        section[2] = (byte) length;
        System.arraycopy(body, 0, section, 3, body.length);
        int crc = crc32(section, 3 + body.length);
        section[section.length - 4] = (byte) (crc >> 24);
        section[section.length - 3] = (byte) (crc >> 16);
        section[section.length - 2] = (byte) (crc >> 8);
        section[section.length - 1] = (byte) crc;
        return section;
    }

    private static int crc32(byte[] data, int length) {
        int crc = 0xFFFFFFFF;
        for (int i = 0; i < length; i++) {
            crc ^= (data[i] & 0xFF) << 24;
            for (int k = 0; k < 8; k++) crc = (crc & 0x80000000) != 0 ? (crc << 1) ^ 0x04C11DB7 : crc << 1;
        }
        return crc;
    }
}
