# Зміни · Changelog

## 1.0.13 — розмір кадру живого потоку сам знижується, коли Wi-Fi не тягне · the live stream lowers its frame size by itself when Wi-Fi cannot keep up

**Українська**

- **Живий потік на телевізор більше не вироджується в «слайди раз на кілька секунд».** Коли Wi-Fi до телевізора не пропускає
  навіть найменшу швидкість для вибраного розміру кадру (для 1080p це ≈ 1,9 Мбіт/с), потік тепер сам переходить на менший
  кадр: 1080p → 720p → 540p. Вибір власника «Якість трансляції» не змінюється; через ≈ 5 хв без скидань програма пробує
  більший розмір знову (при невдачі — вдвічі пізніше, до 30 хв). З'явились RTSP, SRT чи ефір — повертається вибраний розмір.
  Рядок про зміну розміру — у «Журналі приймачів» і в «Звіті про стан».

**English**

- **The live stream to the TV no longer degrades into "a slide every few seconds".** When the Wi-Fi to the TV cannot carry even
  the lowest rate for the chosen frame size (about 1.9 Mbit/s for 1080p), the stream now drops to a smaller frame by itself:
  1080p → 720p → 540p. The owner's "Stream quality" choice is untouched; after about 5 minutes without dropped frames the app
  tries the larger size again (twice as late after a failed try, up to 30 minutes). When RTSP, SRT or a broadcast needs the
  chosen size, it comes back. The size change is noted in the receivers' journal and in the status report.

## 1.0.12 — звук у живому потоці, налаштування якості, плавний потік на слабкому Wi-Fi · sound in the live stream, quality setting, smooth stream on weak Wi-Fi

**Українська**

- **Звук у живому потоці на телевізорі.** Усе, що грає «Слово» (відео, аудіо, YouTube), іде в тому ж потоці (AAC 128 кбіт/с)
  і лунає на телевізорі разом із картинкою; затримка 0,2–0,3 с. Потрібен дозвіл «Звук на телевізорах» (Android 10+) — один раз.
  Немає звуку чи дозволу — картинка йде без нього, як і раніше.
- **Якість трансляції** («Бездротові екрани»): «Найвища» 1080p до 8 Мбіт/с (типово), «Висока» 1080p до 5, «Звичайна» 720p
  до 2,5, «Економна» 540p до 1,2 Мбіт/с. Раніше було 720p.
- **Без «слайдів» на слабкому Wi-Fi.** Раніше кадри, що чекали понад 0,4 с, скидалися всі, а ключовий кадр 1080p пишеться
  довше — і на телевізорі картинка оновлювалась раз на кілька секунд. Тепер межа відставання йде за часом запису ключового
  кадру, замість скидання всього «Слово» перескакує на найновіший ключовий кадр у черзі, пропускну здатність міряє за
  періодами, коли черга не порожніла, швидкість не опускає нижче межі за розміром кадру, а починає з 2,5 Мбіт/с і підвищує
  (×1,4 раз на 4 с), доки мережа тягне. На каналі 3 Мбіт/с і цілі 8 Мбіт/с: 33 кадри/с із затримкою 0,6 с (було 5 кадрів/с
  і 3–10 с).
