package ua.church.slovo.android;

import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import java.util.zip.Deflater;

/// Розпізнавання мовлення: мікрофон → текст для субтитрів.
///
/// Три рушії, щоб працювало і з інтернетом, і без нього:
///  • «Система Android» — розпізнавач самого пристрою (Google): текст росте
///    слово за словом; без інтернету працює, якщо в системі завантажено мову;
///  • «Whisper через інтернет» — як у панелі розумного дому: фраза до паузи
///    йде в Groq (чи інший сумісний сервіс) і повертається текстом за
///    частки секунди; найточніший, потрібен ключ сервісу;
///  • «Vosk без інтернету» — відкритий рушій, що працює на самому пристрої;
///    модель мови (40–130 МБ) завантажується один раз.
///
/// Мова — українська, російська, англійська чи німецька — перемикається на
/// льоту: рушій перезапускається з новою мовою за мить.
///
/// Фільтри «це шум, а не мова» для Whisper перенесено з панелі розумного дому
/// (online_assistant/stt.py), де їх підібрано на двохстах живих записах.
final class Speech {

    static final String[] LANGS = {"uk", "ru", "en", "de"};
    static final String[] LANG_NAMES = {"УКР", "РУС", "ENG", "DEU"};
    private static final String[] TAGS = {"uk-UA", "ru-RU", "en-US", "de-DE"};

    static final int SYSTEM = 0, WHISPER = 1, VOSK = 2;

    interface Sink {
        /// Фраза ще звучить — текст може змінитись.
        void partial(String text);
        /// Фразу закінчено.
        void phrase(String text);
        /// Що діється: «слухаю», «немає мережі», причина зупинки.
        void state(String note, boolean failed);
        /// Рівень мікрофона, 0…1 — для індикатора.
        void level(float level);
    }

    interface Engine {
        void start(String lang);
        void stop();
    }

    private static final Handler main = new Handler(Looper.getMainLooper());

    private Speech() { }

    static Engine make(int kind, Context c, Sink sink) {
        return kind == WHISPER ? new Whisper(c, sink) : kind == VOSK ? new Vosk(c, sink) : new SystemEngine(c, sink);
    }

    private static String tag(String lang) {
        int i = Arrays.asList(LANGS).indexOf(lang);
        return TAGS[Math.max(0, i)];
    }

    // MARK: Розпізнавач системи

    static final class SystemEngine implements Engine, RecognitionListener {
        private final Context c;
        private final Sink sink;
        private SpeechRecognizer recognizer;
        private String lang = "uk";
        private boolean running;
        private int failures;
        /// Створити розпізнавач наново (після збою); `wasOffline` — яким його створено.
        private boolean fresh = true, wasOffline;
        /// Недоказана фраза: якщо служба оборве її помилкою, а не результатом, сказане не зникне й не «зависне» в залі.
        private String said = "";
        private final Runnable relisten = this::listen;

        SystemEngine(Context context, Sink s) {
            c = context;
            sink = s;
        }

        @Override
        public void start(String language) {
            lang = language;
            running = true;
            failures = 0;
            fresh = true;
            if (!SpeechRecognizer.isRecognitionAvailable(c)) {
                sink.state(W.t("На пристрої немає служби розпізнавання мовлення (Google). Виберіть інший рушій."), true);
                running = false;
                return;
            }
            listen();
        }

