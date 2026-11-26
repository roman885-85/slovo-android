// Міст між «Словом» для Android і бібліотекою NDI (libndi.so з офіційного NDI SDK).
//
// Два передавачі (джерела) NDI:
//  0 — зал як є: кадр UYVY 4:2:2, уже перетворений відеокартою (Program.java), — асинхронно
//      (бібліотека стискає кадр у своєму потоці, а ми одразу беремося за наступний, як радить NDI);
//      або RGBX з пам'яті, коли відеокарта кадру не дає; і звук;
//  1 — «прозоре» джерело: лише текст слайдів і титри на прозорому тлі — лягають поверх
//      відео в OBS чи vMix. Окремим джерелом, щоб основне завжди було повним (з тлом і ефектами).
// Прозорі кадри (джерело 1 і основне «Без фону») — UYVA, теж з відеокарти й асинхронно; без
// відеокарти — RGBA з пам'яті.
// Самої бібліотеки NDI в сховищі немає: її ставить tools/fetch-ndi.sh з сервера NDI, і той, хто
// збирає, сам приймає ліцензію NDI SDK.
//
// NDI® — зареєстрована торгова марка Vizrt NDI AB. https://ndi.video/

#include <jni.h>
#include <pthread.h>
#include <stdbool.h>
#include <stdint.h>
#include <string.h>

#include "Processing.NDI.Lib.h"

#define SENDERS 2

static NDIlib_send_instance_t senders[SENDERS] = {NULL, NULL};
static bool started = false;
// Передавачем користуються кілька потоків (NDI, відеокарта, звук), а створює й руйнує — потік NDI.
// Замок не дає слати в передавач, який саме руйнується (перезапуск NDI при зміні роздільності чи режиму).
static pthread_mutex_t locks[SENDERS] = {PTHREAD_MUTEX_INITIALIZER, PTHREAD_MUTEX_INITIALIZER};
// Буфер, відданий бібліотеці асинхронно (кожному джерелу свій): його не можна чіпати до наступного кадру.
static jobject pending[SENDERS] = {NULL, NULL};
static void flush(JNIEnv *env, int index);

JNIEXPORT jboolean JNICALL
Java_ua_church_slovo_android_Ndi_nativeStart(JNIEnv *env, jclass type, jint index, jstring name) {
    (void) type;
    if (index < 0 || index >= SENDERS) return JNI_FALSE;
    if (!started) {
        if (!NDIlib_initialize()) return JNI_FALSE;   // процесор без потрібних команд
        started = true;
    }
    pthread_mutex_lock(&locks[index]);
    if (senders[index] != NULL) {
        flush(env, index);
        NDIlib_send_destroy(senders[index]);
        senders[index] = NULL;
    }
    const char *chars = (*env)->GetStringUTFChars(env, name, NULL);
    NDIlib_send_create_t settings;
    memset(&settings, 0, sizeof settings);
    settings.p_ndi_name = chars;
    settings.p_groups = NULL;
    // Темп задає Java (кадр — коли змінився зал або за таймером), тож бібліотеці чекати не треба.
    settings.clock_video = false;
    settings.clock_audio = false;
    senders[index] = NDIlib_send_create(&settings);
    (*env)->ReleaseStringUTFChars(env, name, chars);
    jboolean ok = senders[index] != NULL ? JNI_TRUE : JNI_FALSE;
    pthread_mutex_unlock(&locks[index]);
    return ok;
}

