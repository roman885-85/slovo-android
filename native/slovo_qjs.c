// Движок JavaScript для yt-dlp (розв'язання завдань YouTube) — QuickJS-ng, тільки те, що кличе yt-dlp:
//   qjs --help            → «QuickJS-ng version X» (yt-dlp так дізнається версію; код виходу 1, як у справжнього qjs)
//   qjs --script файл.js  → виконати файл як скрипт, друкуючи через console.log / print
// Збирається з quickjs-amalgam.c (QuickJS-ng, MIT) скриптом tools/fetch-ytdlp.sh у jniLibs/<abi>/libqjs.so:
// виконувати програми Android дозволяє лише з теки бібліотек пакета.
#include <stdio.h>
#include <string.h>
#include "quickjs.h"
#include "quickjs-libc.h"

int main(int argc, char **argv) {
    const char *file = NULL;
    for (int i = 1; i < argc; i++) {
        if (!strcmp(argv[i], "--help") || !strcmp(argv[i], "-h")) {
            printf("QuickJS-ng version %s\n", JS_GetVersion());
            return 1;
        }
        if (!strcmp(argv[i], "--script") && i + 1 < argc) file = argv[++i];
        else if (argv[i][0] != '-') file = argv[i];
    }
    if (!file) {
        fprintf(stderr, "usage: qjs --script file.js\n");
        return 2;
    }
    JSRuntime *rt = JS_NewRuntime();
    if (!rt) return 3;
    js_std_init_handlers(rt);
    JSContext *ctx = JS_NewContext(rt);
    if (!ctx) return 3;
    js_std_add_helpers(ctx, argc, argv);
    size_t len = 0;
    uint8_t *buf = js_load_file(ctx, &len, file);
    if (!buf) {
        fprintf(stderr, "qjs: cannot read %s\n", file);
        return 4;
    }
    JSValue v = JS_Eval(ctx, (const char *)buf, len, file, JS_EVAL_TYPE_GLOBAL);
    js_free(ctx, buf);
    int rc = 0;
    if (JS_IsException(v)) {
        js_std_dump_error(ctx);
        rc = 1;
    }
    JS_FreeValue(ctx, v);
    if (!rc && js_std_loop(ctx)) rc = 1;
    js_std_free_handlers(rt);
    JS_FreeContext(ctx);
    JS_FreeRuntime(rt);
    return rc;
}
