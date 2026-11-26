# Зміни · Changelog

## 1.0.0 — перший відкритий випуск · first public release

**Українська**

«Слово» для Android — показ Біблії, пісень, оголошень, презентацій, фото, відео, YouTube і субтитрів з мовлення в залі
з телефона чи планшета, без комп'ютера. Що це, для чого й де пригодиться — `docs/Опис програми.md`; як користуватись —
`docs/Як користуватись.md` (обидва є й у PDF).

Що є в цьому випуску:
- **Розділи**: Біблія (переклади з каталогу «Слова», кілька на одному слайді, пошук), пісні, текст, фото й слайд-шоу,
  відео й звук, YouTube, PDF і PowerPoint, титри з мовлення, план служіння й історія.
- **Виводи**: екран по кабелю (HDMI, USB-C), Miracast, Chromecast, телевізори DLNA, AirPlay без парування, NDI® з
  відеокарти зі звуком і прозорим джерелом «… Key», потік H.264 + AAC (RTSP, SRT, MPEG-TS по HTTP, HLS, UDP), ефір
  RTMP / RTMPS (YouTube, Facebook), сторінка зали в браузері, MJPEG і кадри JPEG. Один кадр зали на відеокарті — копія
  на кожен вивід: тло, ефекти переходу й закриття, відео, титри, указка й наближення скрізь однакові.
- **Без фону** — окремо для кожного виводу: справжня прозорість у NDI й на сторінці зали, рівний колір (Luma / Chroma
  Key) у потоці, кадрах і на екрані.
- **Хто підключений** — дотик до «Екранів · Приймачів» угорі: усі екрани, приймачі, глядачі NDI, потоку, сторінки
  й кадрів з адресами.
- **Титри**: система Android, Whisper через інтернет, Vosk без інтернету; українська, російська, англійська, німецька;
  поверх картинки чи на весь екран; «Стоп» вимикає лише мікрофон — текст прибирають «Сховати», «Очистити» чи таймер.
- **Оновлення з GitHub**: програма сама питає про нову версію (під час запуску й кожні 3 години), показує смужку вгорі
  й ставить нову версію лише на «Оновити зараз» — пакет перевіряється (та сама програма, версія, підпис) і йде
  системному встановлювачу Android; налаштування й модулі лишаються. Вимикається в «Про програму».
- Інтерфейс: українська, English, русский, Deutsch.

Виправлено перед випуском (за перевіркою на телефоні й телевізорі):
- Титри показували старий текст заготовки замість сказаного: режим «За заготовкою» запам'ятовувався між запусками.
  Тепер програма щоразу починає з «Наживо», режим заготовки видно написом і рядком «Чую: …».
- «Стоп» у титрах ховав текст із зали — тепер лише вимикає мікрофон.
- NDI «Slovo Key» пропускав кадри й не показував відео: шар без фону тепер малює відеокарта й перетворює в UYVA, відео
  — з кадру зали (на емуляторі частота «Key» на відео вдвічі вища: 4,0 і 3,8 к/с проти 2,3 і 1,7).
- Дотик до «Приймачів: N» відкривав налаштування — тепер перелік підключених.
- DLNA: потік позначено як живе джерело (DLNA SP, realTimeInfo), ключові кадри частіше, «залп» на початку; для кожного
  телевізора — свій вибір «потоком» чи «кадрами» (кадрами — миттєво). Затримку потоку все одно задає телевізор.

Відомі обмеження: немає NDI HX і AirPlay 2 з паруванням; звук у NDI й потоці — з Android 10; таблиці й діаграми
PowerPoint не малюються. Перевірено автоматично на емуляторі й імітаторах приймачів; у справжньому OBS / vMix і на
різних телевізорах — у міру користування.

**English**

Slovo for Android shows the Bible, songs, announcements, presentations, photos, video, YouTube and live speech captions
to a hall from a phone or tablet — no computer needed.

- Outputs: cable (HDMI / USB-C), Miracast, Chromecast, DLNA TVs, legacy AirPlay, NDI® from the GPU with sound and a
  transparent “… Key” source, H.264 + AAC stream (RTSP, SRT, MPEG-TS over HTTP, HLS, UDP), RTMP / RTMPS broadcast,
  hall web page, MJPEG and JPEG frames. “No background” per output; “Who is connected” list.
- Speech captions (Android recognizer, Whisper online, Vosk offline) in Ukrainian, Russian, English and German.
- Self-update from this repository: checks at start and every 3 hours, installs only on “Update now” via the Android
  installer after verifying package name, version and signature.
- Fixed before release: captions showing stale script text (script mode no longer persists), “Stop” hiding captions,
  NDI Key dropping frames and missing video (now GPU-drawn UYVA), receivers counter opening settings instead of the
  list, DLNA latency measures (live flags, faster key frames, per-TV frames mode).