// Кадр RGBA з прямого буфера. `alpha` — слати прозорість (прозоре джерело):
// Android тримає кольори вже помноженими на прозорість, NDI чекає непомножених —
// ділимо назад на місці.
JNIEXPORT void JNICALL
Java_ua_church_slovo_android_Ndi_nativeSend(JNIEnv *env, jclass type, jint index, jobject buffer, jint width, jint height,
                                            jint stride, jint rateN, jint rateD, jboolean alpha) {
    (void) type;
    if (index < 0 || index >= SENDERS) return;
    uint8_t *data = (uint8_t *) (*env)->GetDirectBufferAddress(env, buffer);
    if (data == NULL) return;
    if (alpha) {
        for (int y = 0; y < height; y++) {
            uint8_t *p = data + (size_t) y * (size_t) stride;
            for (int x = 0; x < width; x++, p += 4) {
                unsigned a = p[3];
                if (a != 0 && a != 255) {
                    p[0] = (uint8_t) ((p[0] * 255u + a / 2) / a > 255u ? 255u : (p[0] * 255u + a / 2) / a);
                    p[1] = (uint8_t) ((p[1] * 255u + a / 2) / a > 255u ? 255u : (p[1] * 255u + a / 2) / a);
                    p[2] = (uint8_t) ((p[2] * 255u + a / 2) / a > 255u ? 255u : (p[2] * 255u + a / 2) / a);
                }
            }
        }
    }
    NDIlib_video_frame_v2_t frame;
    memset(&frame, 0, sizeof frame);
    frame.xres = width;
    frame.yres = height;
    frame.FourCC = alpha ? NDIlib_FourCC_type_RGBA : NDIlib_FourCC_type_RGBX;
    frame.frame_rate_N = rateN;
    frame.frame_rate_D = rateD;
    frame.picture_aspect_ratio = (float) width / (float) height;
    frame.frame_format_type = NDIlib_frame_format_type_progressive;
    frame.timecode = NDIlib_send_timecode_synthesize;
    frame.p_data = data;
    frame.line_stride_in_bytes = stride;
    pthread_mutex_lock(&locks[index]);
    if (senders[index] != NULL) {
        flush(env, index);   // асинхронний кадр (якщо був) — відпустити: синхронний його заступає
        NDIlib_send_send_video_v2(senders[index], &frame);   // повертається, коли кадр забрано
    }
    pthread_mutex_unlock(&locks[index]);
}

// Кадр UYVY 4:2:2 (рядок — width*2 байт) асинхронно, джерело 0. Java тримає два буфери по черзі:
// поки бібліотека стискає один, відеокарта пише в інший. Глобальне посилання тримає
// буфер живим, доки бібліотека його не відпустить (наступний виклик).
JNIEXPORT void JNICALL
Java_ua_church_slovo_android_Ndi_nativeSendUyvy(JNIEnv *env, jclass type, jobject buffer, jint width, jint height,
                                                jint rateN, jint rateD) {
    (void) type;
    uint8_t *data = (uint8_t *) (*env)->GetDirectBufferAddress(env, buffer);
    if (data == NULL) return;
    NDIlib_video_frame_v2_t frame;
    memset(&frame, 0, sizeof frame);
    frame.xres = width;
    frame.yres = height;
    frame.FourCC = NDIlib_FourCC_type_UYVY;
    frame.frame_rate_N = rateN;
    frame.frame_rate_D = rateD;
    frame.picture_aspect_ratio = (float) width / (float) height;
    frame.frame_format_type = NDIlib_frame_format_type_progressive;
    frame.timecode = NDIlib_send_timecode_synthesize;
    frame.p_data = data;
    frame.line_stride_in_bytes = width * 2;
    pthread_mutex_lock(&locks[0]);
    if (senders[0] != NULL) {
        jobject hold = (*env)->NewGlobalRef(env, buffer);
        NDIlib_send_send_video_async_v2(senders[0], &frame);   // попередній буфер бібліотека щойно відпустила
        if (pending[0] != NULL) (*env)->DeleteGlobalRef(env, pending[0]);
        pending[0] = hold;
    }
    pthread_mutex_unlock(&locks[0]);
}

