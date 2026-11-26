// Міст між «Словом» для Android і бібліотекою SRT (libsrt, Haivision, MPL 2.0).
//
// Лише те, що потрібно для живого потоку: слухати порт і приймати приймачі
// (OBS, vMix, Wirecast підключаються самі) або самим підключитися до приймача;
// слати пакети MPEG-TS по 1316 байт; віддавати лічильники якості зв'язку.
// Усі виклики — з потоків Java, не з головного.

#include <jni.h>
#include <arpa/inet.h>
#include <netdb.h>
#include <stdio.h>
#include <string.h>

#include "srt.h"

static int started = 0;

static void startup(void) {
    if (!started) {
        srt_startup();
        srt_setloglevel(3);   // лише помилки
        started = 1;
    }
}

static void options(SRTSOCKET s, int latencyMs) {
    int yes = 1, no = 0, live = SRTT_LIVE;
    srt_setsockflag(s, SRTO_TRANSTYPE, &live, sizeof live);
    srt_setsockflag(s, SRTO_LATENCY, &latencyMs, sizeof latencyMs);
    srt_setsockflag(s, SRTO_PEERLATENCY, &latencyMs, sizeof latencyMs);
    srt_setsockflag(s, SRTO_RCVLATENCY, &latencyMs, sizeof latencyMs);
    // Не чекати повільного приймача: інші не мають від нього гальмувати (запізнілі пакети SRT і так скидає).
    srt_setsockflag(s, SRTO_SNDSYN, &no, sizeof no);
    srt_setsockflag(s, SRTO_TLPKTDROP, &yes, sizeof yes);
    srt_setsockflag(s, SRTO_NAKREPORT, &yes, sizeof yes);
    int timeout = 3000;
    srt_setsockflag(s, SRTO_CONNTIMEO, &timeout, sizeof timeout);
}

JNIEXPORT jint JNICALL
Java_ua_church_slovo_android_Srt_nativeListen(JNIEnv *env, jclass type, jint port, jint latencyMs) {
    (void) env;
    (void) type;
    startup();
    SRTSOCKET s = srt_create_socket();
    if (s == SRT_INVALID_SOCK) return -1;
    options(s, latencyMs);
    int yes = 1;
    srt_setsockflag(s, SRTO_RCVSYN, &yes, sizeof yes);   // srt_accept чекає; зупиняє його srt_close
    struct sockaddr_in sa;
    memset(&sa, 0, sizeof sa);
    sa.sin_family = AF_INET;
    sa.sin_port = htons((uint16_t) port);
    sa.sin_addr.s_addr = INADDR_ANY;
    if (srt_bind(s, (struct sockaddr *) &sa, sizeof sa) == SRT_ERROR || srt_listen(s, 8) == SRT_ERROR) {
        srt_close(s);
        return -1;
    }
    return s;
}

/// Чекати наступного приймача. Повертає сокет або −1 (слухача закрито).
JNIEXPORT jint JNICALL
Java_ua_church_slovo_android_Srt_nativeAccept(JNIEnv *env, jclass type, jint listener) {
    (void) env;
    (void) type;
    struct sockaddr_storage peer;
    int length = sizeof peer;
    SRTSOCKET s = srt_accept(listener, (struct sockaddr *) &peer, &length);
    if (s == SRT_INVALID_SOCK) return -1;
    int no = 0;
    srt_setsockflag(s, SRTO_SNDSYN, &no, sizeof no);
    return s;
}

