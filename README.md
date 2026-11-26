# «Слово» для Android

[English](#english)

Програма для телефона й планшета, що показує в залі під час богослужіння Біблію, пісні, оголошення,
презентації, зображення, відео, ролики YouTube і субтитри з мовлення — на зовнішній екран, бездротовий
екран і по мережі. Молодша сестра [«Слова» для macOS і Windows](https://github.com/roman885-85/slovo):
той самий порядок роботи (передпоказ → зал), ті самі модулі перекладів і пісенників, той самий каталог
ресурсів на GitHub.

![Головний екран](docs/знімки/phone-bible.jpg)

**Завантажити:** [останній випуск](../../releases/latest) — файл `Slovo-Android-<версія>.apk` (відкрийте посилання
просто на телефоні). Далі програма оновлюється сама — з цього сховища.

**Що це, для чого й де пригодиться, усі функції** — [«Опис програми»](docs/Опис%20програми.md) (є й PDF).
**Як користуватись** — [docs/Як користуватись.md](docs/Як%20користуватись.md) (є й PDF).

| Коротко | |
| --- | --- |
| Android | 5.0 і новіші; телефон, планшет, телевізор чи приставка з Android |
| Мови інтерфейсу | українська, English, русский, Deutsch — за мовою пристрою або вручну |
| Що показує | Біблія, пісні, текст, зображення (слайд-шоу), відео й звук, YouTube, PDF і PowerPoint, субтитри з мовлення |
| Куди | HDMI / USB-C, бездротовий екран (Miracast), потік H.264 (RTSP, SRT, MPEG-TS по HTTP) для OBS / vMix / Wirecast / VLC, NDI®, сторінка зали для браузера, потік MJPEG, Chromecast, DLNA, AirPlay (старий протокол) — програма сама їх шукає (mDNS, SSDP), підключається й за адресою чи ім'ям; «Потік зали» (HLS / MPEG-TS зі звуком) |
| Керування | дотик, клавіші гучності, клікер, клавіатура, пульт у браузері; указка й наближення |
| Списки відтворення | План служіння з повтором, автопоказом і своїм ефектом; списки медіа й картинок; Історія |
| Розпізнавання мовлення | система Android, Whisper через інтернет, Vosk без інтернету; укр / рос / англ / нім, мова перемикається на льоту |
| Модулі | переклади, пісенники й фони з GitHub (з версіями й оновленням) і з файлів |

## Встановлення й оновлення

1. Завантажте `Slovo-Android-<версія>.apk` з [останнього випуску](../../releases/latest) і відкрийте його. Android
   попросить дозволити встановлення з браузера чи файлового менеджера.
2. Google Play Protect може попередити, що програми немає в Play Маркеті: «Докладніше» → «Установити без перевірки».
3. Оновлення: програма сама питає GitHub про нову версію (під час запуску, якщо минула година, і кожні 3 години) і
   показує смужку вгорі екрана. «Оновити зараз» — пакет завантажується з цього сховища, перевіряється (та сама програма,
   та сама версія, той самий підпис) і ставиться системним встановлювачем Android; налаштування й модулі лишаються.
   Вимкнути — «Налаштування» → «Про програму» (`Updates.java`).

Випуски підписано одним ключем: інший пакет поверх установленого Android не поставить.

## Збірка

Без Gradle і Android Studio — одним сценарієм, як пульт і планшет «Слова»:

```bash
tools/fetch-libs.sh                   # один раз: Vosk і JNA з Maven Central (можна пропустити — збереться й без них)
tools/fetch-srt.sh                    # один раз: libsrt з GitHub, збирається NDK (без неї в потоці H.264 немає SRT)
tools/fetch-ndi.sh --accept-license   # один раз, за бажанням: бібліотека NDI (спершу прочитайте її ліцензію)
./build.sh                            # → «Слово для Android.apk»
```

Потрібні Android SDK (build-tools, platform) і Java 17+. Під час збірки перевіряється, що всі рядки
інтерфейсу перекладено (`tools/check-words.py`) і що в коді немає викликів, яких бракує на Android 5.0
(`tools/check-api.py`). Ключ підпису створюється при першій збірці в `Службові/ключ.jks` — у сховище він
не йде, і губити його не можна: з іншим ключем оновлення не стане поверх установленої програми.

**Перед кожною збіркою для людей — перевірка всіх виводів** на емуляторі: `tools/check-outputs.py [тека]`.
Вона показує вірш із картинкою тла й міряє кожен вивід (картка «Зал», екран по кабелю, NDI, RTSP, MPEG-TS по HTTP
й UDP, HLS, MJPEG, кадр JPEG, сторінка зали), ефекти переходу й закриття — за записом виводу (`tools/fx-check.py`),
малу роздільність на весь екран, тло порожнього екрана, «Чорний екран», титри, відео, приймачі на імітаторах
(`tools/fake-receivers.py`), ефір RTMP і навантаження (вмикання й вимикання виводів колами); сторож головного
потоку рахує зависання. Підсумок — таблиця ✅/❌ у `звіт.md`. Для NDI на емуляторі:
`ABIS="arm64-v8a armeabi-v7a x86_64" tools/fetch-ndi.sh --accept-license` (у випуск — без x86_64).

## Будова

| Файл | Що в ньому |
| --- | --- |
| `Slide`, `Style`, `Render` | слайд, його вигляд і малювання в кадр будь-якого розміру |
| `Stage` | що зараз у залі: чорний екран, без тексту, стоп-кадр, указка, наближення, титри поверх |
| `Program` | єдиний кадр зали на відеокарті: невидимий екран → копії на екрани, у кодер H.264 і в NDI (UYVY) |
| `SoundTap` | звук програми для потоку й NDI (Android 10+, AudioPlaybackCapture) |
| `Names` | ім'я пристрою в мережі: NDI «SLOVO-ANDROID», відповідач mDNS `slovo-android.local` |
| `HallView`, `HallLayout`, `Displays`, `HallActivity` | вивід зали: ефекти переходу, шари відео й YouTube, зовнішні екрани |
| `Server`, `WebPages` | веб-сервер: сторінка зали, кадр, MJPEG, медіа, пульт |
| `Outputs` | Chromecast (CASTv2), DLNA, AirPlay, Miracast (MediaRouter): перелік, знайомі приймачі, кадри чи потік зали |
| `Discovery` | пошук приймачів: mDNS / DNS-SD, SSDP і опис UPnP, перевірка адреси (без Android — запускається й на комп'ютері) |
| `Hls` | потік зали шматками HLS для Chromecast і Apple TV |
| `Pages` | налаштування й виводи розділами з пошуком |
| `Rtmp` | ефір RTMP / RTMPS (YouTube, Facebook, свій сервер): рукостискання, AMF0, FLV H.264 + AAC |
| `WebAccess`, `Qr` | «Відкрити в браузері»: адреса й QR-код (свій кодер QR) |
| `LiveStream`, `RtspServer`, `TsMuxer`, `Srt`, `native/slovo_srt.c` | потік H.264 + AAC: апаратні кодери, RTSP/RTP, MPEG-TS, SRT |
| `Ndi`, `Frames`, `native/slovo_ndi.c` | вивід NDI: міст до libndi.so, кадри UYVY з відеокарти (асинхронно), звук, прозоре тло, режим Wi-Fi |
| `LicenseScreen`, `assets/license_*.txt` | ліцензійна угода першого запуску чотирма мовами |
| `Library`, `ModuleReaders`, `Modules`, `ModulesScreen` | переклади й пісенники: формати, каталог GitHub, оновлення |
| `BiblePanel` … `PlanPanel`, `CaptionsPanel` | розділи програми |
| `Speech`, `AudioDecode` | розпізнавання мовлення: три рушії, фільтри шуму, запис → текст |
| `Deck`, `Pptx` | презентації PDF і PowerPoint |
| `Ui`, `Form`, `Words` | елементи інтерфейсу й рядки чотирма мовами |
| `Probe`, `tools/` | стенд: команди без дотиків, знімки, імітатори приймачів |

## Що звідки

- **Зі «Слова»**: читання модулів «Цитати з Біблії», MyBible і пісенників (`ModuleReaders`, `Library` — з
  планшета «Слова»), розбір PowerPoint (перенесено з `PPTXDocument` / `PPTXRenderer`), правила посилань
  YouTube і сторінка-обгортка вбудованого програвача, каталог ресурсів, формат `.songbook`.
- **Зі «Слова» для Windows**: мультиплексор MPEG-TS (`Core/Media/HlsTsSegmenter.cs` → `TsMuxer.java`) і правила кодера
  для малої затримки (`App/Outputs/MfEncoders.cs`).
- **Відкрите (потік H.264)**: [libsrt](https://github.com/Haivision/srt) 1.5.7 (Haivision, MPL 2.0) — SRT; розмова RTSP
  і нарізка H.264 на RTP — за зразком [libstreaming](https://github.com/fyhertz/libstreaming) (Apache 2.0).
- **Відкрите**: [Vosk](https://alphacephei.com/vosk/) (Apache 2.0) і [JNA](https://github.com/java-native-access/jna)
  (Apache 2.0 / LGPL 2.1) — розпізнавання без інтернету; значки [Material Icons](https://fonts.google.com/icons)
  (Apache 2.0); переклад П. Куліша, І. Пулюя та І. Нечуя-Левицького (суспільне надбання).
- **Своє**: веб-сервер зали, клієнти Chromecast / DLNA / AirPlay за відкритими описами протоколів, малювання
  слайда, інтерфейс.

## NDI і його ліцензія

Бібліотеки NDI в цьому сховищі немає й не буде: це закрита бібліотека Vizrt NDI AB. `tools/fetch-ndi.sh`
бере її з сервера NDI — той, хто збирає, сам приймає [ліцензію NDI SDK](https://ndi.link/ndisdk_license).
У ній важливо: файли SDK далі не роздаються (лише бібліотека всередині програми — так вона й іде у випусках);
програма з NDI мусить поширюватись зі своєю ліцензійною угодою з умовами п. 3(d) (у нас — угода першого запуску).
П. 1(b)(iii) вимагає окремої комерційної угоди для «вбудованих пристроїв» — апаратних виробів зі вбудованою системою
(серед них названо й Android); «Слово» — звичайна програма, яку люди самі ставлять на свої телефони, а не такий
виріб. Заголовки NDI — під ліцензією MIT. NDI® — зареєстрована торгова марка Vizrt NDI AB.

## Чого немає

NDI HX (потрібен NDI Advanced SDK), AirPlay 2 з паруванням, таблиці й діаграми PowerPoint, звук у потоці
й NDI на Android 5–9. Затримку потоку на телевізорі DLNA задає телевізор — «кадрами» показ миттєвий. Перед кожним
випуском усі виводи перевіряються автоматично на емуляторі й імітаторах приймачів (`tools/check-outputs.py`).

## Ліцензія

**Код «Слова» для Android** — ліцензії немає: усі права захищено. Код відкритий для перегляду; використовувати,
копіювати чи поширювати його можна лише з дозволу автора. Саму програму можна вільно встановлювати й користуватися
нею — на умовах ліцензійної угоди, яку вона показує під час першого запуску (`app/src/main/assets/license_*.txt`).
Сторонні складники — під своїми ліцензіями (розділ «Що звідки»).

---

## English

**Slovo for Android** shows the Bible, songs, announcements, presentations (PDF, PowerPoint), images, video,
YouTube and live speech captions to a church hall — from a phone or tablet, no computer needed. It is the
younger sibling of [Slovo for macOS and Windows](https://github.com/roman885-85/slovo) and shares its
workflow (preview → hall), module formats and the GitHub resource catalog.

- Android 5.0+, phones, tablets and Android TV boxes; interface in Ukrainian, English, Russian and German.
- Outputs: HDMI / USB-C (offered as soon as a display is connected), wireless display, an H.264 stream with
  AAC sound (RTSP, SRT, MPEG-TS over HTTP) for OBS / vMix / Wirecast / VLC, NDI® with sound, a hall web page,
  MJPEG stream, Chromecast, DLNA, legacy AirPlay; pointer and zoom on every output. The hall is drawn once on
  the GPU and every output takes a copy of that frame. The device appears as `slovo-android` (NDI source
  “SLOVO-ANDROID (Slovo)”, `http://slovo-android.local:8090/`).
- Speech captions can lie over whatever is shown (verse, photo, video) or fill the screen.
- Service plan (playlist) with repeat, auto-advance and transition effects; browser remote; volume keys and
  presentation clickers.
- Speech captions in Ukrainian, Russian, English and German: Android system recognizer, Whisper over the
  internet, or Vosk fully offline; language switches on the fly.
- Bible translations, songbooks and backgrounds download and update from GitHub.
- “Who is connected”: tap the screens/receivers counter to see every screen, receiver, NDI, RTSP/SRT/HTTP/HLS viewer,
  hall page and remote, with addresses.

**Download:** the [latest release](../../releases/latest) — `Slovo-Android-<version>.apk`. After that the app updates
itself from this repository: it checks GitHub at start (if an hour has passed) and every 3 hours, shows a bar at the
top, and installs a new version only when you tap “Update now” (the package is checked — same app, same version,
same signature — and handed to the Android installer; settings and modules stay). Google Play Protect may suggest a
scan because the app is not on Google Play: “More details” → “Install without scanning”.

Full description (what it is for, where it helps, every feature) — [docs/Опис програми.md](docs/Опис%20програми.md)
(Ukrainian, also PDF); user guide — [docs/Як користуватись.md](docs/Як%20користуватись.md).

Build: `tools/fetch-libs.sh` (once, optional) and `./build.sh` — no Gradle. No Java third-party
dependencies except the optional Vosk/JNA pair.

**License:** the Slovo for Android code has no open-source license — all rights reserved; the code is published for
reading, and using, copying or redistributing it needs the author's permission. The app itself is free to install and
use under the license agreement it shows on first start. Third-party parts (NDI®, libsrt, Vosk, JNA, Material Icons)
keep their own licenses. NDI® is a registered trademark of Vizrt NDI AB.