// Кадр UYVA (UYVY 4:2:2, рядок — width*2 байт, і одразу за ним прозорість, рядок — width байт) асинхронно,
// джерело `index`. Як і UYVY — з відеокарти; Java тримає два буфери по черзі.
JNIEXPORT void JNICALL
Java_ua_church_slovo_android_Ndi_nativeSendUyva(JNIEnv *env, jclass type, jint index, jobject buffer, jint width, jint height,
                                                jint rateN, jint rateD) {
    (void) type;
    if (index < 0 || index >= SENDERS) return;
    uint8_t *data = (uint8_t *) (*env)->GetDirectBufferAddress(env, buffer);
    if (data == NULL) return;
    NDIlib_video_frame_v2_t frame;
    memset(&frame, 0, sizeof frame);
    frame.xres = width;
    frame.yres = height;
    frame.FourCC = NDIlib_FourCC_type_UYVA;
    frame.frame_rate_N = rateN;
    frame.frame_rate_D = rateD;
    frame.picture_aspect_ratio = (float) width / (float) height;
    frame.frame_format_type = NDIlib_frame_format_type_progressive;
    frame.timecode = NDIlib_send_timecode_synthesize;
    frame.p_data = data;
    frame.line_stride_in_bytes = width * 2;
    pthread_mutex_lock(&locks[index]);
    if (senders[index] != NULL) {
        jobject hold = (*env)->NewGlobalRef(env, buffer);
        NDIlib_send_send_video_async_v2(senders[index], &frame);
        if (pending[index] != NULL) (*env)->DeleteGlobalRef(env, pending[index]);
        pending[index] = hold;
    }
    pthread_mutex_unlock(&locks[index]);
}

// Дочекатися, поки бібліотека відпустить останній асинхронний кадр джерела (замок джерела вже взято).
static void flush(JNIEnv *env, int index) {
    if (senders[index] != NULL && pending[index] != NULL) NDIlib_send_send_video_async_v2(senders[index], NULL);
    if (pending[index] != NULL) {
        (*env)->DeleteGlobalRef(env, pending[index]);
        pending[index] = NULL;
    }
}

JNIEXPORT void JNICALL
Java_ua_church_slovo_android_Ndi_nativeFlush(JNIEnv *env, jclass type) {
    (void) type;
    pthread_mutex_lock(&locks[0]);
    flush(env, 0);
    pthread_mutex_unlock(&locks[0]);
}

// Звук (джерело 0): `samples` відліків на канал, 16 біт, канали переплетені (L R L R …).
JNIEXPORT void JNICALL
Java_ua_church_slovo_android_Ndi_nativeAudio(JNIEnv *env, jclass type, jobject buffer, jint sampleRate, jint channels,
                                            jint samples) {
    (void) type;
    if (samples <= 0) return;
    int16_t *data = (int16_t *) (*env)->GetDirectBufferAddress(env, buffer);
    if (data == NULL) return;
    NDIlib_audio_frame_interleaved_16s_t frame;
    memset(&frame, 0, sizeof frame);
    frame.sample_rate = sampleRate;
    frame.no_channels = channels;
    frame.no_samples = samples;
    frame.timecode = NDIlib_send_timecode_synthesize;
    frame.reference_level = 0;   // 0 дБ: звук програми й так нормований
    frame.p_data = data;
    pthread_mutex_lock(&locks[0]);
    if (senders[0] != NULL) NDIlib_util_send_send_audio_interleaved_16s(senders[0], &frame);
    pthread_mutex_unlock(&locks[0]);
}

JNIEXPORT jint JNICALL
Java_ua_church_slovo_android_Ndi_nativeConnections(JNIEnv *env, jclass type, jint index) {
    (void) env;
    (void) type;
    if (index < 0 || index >= SENDERS) return 0;
    pthread_mutex_lock(&locks[index]);
    NDIlib_send_instance_t sender = senders[index];
    int n = sender == NULL ? 0 : NDIlib_send_get_no_connections(sender, 0);
    pthread_mutex_unlock(&locks[index]);
    return n;
}

JNIEXPORT jstring JNICALL
Java_ua_church_slovo_android_Ndi_nativeVersion(JNIEnv *env, jclass type) {
    (void) type;
    const char *version = NDIlib_version();
    return (*env)->NewStringUTF(env, version == NULL ? "" : version);
}

JNIEXPORT void JNICALL
Java_ua_church_slovo_android_Ndi_nativeStop(JNIEnv *env, jclass type, jint index) {
    (void) type;
    if (index < 0 || index >= SENDERS) return;
    pthread_mutex_lock(&locks[index]);
    flush(env, index);
    if (senders[index] != NULL) {
        NDIlib_send_destroy(senders[index]);
        senders[index] = NULL;
    }
    pthread_mutex_unlock(&locks[index]);
}