- **Власний приймач «Church Cast» зареєстровано** (A582223D, сторінка — https://baptist.com.ua/church-cast.html). «Слово»
  пробує його першим; телевізор ще не знає — одразу DashCast, як у 1.0.11. Цей телевізор поки відповідає «приймач не знайдено».
- Повторна відправка адреси сторінки телевізору, поки не відкрилась; ключ приймача — у налаштуваннях стенда.
- **Пробно: картинка на телевізор по WebRTC (UDP)** («Бездротові екрани» → «Картинка по WebRTC (UDP) — пробно», типово
  вимкнено). Телефон шле кадри H.264 із того ж кодера без перекодування (бібліотека libwebrtc, +16 МБ до програми), мережу
  міряє сам WebRTC, швидкість кодера йде за його оцінкою, а втрачений кадр лікується повтором чи новим ключовим кадром без
  зупинки всього потоку. Звук іде окремо, WebSocket-ом. Перевірка (телефоном був емулятор, телевізор — справжній Chromecast):
  із рухомою картинкою 30 кадрів/с, затримка ≈ 0,25 с, без утрат; нерухома картинка (слайд) на тому телевізорі поки не
  розкодовується — причину шукаємо, тому типово вимкнено. Не склалося за 7 с — телевізор сам переходить на WebSocket.

**English**

- **Sound in the live stream on the TV.** Everything Slovo plays (video, audio, YouTube) goes in the same stream (AAC 128 kbit/s)
  and sounds on the TV together with the picture; 0.2–0.3 s delay. Needs the "Sound on TVs" permission (Android 10+), once.
  No sound or permission — the picture goes without it, as before.
- **Stream quality** (Wireless screens): "Highest" 1080p up to 8 Mbit/s (default), "High" 1080p up to 5, "Normal" 720p up to
  2.5, "Economy" 540p up to 1.2 Mbit/s. It used to be 720p.
- **No "slides" on weak Wi-Fi.** Before, all frames waiting longer than 0.4 s were dropped, and a 1080p keyframe takes longer
  to send — so the TV picture updated once every few seconds. Now the lag limit follows the keyframe send time, instead of
  dropping everything Slovo jumps to the newest keyframe in the queue, measures capacity over periods when the queue did not
  empty, keeps the rate above a floor for the frame size, and starts at 2.5 Mbit/s and raises it (×1.4 every 4 s) while the
  network keeps up. On a 3 Mbit/s link with an 8 Mbit/s target: 33 fps at 0.6 s delay (was 5 fps and 3–10 s).
- **Own "Church Cast" receiver registered** (A582223D, page https://baptist.com.ua/church-cast.html). Slovo tries it first;
  if the TV does not know it yet — DashCast right away, as in 1.0.11. This TV still answers "receiver not found".
- The page address is re-sent to the TV until it opens.
- **Experimental: picture to the TV over WebRTC (UDP)** (Wireless screens → "Picture over WebRTC (UDP) — experimental", off by
  default). The phone sends the H.264 frames from the same encoder without re-encoding (libwebrtc, +16 MB to the app), WebRTC
  measures the network itself, the encoder rate follows its estimate, and a lost frame is healed by a retransmit or a new
  keyframe without stopping the whole stream. Sound goes separately, over WebSocket. Checked (the emulator was the phone, the
  TV a real Chromecast): with moving picture 30 fps, ≈ 0.25 s delay, no loss; a still picture (a slide) is not yet decoded on
  that TV — we are looking for the cause, so it is off by default. If it does not come together in 7 s, the TV switches to
  WebSocket by itself.

## 1.0.11 — живий потік на телевізорах (Chromecast, DLNA, AirPlay): 0,2 с замість 15 · live stream to TVs: 0.2 s instead of 15

**Українська**

- **Chromecast показує зал наживо — ≈0,2 с.** Стандартний приймач Chromecast грає лише HLS і тримає запас у секунди (на
  телевізорі виходило до 15 с). Тепер телевізор відкриває сторінку «Слова» через відкритий приймач DashCast і грає кадри
  H.264 одразу, як вони виходять із кодера (WebSocket → MSE через jMuxer; так виводять живе відео на Chromecast go2rtc і
  WebRTC для Home Assistant). На справжньому телевізорі з Chromecast: 0,21 с, 30 кадрів/с, плавно. Звуку в живому потоці
  немає — звук із колонок зали.
- **Слабкий Wi-Fi не накопичує затримку.** Кадри, що чекають понад 0,4 с, скидаються до наступного ключового кадру
  (картинка на мить застигає, а не відстає), швидкість кодера знижується до тієї, яку мережа справді пропускає, і плавно
  повертається, коли мережа відпускає. На каналі 300 кбіт/с затримка — 0,2–1 с (раніше 2–6 с).
- **Наздоганяє плавно:** запас понад 0,2 с — сторінка грає на 15 % швидше; стрибок до краю — лише коли відстала понад 1 с.
- **Запасний шлях — HLS.** DashCast не запустився, сторінка не відкрилась або картинки нема за 15 с — «Слово» саме показує
  звичайним потоком HLS (зі звуком). HLS теж став ближчим до ефіру: старт за 3 с від краю, приймач, що відстав, сам
  перемотується до краю. Вимикач: «Бездротові екрани» → «Живий потік на телевізори».
- **Живий потік і на телевізорах DLNA та AirPlay.** Той самий телевізор має Chromecast (Android TV / Google TV) — показ
  через нього, навіть якщо вибрано DLNA чи AirPlay; Samsung (Tizen) і LG (webOS) — жива сторінка у вбудованому браузері
  телевізора (пультовий протокол, як у Home Assistant; першого разу — «Дозволити» пультом); не вийшло — звичайний DLNA.
  Закрили браузер на телевізорі — «Слово» бачить це й не забирає екран назад. Адреса «Живий потік зали» — для будь-якого
  екрана з браузером.
- **Власний приймач «Church Cast»** (замість заставки DashCast): «Слово» пробує його першим, щойно його зареєструють у
  Google Cast; сторінка приймача — tools/church-cast/church-cast.html. Адресу сторінки телевізор отримує одразу, ще до
  запуску потоку, — заставка приймача видна якомога коротше.
- **Заставка «Church Cast»** з емблемою церкви: поки телевізор підключається, чекає на першу картинку чи перепідключається
  після обриву — замість чорного екрана; щойно піде картинка, плавно зникає. Написи — мовою програми.
- У рядку приймача видно затримку («затримка 0,2 с»; для HLS — «≥ N с», бо приймач ще тримає запас), так само у звіті про стан.
- Виправлено: перехід із DashCast на HLS зривався — закриття старого з'єднання DashCast програма вважала кінцем показу.
- Один телевізор у переліку кількома назвами (Chromecast і AirPlay чи DLNA): друге підключення вже не перебиває перше —
  «цей телевізор уже показує — через …».

**English**

- **Chromecast shows the hall live — ≈0.2 s.** The standard Chromecast receiver only plays HLS with seconds of buffer (up to
  15 s on a TV). Now the TV opens a Slovo page through the open DashCast receiver and plays H.264 frames as soon as they leave
  the encoder (WebSocket → MSE via jMuxer, the way go2rtc and WebRTC for Home Assistant cast live video). Measured on a real
  Chromecast TV: 0.21 s, 30 fps, smooth. The live stream has no sound — sound comes from the hall speakers.
- **Weak Wi-Fi does not build up delay.** Frames waiting longer than 0.4 s are dropped up to the next keyframe, the encoder
  rate drops to what the network actually carries and ramps back up when it recovers. On a 300 kbit/s link: 0.2–1 s (was 2–6 s).
- **Smooth catch-up:** more than 0.2 s buffered — the page plays 15 % faster; it jumps to the edge only beyond 1 s.
- **HLS fallback.** If DashCast does not start, the page does not open or shows no picture within 15 s, Slovo falls back to
  HLS (with sound). HLS also got closer to live: starts 3 s from the edge, a lagging receiver seeks back to the edge itself.
  Switch: “Wireless screens” → “Live stream to TVs”.
- **Live stream on DLNA and AirPlay TVs too.** If the same TV also has Chromecast (Android TV / Google TV), it is used even
  when DLNA or AirPlay is picked; Samsung (Tizen) and LG (webOS) open the live page in the TV’s built-in browser (remote-control
  protocol, as in Home Assistant; the first time, press “Allow” on the remote); otherwise regular DLNA. Closing the browser on
  the TV is detected and the screen is not taken back. A “Live hall stream” address works on any screen with a browser.
- **Own “Church Cast” receiver** (instead of the DashCast splash): Slovo tries it first as soon as it is registered in
  Google Cast; the receiver page is tools/church-cast/church-cast.html. The page address is sent right away, before the stream
  starts, so the receiver splash shows as briefly as possible.
- **“Church Cast” splash** with the church emblem while the TV connects, waits for the first picture or reconnects after a
  dropout — instead of a black screen; it fades out as soon as the picture arrives. Texts follow the app language.
- The receiver row and the status report show the delay (“delay 0.2 s”; for HLS “≥ N s”, since the receiver still buffers).
- Fixed: falling back from DashCast to HLS failed — the old DashCast connection closing was taken for the end of the show.
- One TV listed under several names (Chromecast and AirPlay or DLNA): a second connection no longer interrupts the first —
  “this TV is already showing — via …”.

## 1.0.10 — захист від слабкого Wi-Fi: швидкість потоку підлаштовується, Miracast — на видноті · weak-Wi-Fi protection

**Українська**

- **Потік на телевізор сам підлаштовується під мережу.** Починає з обережних 700 кбіт/с і плавно підвищує (×1,25 раз на 8 с),
  поки приймач не відстає; відстав від ефіру більш як на 9 с або мережа віддає шматки ледве — швидкість кодера знижується
  (до 250 кбіт/с) просто на льоту, без перезапуску показу. Раніше на слабкому Wi-Fi важкі шматки забивали канал, Chromecast
  відставав і вже не наздоганяв — «статичні кадри з паузами».
- **Приймач, що відстав, отримує лише свіже.** Замість 12 шматків (до 17 с накопиченого, які він не встигає качати) перелік
  скорочується до останніх ~6 с — кадри, які він не встиг, пропускаємо, але він наздоганяє ефір.
- **«Wi-Fi цього телефона»** на сторінці «Потік H.264» (сигнал у дБм, швидкість зв'язку, 2,4/5 ГГц) і підказка, коли сигнал
  слабкий; ті самі цифри — у «Звіті про стан».
- **Miracast — на самому верху «Бездротових екранів»** із поясненням: програма сама не бачить екрани Miracast (Android дозволяє
  шукати їх лише власному вікну), тому кнопка відкриває системне вікно «Трансляція / Smart View» — вибрана там пара дає живу
  плавну картинку напряму, без роутера.

**English**

- **The stream to the TV adapts to the network by itself.** It starts at a cautious 700 kbit/s and ramps up gently (×1.25 every
  8 s) while the receiver keeps up; if it falls more than 9 s behind the live edge, or the network barely delivers segments,
  the encoder rate drops on the fly (down to 250 kbit/s) without restarting the show. Before, on a weak Wi-Fi heavy segments
  clogged the link and the Chromecast fell behind for good — “still frames with pauses”.
- **A receiver that fell behind gets only fresh segments.** Instead of 12 segments (up to 17 s of backlog it cannot download)
  the playlist shrinks to the last ~6 s — frames it missed are skipped, but it catches up with the live edge.
- **“This phone's Wi-Fi”** on the “H.264 stream” page (signal in dBm, link speed, 2.4/5 GHz) and a hint when the signal is
  weak; the same numbers are in the status report.
- **Miracast is at the very top of “Wireless screens”** with an explanation: the app cannot see Miracast screens itself
  (Android lets only its own window search for them), so the button opens the system “Cast / Smart View” window — a pair chosen
  there gives a live smooth picture directly, without a router.

Перевірено на емуляторі: Shaka Player через канал 600 кбіт/с — без зупинок після старту (до змін зупинки були 60 % часу);
на справжньому телевізорі — не перевірено. · Checked on the emulator: Shaka Player over a 600 kbit/s link plays without stalls
after start (before the change it stalled 60 % of the time); not checked on a real TV.

## 1.0.9 — безперервний потік на телевізор: Wi-Fi не засинає, без «застарілих» слайдів, 30 кадрів · a continuous stream to the TV

**Українська**

- **Телевізор більше не показує «збережений» слайд із таймером і не висить по пів хвилини.** Якщо приймач (Chromecast,
  AirPlay) підключали після простою понад 30 с, йому віддавали стару нарізку потоку, а в переліку був «шматок» на десятки
  секунд (у ньому — частка секунди відео): плеєр чекав ці секунди. Тепер після простою нарізка починається з чистого,
  тривалість-ціль не стрибає.
- **Wi-Fi і процесор не засинають, поки хтось дивиться зал** (Chromecast, AirPlay, NDI, RTSP, сторінка зали): раніше
  Android присипляв радіо Wi-Fi, і відповіді телефона запізнювались на 0,2–2 с — «пара кадрів на секунду», відмови
  з'єднання. Замки діють лише поки є глядачі.
- **Потік H.264 — 30 кадрів на секунду й швидкість від розміру кадру** (типово 4000 кбіт/с для 1080p, 2500 для 720p;
  було 25 к/с і 1000 кбіт/с на будь-якому розмірі — на 1080p картинка розпливалась, текст двоївся, ролики 30 к/с
  підсмикувались). Слайди, як і раніше, майже нічого не важать; обране вручну не змінюється.
- **Chromecast і AirPlay підключаються з трьох спроб** (пауза 2 с) — телевізор на слабкому чи перевантаженому Wi-Fi не завжди
  відповідає з першого разу. Кожна спроба видна в «Журналі приймачів».
- **Зрозуміле повідомлення замість технічного тексту:** «телефон не дістає до <адреса>. Перевірте: обидва в одній мережі Wi-Fi,
  на роутері вимкнено «ізоляцію клієнтів», приймач не надто далеко від роутера».
- **Той самий телевізор не дублюється в переліку:** з'єднувалися записи за адресою й портом (id телевізора міняється після
  оновлення чи скидання), а запис без id з тією ж назвою й моделлю, що знайдений на новій адресі (роутер видав іншу, телевізор
  переїхав з Wi-Fi на кабель), — той самий пристрій: адреса оновлюється, старий рядок зникає.

Перевірено на емуляторі Android і імітаторі Chromecast; на справжньому телевізорі — перевіряється після встановлення.

**English**

- **The TV no longer shows a “saved” slide with a timer or hangs for half a minute.** When a receiver (Chromecast,
  AirPlay) was connected after more than 30 s of idleness, it was given the old segments, and the playlist had one “segment”
  of tens of seconds (with a fraction of a second of video): the player waited for those seconds. Now segmenting starts
  clean after idleness and the target duration does not jump.
- **Wi-Fi and CPU stay awake while someone watches the hall** (Chromecast, AirPlay, NDI, RTSP, the hall page): Android used to
  put the Wi-Fi radio to sleep, and the phone answered 0.2–2 s late — “a couple of frames a second”, refused connections.
  The locks are held only while there are viewers.
- **H.264 stream: 30 frames per second and a rate that depends on the frame size** (by default 4000 kbit/s for 1080p,
  2500 for 720p; it used to be 25 fps and 1000 kbit/s at any size — at 1080p the picture smeared, text doubled, 30 fps
  videos stuttered). Slides still cost almost nothing; anything chosen by hand is unchanged.
- **Chromecast and AirPlay connect in up to three attempts** (2 s apart) — a TV on a weak or busy Wi-Fi does not always answer
  the first time. Each attempt is visible in the receivers log.
- **A clear message instead of technical text:** “the phone cannot reach <address>. Check: both on the same Wi-Fi network,
  “client isolation” is off on the router, the receiver is not too far from the router”.
- **The same TV is no longer listed twice:** entries with the same address and port are merged (a TV’s id changes after an
  update or reset), and an entry without an id with the same name and model as one found at a new address (the router gave
  another one, the TV moved from Wi-Fi to a cable) is the same device: the address is updated, the old row disappears.

Tested on the Android emulator and a Chromecast imitator; to be verified on a real TV after installation.

## 1.0.8 — Chromecast: картинка не зникає · Chromecast: the picture no longer disappears

**Українська**

- **Chromecast («Потік зали») більше не лишає порожній екран:** перелік шматків відео зроблено за правилами HLS (ціль 2 с,
  у переліку ~17 с, старт із запасом 5 с, ключовий кадр щосекунди). Раніше на нерівному Wi-Fi приймач раз у раз вискакував
  за перелік — екран був порожнім, інколи на мить з'являлась частина картинки. Так само для Apple TV (AirPlay).
- Якщо Chromecast повідомляє про помилку показу, «Слово» саме завантажує потік знову; після обриву зв'язку —
  перепідключається. Якщо показ закрили на телевізорі (увімкнули інше), екран назад не забирається — «приймач закрив показ».
- Затримка на Chromecast тепер близько 5–7 с — це запас, щоб картинка не зникала. Для залу без затримки — кабель,
  Miracast або NDI.

Перевірено на емуляторі Android і імітаторі Chromecast (плеєр Shaka з нерівною мережею — 70 с без зупинок); на справжньому
Chromecast — перевіряється після встановлення.

**English**

- **Chromecast (“Hall stream”) no longer leaves a blank screen:** the video playlist now follows the HLS rules (2 s target,
  ~17 s of segments, 5 s start offset, a key frame every second). On a jittery Wi-Fi the receiver used to fall out of the
  playlist, showing nothing or a flash of picture. The same for Apple TV (AirPlay).
- On a playback error Slovo reloads the stream; after a dropped connection it reconnects. If the show was closed on the TV
  (something else was started), Slovo does not grab the screen back.
- Latency on Chromecast is now about 5–7 s — the price of a stable picture. For a hall without delay use a cable,
  Miracast or NDI.

Tested on the Android emulator and a Chromecast imitator (Shaka player over a jittery network: 70 s without stalls); to be
verified on a real Chromecast after installation.

## 1.0.7 — презентації: шрифти з файла, інтервали, фігури · Presentations: fonts from the file, spacing, shapes

**Українська**

- **Шрифти, вбудовані в презентацію** (DM Sans, Anton, League Spartan тощо), читаються з самого файла — як у PowerPoint:
  нічого встановлювати не треба. Вшиті в програму шрифти прибрано.
- **Інтервали й поля тексту як у PowerPoint:** одинарний рядок — 1,2 кегля × міжрядковий інтервал абзацу; поля — з файла.
  Великі заголовки більше не налазять на текст.
- **Кегль у пунктах висоти слайда:** на слайдах 11,25 дюйма текст був приблизно в півтора раза більшим.
- **Фігури з власним контуром** (трапеції, шеврони, стрілки) малюються як у PowerPoint; поворот групи застосовується до
  всіх фігур у групі (вертикальна лінія-хребет у схемах ієрархії стоїть вертикально).
- Так само, як «Слово» 1.4.9 для Mac і Windows.

Перевірено збіркою; на ефекти й графіку — на емуляторі Android 5.0 (API 21): графіка 10 з 10, ефекти 42 з 42. На телефоні
перевіряється після встановлення.

**English**

- **Fonts embedded in the presentation** (DM Sans, Anton, League Spartan and others) are read from the file itself, as in
  PowerPoint: nothing to install. Fonts bundled with the app have been removed.
- **Line height and text insets as in PowerPoint:** a single line = 1.2 × font size × the paragraph's line spacing; insets
  come from the file. Large headings no longer overlap the text below.
- **Font size in points of the slide height:** on 11.25-inch slides text had been about 1.5× too large.
- **Shapes with custom outlines** (trapezoids, chevrons, arrows) are drawn as in PowerPoint; group rotation applies to every
  shape in the group (the vertical spine of hierarchy diagrams is vertical again).
- Same as «Слово» 1.4.9 for macOS and Windows.

Build-checked; effects and graphics on an Android 5.0 (API 21) emulator: graphics 10/10, effects 42/42. To be verified on the
phone after installation.

## 1.0.6 — RTSP по UDP · RTSP over UDP

**Українська**

- **RTSP по UDP — типово дозволено:** VLC, OBS, vMix і ffmpeg самі вибирають UDP (найменша затримка) чи TCP. Якщо брандмауер
  комп'ютера не пускає UDP (буває у Windows), VLC за 10 с, а OBS і vMix трохи згодом самі переходять на TCP.
- У «Виводи» → «Потік H.264» — справжній перемикач **«RTSP по UDP — менша затримка»** (вимкнено — лише TCP); перемикання
  не перезапускає потік — ті, хто вже дивиться, не відключаються.

Перевірено збіркою; на телефоні — перевіряється після встановлення.

**English**

- **RTSP over UDP is now allowed by default:** VLC, OBS, vMix and ffmpeg choose UDP (lowest latency) or TCP themselves. If the
  computer’s firewall blocks UDP (happens on Windows), VLC switches to TCP after 10 s, OBS and vMix a little later.
- Outputs → H.264 stream has a real **“RTSP over UDP — lower latency”** switch (off — TCP only); switching does not restart
  the stream, so current viewers stay connected.

Build-checked; to be verified on the phone after installation.

## 1.0.5 — правила показу з презентації, «Вручну», плавні ефекти · Slide-show settings, “Manual”, smooth effects

**Українська**

- **Правила показу з презентації PowerPoint діють самі:** час показу слайдів (і з вимкненими «Ефектами»), «по колу» й
  показ у кіоску, схований слайд «Далі»/«Назад» минають; під назвою — «схований слайд», «по колу», «далі само через N с».
- **Перемикач «Вручну»** замість «Автоперехід»: слайди міняються лише клацанням, час слайдів і повтор по колу з файла не діють.
- **Ефекти плавні:** кроки анімації, переходи й morph малюються з готових шарів і картинок фігур, наступний крок і слайд
  готуються наперед, проміжні кадри не будять решту виводів — на прикладі «Bold Text…» кадр morph 4–11 мс замість 49–89.
  Ролик у слайді йде й під час кроку анімації. Однакові правила й швидкість — у «Слові» для Mac і Windows 1.4.8.
- **RTSP знову відкривається на телефонах, чий кодер дає параметри H.264 (SPS/PPS) лише всередині ключових кадрів**
  (так у телефона власника): раніше RTSP відповідав «503» і VLC писав «не вдалося під'єднатися». Сторінка зали, HLS і
  приймачі працювали й раніше.

Перевірено на емуляторі Android; на телефоні — ні.

**English**

- **PowerPoint slide-show settings apply by themselves:** slide timings (also with “Effects” off), loop and kiosk mode,
  hidden slides skipped by Next/Previous; the caption shows “hidden slide”, “looping”, “next in N s”.
- **“Manual” switch** replaces “Auto-advance”: slides change only on click.
- **Smooth effects:** animation steps, transitions and Morph are composited from pre-rendered layers and object pictures,
  the next step and slide are prepared ahead — a Morph frame of the “Bold Text…” sample takes 4–11 ms instead of 49–89.
  Same rules and speed as Slovo 1.4.8 for macOS and Windows.
- **RTSP opens again on phones whose encoder puts the H.264 parameters (SPS/PPS) only inside key frames** (as on the
  owner’s phone): RTSP used to answer “503” and VLC said it could not connect. The hall page, HLS and receivers worked before.

Tested on the Android emulator; not on a phone.

## 1.0.4 — YouTube через yt-dlp і текст без обрізань · YouTube via yt-dlp and text without clipping

**Українська**

- **Ролики YouTube — через yt-dlp:** ролик іде програвачем «Слова», як відео з файла — повна картинка в залі, на екрані
  по кабелю, у NDI, потоці H.264 і приймачах, без помилки «власник заборонив показ поза YouTube». Ролик, вибраний у
  «Далі», готується заздалегідь.
- **yt-dlp оновлюється сам** зі свого сховища (github.com/yt-dlp/yt-dlp): раз на добу через Wi-Fi програма звіряє свою копію з
  останнім випуском, новішу завантажує й перевіряє суму SHA-256. Python для нього — офіційна збірка python.org,
  завантажується один раз (≈ 25 МБ, через Wi-Fi). Рушій JavaScript QuickJS-ng — у пакеті.
- **Не вийшло через yt-dlp — сам вбудований програвач YouTube:** yt-dlp не встиг за 15 с, потік не відкрився за 20 с чи
  обірвався посеред ролика (тоді з того самого місця). Під назвою в «Медіа» видно, чим грає ролик і чому.
- «Налаштування» → **«YouTube»**: увімкнути/вимкнути yt-dlp, стан, «Оновлювати yt-dlp самостійно», «Перевірити й оновити зараз».
- yt-dlp працює на 64-бітних пристроях з Android 7 і новішим; на інших — як і раніше, вбудований програвач.
- **Текст у планшетній розкладці на телефоні:** значення рядка налаштувань переходить під назву, коли поруч не вміщається
  (раніше назва ставала стовпчиком по літері); стан виводів угорі скорочується, а не виштовхує «Виводи» й шестерню;
  «Сховати» — цілим словом; час у «Медіа» — одним рядком поруч із назвою.

Перевірено на емуляторі Android; на телефоні — ні.

**English**

- **YouTube videos via yt-dlp:** the video plays in Slovo’s own player like a video file — the full picture in the hall, on the
  cable screen, in NDI, the H.264 stream and receivers, without the “owner does not allow playback outside YouTube” error.
  A video picked into “Next” is prepared in advance.
- **yt-dlp updates itself** from its own repository (github.com/yt-dlp/yt-dlp): once a day over Wi-Fi the app compares its copy
  with the latest release, downloads a newer one and checks its SHA-256. Python for it is the official python.org build,
  downloaded once (≈ 25 MB, over Wi-Fi). The QuickJS-ng JavaScript engine is in the package.
- **If yt-dlp fails, the built-in YouTube player takes over by itself:** yt-dlp too slow (15 s), the stream did not open
  (20 s) or broke mid-video (then from the same moment). The Media tab shows what plays the video and why.
- Settings → **YouTube**: turn yt-dlp on/off, status, “Update yt-dlp automatically”, “Check and update now”.
- yt-dlp works on 64-bit devices with Android 7 or newer; on others the built-in player is used, as before.
- **Text in the tablet layout on phones:** a settings value moves under its title when they do not fit side by side; the
  output status at the top is shortened instead of pushing out “Outputs” and the gear; “Hide” fits; Media time on one line.

Tested on the Android emulator, not on a phone yet.

## 1.0.3 — «Виводи» видно, «Назад» і планшетна розкладка на телефоні · visible “Outputs”, Back, tablet layout on phones

**Українська**

- Угорі — кнопка **«Виводи»** з підписом (раніше — лише значок трансляції); на екранах «Виводи» й «Налаштування» — назва
  вгорі. У «Налаштуваннях» перший рядок — «Виводи» (куди йде показ: кабель, бездротові екрани, браузер, ефір, потік, NDI).
- «Знайдені приймачі» в налаштуваннях підписано як перехід («відкрити у «Виводах»») — екран більше не з'являється «сам».
- **«Назад»** з «Виводів» і «Налаштувань» повертає туди, звідки прийшли (у той самий розділ налаштувань, потім на вкладку),
  а не питає «Закрити «Слово»?».
- **«Розкладка екрана» → «Планшет»** діє на будь-якому екрані: розділи — стовпчиком ліворуч; на вузькому (телефон стоячи) зал
  і кнопки показу — над списком. Раніше на телефоні перемикач нічого не міняв. Підписи в стовпчику — цілим словом.

Перевірено на емуляторі Android; на телефоні — ні.

**English**

- A labelled **“Outputs”** button at the top (it used to be a bare cast icon); the Outputs and Settings screens show their
  name. “Outputs” is also the first row in Settings.
- “Found receivers” in Settings is labelled as a jump to Outputs, so that screen no longer appears “by itself”.
- **Back** from Outputs and Settings returns to where you came from instead of asking to close the app.
- **Screen layout → Tablet** now works on any screen: sections in a column on the left; on narrow screens (a phone held
  upright) the hall and show buttons sit above the list. Previously the switch did nothing on phones.

Tested on the Android emulator, not on a phone yet.

## 1.0.2 — ефекти, таблиці й діаграми в презентаціях · effects, tables and charts in presentations

**Українська**

- Презентації PowerPoint показуються з ефектами — як у «Слові» для Mac і Windows 1.4.6:
  - **переходи між слайдами** (плавна поява, виїзд, накриття, наближення, обертання, шторки, жалюзі, фігури, розчинення…);
  - **анімація об'єктів за кроками** — від дотику, клавіш гучності, клікера й пульта; під час анімації дотик доводить її до кінця;
  - **morph** — об'єкти перетікають між слайдами;
  - **вставлені звук і відео** грають самі, звук «на кілька слайдів» звучить далі;
  - перемикачі **«Ефекти»** й **«Автоперехід»** у панелі презентацій (вимкнено — нерухомі сторінки, як раніше).
- **Таблиці** (заливки, межі, об'єднані клітинки, стилі PowerPoint), **діаграми** з даних у файлі (стовпці, смуги, лінії,
  області, кругова, кільцева, точкова — з легендою, осями й підписами) і **SmartArt** тепер видно на слайді.
- **Планшет:** розкладка вибирається сама за пристроєм (перемикач «Розкладка екрана» в налаштуваннях), меню на планшеті
  відкрите за умовчанням.
- Екрани згортаються плавно; вибір карток у «Виводах» запам'ятовується; на телефоні «Виводи» й «Налаштування» — без блоку
  показу. NDI й кодер трансляції — рівна сітка кадрів, 30 к/с під час руху в залі.
- Сторінка зали, відкрита за числовою адресою: ролики YouTube грають у рамці з іменем хоста — без помилки 150.

Відомі обмеження: справжнього 3D немає (показується запасна картинка), зміни кольору в анімації й кліків по фігурах немає;
висота рядка таблиці — з файла; 3D-діаграми пласкі. Перевірено на емуляторі Android; на телефоні — ні.

**English**

- PowerPoint presentations now play with their effects, as in Slovo 1.4.6 for macOS and Windows: slide transitions,
  step-by-step object animations (tap, volume keys, clicker, remote), Morph, embedded audio and video; “Effects” and
  “Auto-advance” switches in the presentation panel.
- Tables (fills, borders, merged cells, PowerPoint styles), charts from the data saved in the file (columns, bars, lines,
  areas, pie, doughnut, scatter) and SmartArt are now drawn on the slide.
- Tablet layout is chosen automatically (“Screen layout” switch in Settings); screens collapse smoothly; output cards remember
  the selection; NDI and the stream encoder keep an even 30 fps frame grid while the hall moves; the hall page opened by a
  numeric address plays YouTube without error 150.
- Known limits: no real 3D (the fallback picture is shown), no colour animations or click triggers; table row heights come
  from the file; 3D charts are flat. Tested on the Android emulator, not on a phone yet.

## 1.0.1 — правки після першого випуску · fixes after the first release

**Українська**

- Прибрано кнопку «Чорний екран» (повторювала «Сховати»); клавіша B / «.» на клікері тепер ховає.
- У залі немає назви пісні й назви перекладу Біблії (лишається адреса вірша й підпис «Куплет 1»).
- Біблія: один пошук — за словами (поле з кнопкою «Знайти»); пошук за адресою/книгою прибрано.
- План: кнопку «Почати» прибрано — на вкладці «План» її дію виконує «Показати» (зупиняє «Сховати»). Ручний показ іншого під час Плану віддає керування: після кінця пісні стрілка вже не перескакує на вірші з Плану.
- Головний екран: плитки «Без тексту», «Стоп-кадр», «Авто», «У План», «Вигляд», «Ефекти», «Екрани» сховані за довгою вузькою кнопкою «Меню» (розсувається й задвигається назад — «Сховати меню»); шапка, рядок «Показати» й нижня смуга розділів нижчі — усе вміщається без зменшення масштабу до 70–80 %.
- Пусті екрани (Фото, Слайди): круглий значок більше не наїжджає на кнопки; на малому екрані вміст гортається.
- YouTube: ролики, яким програвач у залі відповідав помилкою 150 («власник заборонив показ поза YouTube», хоча вбудовувати їх можна, — Linkin Park, Rick Astley), тепер грають: сторінка програвача йде з https-адресою програми. Якщо власник справді заборонив, дотик до помилки відкриває ролик у самому YouTube.
- Написи на кнопках (екран «Модулі», довгі мови, великий шрифт телефона) стискаються, а не виходять за межі.
- Презентації PowerPoint: слайди з 3D-моделями, ефектами й іншим, що PowerPoint кладе в `mc:AlternateContent`, більше не виходять порожніми; ролик без афіші — темна плашка зі знаком «грати»; одна нечитабельна фігура не губить слайд.

Відомі обмеження: у презентаціях PowerPoint не малюються таблиці, діаграми й SmartArt; сама анімація й відео з презентації не відтворюються (слайд видно як на початку показу). У сторінці зали, відкритій в іншому браузері, ролики YouTube з обмеженням вбудовування можуть давати помилку 150. Перевірено на емуляторі Android; повний прогін перевірки виводів на цій збірці не завершено.

**English**

- Removed the “Black screen” button (it duplicated “Hide”); B / “.” on a presenter clicker now hides.
- The hall no longer shows the song title or the Bible translation name (only the verse address and the “Verse 1” label).
- Bible: one search — by words.
- Plan: no separate “Start” button — “Show” on the Plan tab starts it, “Hide” stops it. Showing something else by hand during a Plan hands control back, so the next press no longer jumps to the Plan's next verses after a song ends.
- Main screen: the tiles (No text, Freeze, Auto, To Plan, Look, Effects, Screens) are folded behind a long narrow “Menu” button that slides them out and back; header, “Show” row and the section bar are lower, so everything fits at 100 % interface scale.
- Empty screens (Photos, Slides) no longer overlap the button rows; button labels shrink instead of being cut off (Modules screen, long languages, large phone fonts).
- YouTube: videos that the in-hall player rejected with error 150 although embedding is allowed (e.g. major-label music) now play — the player page is loaded with the app's https origin. If an owner really forbids embedding, tapping the error opens the video in YouTube.
- PowerPoint: slides with 3D models, morph and other content that PowerPoint stores under `mc:AlternateContent` are no longer blank (the fallback picture is shown); a video without a poster is drawn as a dark plate with a play mark; one unreadable shape no longer drops the slide.
- Known limits: tables, charts and SmartArt are not drawn; animation and video inside a presentation do not play.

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
