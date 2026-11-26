package ua.church.slovo.android;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;

/// Звуковий файл (mp3, m4a, wav, звук із відео) → рівний потік для розпізнавання:
/// 16 кГц, моно, 16 біт. Розкодовує сам Android (MediaCodec), тож читається
/// все, що вміє грати пристрій.
final class AudioDecode {

    interface Sink {
        /// Черговий шматок звуку. `false` — досить, зупинити розкодування.
        boolean pcm(short[] samples, int count, long positionMs, long durationMs);
    }

    private AudioDecode() { }

    static void decode(Context c, String uri, Sink sink) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            if (uri.startsWith("/")) extractor.setDataSource(uri);
            else extractor.setDataSource(c, Uri.parse(uri), null);
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    extractor.selectTrack(i);
                    format = f;
                    break;
                }
            }
            if (format == null) throw new Exception(W.t("у файлі немає звукової доріжки"));
            long duration = format.containsKey(MediaFormat.KEY_DURATION) ? format.getLong(MediaFormat.KEY_DURATION) / 1000 : 0;
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
            codec.configure(format, null, null, 0);
            codec.start();
            int rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE), channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false, outputDone = false;
            double position = 0;   // місце в початковому звуці, у відліках 16 кГц
            short[] out = new short[16000];
            while (!outputDone) {
                if (!inputDone) {
                    int in = codec.dequeueInputBuffer(10000);
                    if (in >= 0) {
                        ByteBuffer buffer = codec.getInputBuffer(in);
                        int size = buffer == null ? -1 : extractor.readSampleData(buffer, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(in, 0, size, extractor.getSampleTime(), 0);
                            extractor.advance();
                        }
                    }
                }
                int index = codec.dequeueOutputBuffer(info, 10000);
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat now = codec.getOutputFormat();
                    rate = now.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    channels = now.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                } else if (index >= 0) {
                    ByteBuffer buffer = codec.getOutputBuffer(index);
                    if (buffer != null && info.size > 0) {
                        buffer.position(info.offset);
                        buffer.limit(info.offset + info.size);
                        ShortBuffer pcm = buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
                        int frames = pcm.remaining() / Math.max(1, channels);
                        // До моно й до 16 кГц: беремо найближчий відлік — мовленню цього досить.
                        double step = rate / 16000.0;
                        int count = 0;
                        while (position < frames) {
                            int at = (int) position * channels;
                            int sum = 0;
                            for (int ch = 0; ch < channels; ch++) sum += pcm.get(at + ch);
                            out[count++] = (short) (sum / channels);
                            position += step;
                            if (count == out.length) {
                                if (!sink.pcm(out, count, info.presentationTimeUs / 1000, duration)) return;
                                count = 0;
                            }
                        }
                        position -= frames;
                        if (count > 0 && !sink.pcm(out, count, info.presentationTimeUs / 1000, duration)) return;
                    }
                    codec.releaseOutputBuffer(index, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true;
                }
            }
        } finally {
            try {
                if (codec != null) {
                    codec.stop();
                    codec.release();
                }
            } catch (Exception ignored) { }
            extractor.release();
        }
    }
}