        private void listen() {
            if (!running) return;
            main.removeCallbacks(relisten);
            try {
                boolean offline = Prefs.b("speechOffline", false);
                // Той самий розпізнавач слухає фразу за фразою; новий — лише після збою (раніше кожна фраза
                // знищувала й створювала розпізнавач, і частина телефонів відповідала на це помилками «зайнятий»).
                if (recognizer == null || fresh || offline != wasOffline) {
                    if (recognizer != null) recognizer.destroy();
                    if (offline && Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(c)) {
                        recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(c);
                    } else {
                        recognizer = SpeechRecognizer.createSpeechRecognizer(c);
                    }
                    recognizer.setRecognitionListener(this);
                    wasOffline = offline;
                    fresh = false;
                }
                Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag(lang));
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, tag(lang));
                i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
                i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
                i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, c.getPackageName());
                i.putExtra("android.speech.extra.DICTATION_MODE", true);
                if (Build.VERSION.SDK_INT >= 23) i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, offline);
                said = "";
                recognizer.startListening(i);
                sink.state(W.t("Слухаю…"), false);
            } catch (Exception e) {
                fresh = true;
                sink.state(W.t("Розпізнавач не запустився: ") + e.getMessage(), true);
                failures++;
                main.postDelayed(relisten, Math.min(8000, 800L * failures));
            }
        }

        @Override
        public void stop() {
            running = false;
            main.removeCallbacks(relisten);
            try {
                if (recognizer != null) recognizer.destroy();
            } catch (Exception ignored) { }
            recognizer = null;
        }

        private static String best(Bundle results) {
            ArrayList<String> list = results == null ? null : results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            return list == null || list.isEmpty() || list.get(0) == null ? "" : list.get(0).trim();
        }

        @Override
        public void onPartialResults(Bundle results) {
            if (!running) return;
            String text = best(results);
            if (text.isEmpty()) return;
            said = text;
            sink.partial(text);
        }

        @Override
        public void onResults(Bundle results) {
            if (!running) return;
            String text = best(results);
            failures = 0;
            if (text.isEmpty()) text = said;
            said = "";
            if (!text.isEmpty()) sink.phrase(text); else sink.partial("");
            // Служба слухає одну фразу — одразу запускаємо наступну.
            main.post(relisten);
        }

        /// Служба оборвала фразу помилкою: сказане до того — уже фраза (а не текст, що висить у залі до наступної).
        private void keepSaid() {
            String text = said;
            said = "";
            if (!text.isEmpty()) sink.phrase(text); else sink.partial("");
        }

        @Override
        public void onError(int error) {
            if (!running) return;
            keepSaid();
            switch (error) {
                case SpeechRecognizer.ERROR_NO_MATCH:
                case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                    main.postDelayed(relisten, 120);   // тиша — слухаємо далі
                    return;
                case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                case SpeechRecognizer.ERROR_CLIENT:
                case 11:   // ERROR_SERVER_DISCONNECTED — служба перезапустилась
                    fresh = true;
                    main.postDelayed(relisten, 400);
                    return;
                case 10:   // ERROR_TOO_MANY_REQUESTS
                    fresh = true;
                    sink.state(W.t("Служба розпізнавання просить зачекати — продовжу за кілька секунд"), true);
                    main.postDelayed(relisten, 5000);
                    return;
                case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                    sink.state(W.t("Немає дозволу на мікрофон"), true);
                    running = false;
                    return;
                case SpeechRecognizer.ERROR_NETWORK:
                case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                case SpeechRecognizer.ERROR_SERVER:
                    sink.state(W.t("Немає зв'язку зі службою розпізнавання — пробую ще. Без інтернету: увімкніть «без мережі» або виберіть Vosk."), true);
                    break;
                case 12:   // ERROR_LANGUAGE_NOT_SUPPORTED
                case 13:   // ERROR_LANGUAGE_UNAVAILABLE
                    sink.state(W.t("Цієї мови в розпізнавача пристрою немає (без мережі її треба завантажити в налаштуваннях Google). Виберіть інший рушій."), true);
                    break;
                default:
                    sink.state(W.f("Розпізнавач повідомив про помилку %d — пробую ще", error), true);
                    break;
            }
            fresh = true;
            failures++;
            main.postDelayed(relisten, Math.min(8000, 800L * failures));
        }

        @Override
        public void onRmsChanged(float rms) { sink.level(Math.max(0f, Math.min(1f, (rms + 2f) / 12f))); }

        @Override
        public void onReadyForSpeech(Bundle params) { }

        @Override
        public void onBeginningOfSpeech() { }

        @Override
        public void onBufferReceived(byte[] buffer) { }

        @Override
        public void onEndOfSpeech() { }

        @Override
        public void onEvent(int type, Bundle params) { }
    }

    // MARK: Мікрофон для своїх рушіїв

    /// Запис з мікрофона кадрами по 20 мс, 16 кГц, моно — спільний для Whisper і Vosk.
    abstract static class Mic implements Engine {
        static final int RATE = 16000, FRAME = 320;
        final Context c;
        final Sink sink;
        volatile boolean running;
        volatile String lang = "uk";
        private Thread thread;

        Mic(Context context, Sink s) {
            c = context;
            sink = s;
        }

        /// Підготовка у фоні (завантажити модель). `false` — працювати не можна, причину вже сказано.
        boolean prepare() { return true; }

        abstract void frame(short[] samples, double db);

        void finished() { }

        @Override
        public void start(String language) {
            stop();
            lang = language;
            running = true;
            thread = new Thread(this::loop, "slovo-mic");
            thread.start();
        }

        @Override
        public void stop() {
            running = false;
            Thread t = thread;
            thread = null;
            if (t != null) {
                try { t.join(1500); } catch (InterruptedException ignored) { }
            }
        }

        private void loop() {
            if (!prepare()) {
                running = false;
                return;
            }
            AudioRecord record = null;
            try {
                int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                record = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(min, RATE));
                if (record.getState() != AudioRecord.STATE_INITIALIZED) throw new Exception(W.t("мікрофон зайнятий або недоступний"));
                record.startRecording();
                post(W.t("Слухаю…"), false);
                short[] buffer = new short[FRAME];
                int shown = 0;
                while (running && Thread.currentThread() == thread) {
                    int got = 0;
                    while (got < FRAME && running) {
                        int n = record.read(buffer, got, FRAME - got);
                        if (n <= 0) throw new Exception(W.t("мікрофон перестав віддавати звук"));
                        got += n;
                    }
                    double sum = 0;
                    for (short v : buffer) sum += (v / 32768.0) * (v / 32768.0);
                    double db = 10 * Math.log10(sum / FRAME + 1e-12);
                    frame(buffer.clone(), db);
                    if (++shown % 3 == 0) {
                        float level = (float) Math.max(0, Math.min(1, (db + 60) / 50));
                        main.post(() -> sink.level(level));
                    }
                }
            } catch (Exception e) {
                if (running) post(W.t("Мікрофон: ") + e.getMessage(), true);
            } finally {
                try {
                    if (record != null) {
                        record.stop();
                        record.release();
                    }
                } catch (Exception ignored) { }
                finished();
            }
        }

        void post(String note, boolean failed) { main.post(() -> sink.state(note, failed)); }
    }

    // MARK: Whisper через інтернет (Groq та сумісні)

    static final class Whisper extends Mic {
        /// Пауза, після якої фразу вважаємо закінченою, і найдовша фраза одним шматком.
        private static final int MAX_FRAMES = 14 * 50;
        // Ворота «є мова» — як у панелі розумного дому: найгучніший кадр має бути на 15 дБ над шумом запису
        // (10-й процентиль) і не тихішим за −60 дБ. Справжні фрази там — від 19,7 дБ, порожні — 8,9–14.
        private static final double MIN_RISE = 15.0, MIN_PEAK = -60.0;
        // У тиші й шумі Whisper «чує» фрази з субтитрів YouTube — такий текст вважаємо тишею.
        private static final Pattern HALLU = Pattern.compile("(?iu)^\\W*(дякую за перегляд|спасибо за просмотр|дякую за увагу|спасибо за внимание"
            + "|продолжение следует|далі буде|субтитр|редактор субтитр|подписывайтесь|підписуйтесь|ставьте лайк|до нових зустрічей"
            + "|до новых встреч|thank you for watching|thanks for watching|untertitel|vielen dank fürs zuschauen|bis zum nächsten mal)");
        private static final Pattern HALLU_WHOLE = Pattern.compile("(?iu)^\\W*(дякую|спасибо|спасибі|thank you|thanks|danke|м(-?м)+|мгм|хм+|угу|you)\\W*$");

        private final ExecutorService worker = Executors.newSingleThreadExecutor();
        private final ArrayList<short[]> frames = new ArrayList<>();
        private final ArrayList<Double> levels = new ArrayList<>();
        private final ArrayList<short[]> preroll = new ArrayList<>();
        private boolean speaking;
        private int quiet;
        private double floor = -50;

        Whisper(Context context, Sink s) { super(context, s); }

        @Override
        boolean prepare() {
            if (Prefs.s("whisperKey", "").trim().isEmpty()) {
                post(W.t("Для Whisper потрібен ключ сервісу (Groq — безкоштовний). Впишіть його в налаштуваннях розпізнавання."), true);
                return false;
            }
            frames.clear();
            levels.clear();
            preroll.clear();
            speaking = false;
            return true;
        }

        @Override
        void frame(short[] samples, double db) {
            // Рівень шуму: швидко вниз, повільно вгору — тиша між словами його й задає.
            floor = db < floor ? floor * 0.8 + db * 0.2 : floor * 0.995 + db * 0.005;
            boolean loud = db > floor + 9 && db > -55;
            if (!speaking) {
                preroll.add(samples);
                if (preroll.size() > 15) preroll.remove(0);   // 0,3 с до початку слова
                if (loud) {
                    speaking = true;
                    quiet = 0;
                    frames.addAll(preroll);
                    for (int i = 0; i < preroll.size(); i++) levels.add(floor);
                    preroll.clear();
                }
                return;
            }
            frames.add(samples);
            levels.add(db);
            quiet = loud ? 0 : quiet + 1;
            int pause = Math.max(10, Prefs.i("whisperPause", 600) / 20);
            // Довгу фразу без пауз ріжемо на першій короткій заминці після 8 с — щоб текст не чекав до кінця.
            boolean longPhrase = frames.size() > 8 * 50 && quiet >= 8;
            if (quiet >= pause || longPhrase || frames.size() >= MAX_FRAMES) flush();
        }

        @Override
        void finished() {
            if (speaking && frames.size() > 15) flush();
        }

        private void flush() {
            short[] pcm = new short[frames.size() * FRAME];
            for (int i = 0; i < frames.size(); i++) System.arraycopy(frames.get(i), 0, pcm, i * FRAME, FRAME);
            double[] db = new double[levels.size()];
            for (int i = 0; i < db.length; i++) db[i] = levels.get(i);
            frames.clear();
            levels.clear();
            speaking = false;
            quiet = 0;
            if (pcm.length < RATE / 3) return;
            double[] sorted = db.clone();
            Arrays.sort(sorted);
            double peak = sorted[sorted.length - 1], rise = peak - sorted[sorted.length / 10];
            if (rise < MIN_RISE || peak < MIN_PEAK) return;   // не мова — нічого не шлемо
            String language = lang;
            main.post(() -> sink.partial("…"));
            worker.execute(() -> {
                try {
                    String text = recognize(wav(pcm), "speech.wav", "audio/wav", language);
                    main.post(() -> {
                        if (text.isEmpty()) sink.partial(""); else sink.phrase(text);
                    });
                    post(W.t("Слухаю…"), false);
                } catch (Exception e) {
                    main.post(() -> sink.partial(""));
                    post(W.t("Whisper: ") + e.getMessage(), true);
                }
            });
        }

        static byte[] wav(short[] pcm) {
            int bytes = pcm.length * 2;
            ByteArrayOutputStream out = new ByteArrayOutputStream(bytes + 44);
            byte[] head = new byte[44];
            java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(head).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + bytes).put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII))
                .putInt(16).putShort((short) 1).putShort((short) 1).putInt(RATE).putInt(RATE * 2).putShort((short) 2).putShort((short) 16)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(bytes);
            out.write(head, 0, 44);
            byte[] body = new byte[bytes];
            java.nio.ByteBuffer.wrap(body).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm);
            out.write(body, 0, bytes);
            return out.toByteArray();
        }

        /// Надіслати звук сервісу й повернути текст; порожній рядок — «це не мова».
        static String recognize(byte[] audio, String fileName, String mime, String language) throws Exception {
            String url = Prefs.s("whisperUrl", "https://api.groq.com/openai/v1").trim().replaceAll("/+$", "") + "/audio/transcriptions";
            String boundary = "slovo" + System.nanoTime();
            ByteArrayOutputStream body = new ByteArrayOutputStream(audio.length + 1024);
            field(body, boundary, "model", Prefs.s("whisperModel", "whisper-large-v3"));
            field(body, boundary, "response_format", "verbose_json");
            field(body, boundary, "temperature", "0");
            boolean auto = language == null || language.isEmpty() || language.equals("auto");
            if (!auto) field(body, boundary, "language", language);
            body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + fileName
                + "\"\r\nContent-Type: " + mime + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            body.write(audio);
            body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(audio.length > 2_000_000 ? 180000 : 15000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Authorization", "Bearer " + Prefs.s("whisperKey", "").trim());
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            c.setFixedLengthStreamingMode(body.size());
            try (OutputStream out = c.getOutputStream()) { body.writeTo(out); }
            int code = c.getResponseCode();
            String answer;
            try (InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream()) {
                answer = in == null ? "" : new String(ModuleReaders.readAll(in), StandardCharsets.UTF_8);
            } finally {
                c.disconnect();
            }
            if (code == 401) throw new Exception(W.t("сервіс не прийняв ключ"));
            if (code == 429) throw new Exception(W.t("вичерпано ліміт сервісу — зачекайте"));
            if (code >= 400) throw new Exception(W.f("сервіс відповів %d", code));
            JSONObject o = new JSONObject(answer);
            String text = o.optString("text").trim();
            if (text.isEmpty()) return "";
            JSONArray segments = o.optJSONArray("segments");
            boolean allUnsure = segments != null && segments.length() > 0, allSilent = allUnsure;
            for (int i = 0; segments != null && i < segments.length(); i++) {
                JSONObject s = segments.getJSONObject(i);
                double logprob = s.optDouble("avg_logprob", 0), silence = s.optDouble("no_speech_prob", 0), ratio = s.optDouble("compression_ratio", 0);
                if (logprob >= -1.0) allUnsure = false;
                if (!(silence > 0.6 && (logprob < -1.0 || ratio > 2.4))) allSilent = false;
            }
            // Шум «упізнається» чужою мовою з низькою впевненістю (Groq оцінки «тиша» не дає — завжди 0).
            String heard = o.optString("language").toLowerCase(Locale.ROOT);
            boolean ours = heard.isEmpty() || heard.startsWith("uk") || heard.startsWith("ru") || heard.startsWith("en") || heard.startsWith("de")
                || heard.equals("german") || heard.equals("english") || heard.equals("russian");
            if (auto && !ours && allUnsure) return "";
            if (allSilent) return "";
            if (HALLU.matcher(text).find() || HALLU_WHOLE.matcher(text).matches() || repetitive(text) || !text.matches("(?su).*\\p{L}.*")) return "";
            return text;
        }

        private static void field(ByteArrayOutputStream body, String boundary, String name, String value) throws Exception {
            body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n")
                .getBytes(StandardCharsets.UTF_8));
        }

        /// Зациклений текст («4-4-4-4…») стискається понад 2,4 раза — те саме правило, яким Whisper відкидає його сам.
        static boolean repetitive(String text) {
            byte[] raw = text.getBytes(StandardCharsets.UTF_8);
            if (raw.length < 24) return false;
            Deflater z = new Deflater();
            z.setInput(raw);
            z.finish();
            byte[] out = new byte[raw.length + 64];
            int packed = z.deflate(out);
            z.end();
            return raw.length / (double) Math.max(1, packed) > 2.4;
        }
    }

    // MARK: Vosk без інтернету

    /// Відкритий рушій Vosk (Apache 2.0). Бібліотека кладеться в пакет сценарієм
    /// tools/fetch-libs.sh; звертаємося до неї через відображення, тож програма
    /// збирається й працює і без неї — тоді цей рушій чесно каже, що його немає.
    static final class Vosk extends Mic {
        private static final HashMap<String, Object> models = new HashMap<>();
        private Object recognizer;
        private Method accept, partial, result, close;
        private String lastPartial = "";

        Vosk(Context context, Sink s) { super(context, s); }

        static boolean available() {
            try {
                Class.forName("org.vosk.Model");
                return true;
            } catch (Throwable e) {
                return false;
            }
        }

        static File folder(String lang) { return new File(App.dir("speech"), lang); }

        /// Тека моделі мови (та, де лежать `am` і `conf`); `null` — не завантажено.
        static File model(String lang) {
            File root = folder(lang);
            if (new File(root, "am").isDirectory() || new File(root, "conf").isDirectory()) return root;
            File[] inside = root.listFiles();
            if (inside != null) {
                for (File f : inside) if (new File(f, "am").isDirectory() || new File(f, "conf").isDirectory()) return f;
            }
            return null;
        }

        /// Звідки взяти модель мови: офіційний сайт Vosk (малі моделі для телефонів).
        static String modelUrl(String lang) {
            switch (lang) {
                case "uk": return "https://alphacephei.com/vosk/models/vosk-model-small-uk-v3-small.zip";
                case "ru": return "https://alphacephei.com/vosk/models/vosk-model-small-ru-0.22.zip";
                case "de": return "https://alphacephei.com/vosk/models/vosk-model-small-de-0.15.zip";
                default: return "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip";
            }
        }

        static int modelSizeMb(String lang) {
            return lang.equals("uk") ? 133 : lang.equals("en") ? 40 : 45;
        }

        @Override
        boolean prepare() {
            if (!available()) {
                post(W.t("У цій збірці немає бібліотеки Vosk. Виберіть інший рушій."), true);
                return false;
            }
            File path = model(lang);
            if (path == null) {
                post(W.t("Модель цієї мови ще не завантажено — завантажте її в налаштуваннях розпізнавання."), true);
                return false;
            }
            try {
                Object model;
                synchronized (models) {
                    model = models.get(lang);
                    if (model == null) {
                        post(W.t("Завантажую модель мови в пам'ять…"), false);
                        model = Class.forName("org.vosk.Model").getConstructor(String.class).newInstance(path.getPath());
                        // Дві мови тримаємо напоготові, щоб перемикання було миттєвим; решту звільняємо.
                        if (models.size() >= 2) {
                            String oldest = models.keySet().iterator().next();
                            Object gone = models.remove(oldest);
                            try { gone.getClass().getMethod("close").invoke(gone); } catch (Throwable ignored) { }
                        }
                        models.put(lang, model);
                    }
                }
                Class<?> rc = Class.forName("org.vosk.Recognizer");
                recognizer = rc.getConstructor(Class.forName("org.vosk.Model"), float.class).newInstance(model, (float) RATE);
                accept = rc.getMethod("acceptWaveForm", short[].class, int.class);
                partial = rc.getMethod("getPartialResult");
                result = rc.getMethod("getResult");
                close = rc.getMethod("close");
                lastPartial = "";
                return true;
            } catch (Throwable e) {
                Throwable cause = e.getCause() == null ? e : e.getCause();
                post(W.t("Vosk не запустився: ") + cause, true);
                return false;
            }
        }

        @Override
        void frame(short[] samples, double db) {
            try {
                boolean done = (Boolean) accept.invoke(recognizer, samples, samples.length);
                if (done) {
                    String text = new JSONObject((String) result.invoke(recognizer)).optString("text").trim();
                    lastPartial = "";
                    if (!text.isEmpty()) main.post(() -> sink.phrase(sentence(text)));
                } else {
                    String text = new JSONObject((String) partial.invoke(recognizer)).optString("partial").trim();
                    if (!text.equals(lastPartial)) {
                        lastPartial = text;
                        if (!text.isEmpty()) main.post(() -> sink.partial(sentence(text)));
                    }
                }
            } catch (Throwable ignored) { }
        }

        @Override
        void finished() {
            try {
                if (recognizer != null) close.invoke(recognizer);
            } catch (Throwable ignored) { }
            recognizer = null;
        }

        /// Розпізнати звуковий файл цілком, без мережі. Кожна фраза (до паузи) — окремий рядок.
        static String transcribe(Context c, String uri, String lang, Sink progress) throws Exception {
            if (!available()) throw new Exception(W.t("у цій збірці немає бібліотеки Vosk"));
            File path = model(lang);
            if (path == null) throw new Exception(W.t("модель цієї мови ще не завантажено"));
            Object model;
            synchronized (models) {
                model = models.get(lang);
                if (model == null) {
                    model = Class.forName("org.vosk.Model").getConstructor(String.class).newInstance(path.getPath());
                    models.put(lang, model);
                }
            }
            Class<?> rc = Class.forName("org.vosk.Recognizer");
            Object recognizer = rc.getConstructor(Class.forName("org.vosk.Model"), float.class).newInstance(model, (float) RATE);
            Method accept = rc.getMethod("acceptWaveForm", short[].class, int.class);
            Method result = rc.getMethod("getResult"), last = rc.getMethod("getFinalResult"), close = rc.getMethod("close");
            StringBuilder out = new StringBuilder();
            try {
                AudioDecode.decode(c, uri, (samples, count, at, total) -> {
                    try {
                        if ((Boolean) accept.invoke(recognizer, samples, count)) {
                            String text = new JSONObject((String) result.invoke(recognizer)).optString("text").trim();
                            if (!text.isEmpty()) out.append(sentence(text)).append('\n');
                        }
                    } catch (Throwable ignored) { }
                    if (progress != null && total > 0) progress.level(Math.min(1f, at / (float) total));
                    return true;
                });
                String text = new JSONObject((String) last.invoke(recognizer)).optString("text").trim();
                if (!text.isEmpty()) out.append(sentence(text)).append('\n');
            } finally {
                try { close.invoke(recognizer); } catch (Throwable ignored) { }
            }
            return out.toString().trim();
        }

        /// Vosk віддає слова малими літерами без крапок — робимо з них речення.
        private static String sentence(String text) {
            return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
        }
    }
}