/// Самим підключитися до приймача, що слухає (режим «caller»). −1 — не вдалось.
JNIEXPORT jint JNICALL
Java_ua_church_slovo_android_Srt_nativeConnect(JNIEnv *env, jclass type, jstring host, jint port, jint latencyMs,
                                               jstring streamId) {
    (void) type;
    startup();
    const char *name = (*env)->GetStringUTFChars(env, host, NULL);
    struct addrinfo hints, *found = NULL;
    memset(&hints, 0, sizeof hints);
    hints.ai_family = AF_INET;
    hints.ai_socktype = SOCK_DGRAM;
    char service[8];
    snprintf(service, sizeof service, "%d", port);
    int rc = getaddrinfo(name, service, &hints, &found);
    (*env)->ReleaseStringUTFChars(env, host, name);
    if (rc != 0 || found == NULL) return -1;
    SRTSOCKET s = srt_create_socket();
    if (s == SRT_INVALID_SOCK) {
        freeaddrinfo(found);
        return -1;
    }
    options(s, latencyMs);
    int yes = 1;
    srt_setsockflag(s, SRTO_SNDSYN, &yes, sizeof yes);   // з'єднання встановлюється синхронно
    if (streamId != NULL) {
        const char *sid = (*env)->GetStringUTFChars(env, streamId, NULL);
        if (sid[0] != 0) srt_setsockflag(s, SRTO_STREAMID, sid, (int) strlen(sid));
        (*env)->ReleaseStringUTFChars(env, streamId, sid);
    }
    rc = srt_connect(s, found->ai_addr, (int) found->ai_addrlen);
    freeaddrinfo(found);
    if (rc == SRT_ERROR) {
        srt_close(s);
        return -1;
    }
    int no = 0;
    srt_setsockflag(s, SRTO_SNDSYN, &no, sizeof no);
    return s;
}

/// Надіслати один пакет (до 1316 байт). Повертає скільки надіслано, 0 — черга повна (пакет скинуто), −1 — зв'язок утрачено.
JNIEXPORT jint JNICALL
Java_ua_church_slovo_android_Srt_nativeSend(JNIEnv *env, jclass type, jint s, jbyteArray data, jint offset, jint length) {
    (void) type;
    jbyte *bytes = (*env)->GetPrimitiveArrayCritical(env, data, NULL);
    int rc = srt_sendmsg2(s, (const char *) bytes + offset, length, NULL);
    (*env)->ReleasePrimitiveArrayCritical(env, data, bytes, JNI_ABORT);
    if (rc != SRT_ERROR) return rc;
    return srt_getlasterror(NULL) == SRT_EASYNCSND ? 0 : -1;
}

/// Лічильники: затримка в обидва боки (мс), утрачено, повторено, скинуто запізнілих, швидкість (кбіт/с).
JNIEXPORT jlongArray JNICALL
Java_ua_church_slovo_android_Srt_nativeStats(JNIEnv *env, jclass type, jint s) {
    (void) type;
    SRT_TRACEBSTATS st;
    jlong values[5] = {0, 0, 0, 0, 0};
    if (srt_bstats(s, &st, 0) == 0) {
        values[0] = (jlong) st.msRTT;
        values[1] = st.pktSndLossTotal;
        values[2] = st.pktRetransTotal;
        values[3] = st.pktSndDropTotal;
        values[4] = (jlong) (st.mbpsSendRate * 1000.0);
    }
    jlongArray result = (*env)->NewLongArray(env, 5);
    (*env)->SetLongArrayRegion(env, result, 0, 5, values);
    return result;
}

JNIEXPORT jstring JNICALL
Java_ua_church_slovo_android_Srt_nativePeer(JNIEnv *env, jclass type, jint s) {
    (void) type;
    struct sockaddr_storage peer;
    int length = sizeof peer;
    char text[64] = "";
    if (srt_getpeername(s, (struct sockaddr *) &peer, &length) == 0 && peer.ss_family == AF_INET) {
        inet_ntop(AF_INET, &((struct sockaddr_in *) &peer)->sin_addr, text, sizeof text);
    }
    return (*env)->NewStringUTF(env, text);
}

JNIEXPORT void JNICALL
Java_ua_church_slovo_android_Srt_nativeClose(JNIEnv *env, jclass type, jint s) {
    (void) env;
    (void) type;
    srt_close(s);
}

JNIEXPORT jstring JNICALL
Java_ua_church_slovo_android_Srt_nativeVersion(JNIEnv *env, jclass type) {
    (void) type;
    char text[32];
    uint32_t v = srt_getversion();
    snprintf(text, sizeof text, "%u.%u.%u", (v >> 16) & 0xFF, (v >> 8) & 0xFF, v & 0xFF);
    return (*env)->NewStringUTF(env, text);
}
