// Запуск Python (офіційна збірка python.org для Android) окремою програмою — для yt-dlp.
//
// Android дозволяє виконувати лише файли з теки бібліотек пакета (W^X), а сам Python «Слово» завантажує
// з python.org у свою теку даних. Тому в пакеті — лише цей запускач (jniLibs/<abi>/libslovopy.so): він
// відкриває libpython3.X.so з теки даних (dlopen звідти дозволено — так вантажить і сам Python свої
// модулі) і передає йому аргументи: `libslovopy.so -I yt-dlp -j <адреса>`.
//   SLOVO_PYLIB — повний шлях до libpython3.X.so; PYTHONHOME — тека з lib/python3.X;
//   LD_LIBRARY_PATH — та сама тека lib (libssl_python.so тощо для модулів).
#include <dlfcn.h>
#include <stdio.h>
#include <stdlib.h>

typedef int (*BytesMain)(int, char **);

int main(int argc, char **argv) {
    const char *lib = getenv("SLOVO_PYLIB");
    if (!lib || !*lib) {
        fprintf(stderr, "slovo-python: SLOVO_PYLIB not set\n");
        return 120;
    }
    void *h = dlopen(lib, RTLD_NOW | RTLD_GLOBAL);
    if (!h) {
        fprintf(stderr, "slovo-python: dlopen: %s\n", dlerror());
        return 121;
    }
    BytesMain run = (BytesMain) dlsym(h, "Py_BytesMain");
    if (!run) {
        fprintf(stderr, "slovo-python: no Py_BytesMain\n");
        return 122;
    }
    return run(argc, argv);
}
