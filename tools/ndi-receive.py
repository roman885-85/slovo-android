#!/usr/bin/python3
# -*- coding: utf-8 -*-
"""Стенд: прийняти кадр NDI з програми й зберегти його картинкою.

Приймає бібліотекою NDI цього комп'ютера (та сама, з якою працює «Слово» для
Mac). Адреса передавача задається прямо — так перевіряється й емулятор за
`adb forward tcp:5961 tcp:5961`, де пошук у мережі не діє.

    tools/ndi-receive.py кадр.png [адреса:порт] [шлях до libndi]
"""
import ctypes
import os
import sys
import time

plain = [x for i, x in enumerate(sys.argv[1:]) if not x.startswith("--") and sys.argv[i] not in ("--seconds", "--record")]
out = plain[0]
address = (plain[1] if len(plain) > 1 else "127.0.0.1:5961").encode()
# Бібліотека NDI цього комп'ютера (з NDI SDK чи NDI Tools); типово — Службові/ndi-mac/libndi6.dylib поруч зі сховищем.
lib_path = plain[2] if len(plain) > 2 else os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "Службові", "ndi-mac", "libndi6.dylib")
ndi = ctypes.CDLL(lib_path)


class Source(ctypes.Structure):
    _fields_ = [("p_ndi_name", ctypes.c_char_p), ("p_url_address", ctypes.c_char_p)]


class RecvCreate(ctypes.Structure):
    _fields_ = [("source", Source), ("color_format", ctypes.c_int), ("bandwidth", ctypes.c_int),
                ("allow_video_fields", ctypes.c_bool), ("p_ndi_recv_name", ctypes.c_char_p)]


class VideoFrame(ctypes.Structure):
    _fields_ = [("xres", ctypes.c_int), ("yres", ctypes.c_int), ("FourCC", ctypes.c_int),
                ("frame_rate_N", ctypes.c_int), ("frame_rate_D", ctypes.c_int), ("picture_aspect_ratio", ctypes.c_float),
                ("frame_format_type", ctypes.c_int), ("timecode", ctypes.c_int64), ("p_data", ctypes.POINTER(ctypes.c_uint8)),
                ("line_stride_in_bytes", ctypes.c_int), ("p_metadata", ctypes.c_char_p), ("timestamp", ctypes.c_int64)]


ndi.NDIlib_initialize.restype = ctypes.c_bool
ndi.NDIlib_version.restype = ctypes.c_char_p
ndi.NDIlib_recv_create_v3.restype = ctypes.c_void_p
ndi.NDIlib_recv_create_v3.argtypes = [ctypes.POINTER(RecvCreate)]
ndi.NDIlib_recv_capture_v2.restype = ctypes.c_int
class AudioFrame(ctypes.Structure):
    _fields_ = [("sample_rate", ctypes.c_int), ("no_channels", ctypes.c_int), ("no_samples", ctypes.c_int),
                ("timecode", ctypes.c_int64), ("p_data", ctypes.POINTER(ctypes.c_float)), ("channel_stride_in_bytes", ctypes.c_int),
                ("p_metadata", ctypes.c_char_p), ("timestamp", ctypes.c_int64)]


ndi.NDIlib_recv_capture_v2.argtypes = [ctypes.c_void_p, ctypes.POINTER(VideoFrame), ctypes.c_void_p, ctypes.c_void_p, ctypes.c_uint32]
ndi.NDIlib_recv_free_audio_v2.argtypes = [ctypes.c_void_p, ctypes.c_void_p]
ndi.NDIlib_recv_free_video_v2.argtypes = [ctypes.c_void_p, ctypes.POINTER(VideoFrame)]
ndi.NDIlib_recv_destroy.argtypes = [ctypes.c_void_p]

if not ndi.NDIlib_initialize():
    sys.exit("бібліотека NDI не запустилась")
print("приймач:", ndi.NDIlib_version().decode())
settings = RecvCreate(Source(b"ANDROID (Slovo)", address), 2, 100, True, b"slovo-stand")   # 2 — RGBX/RGBA
recv = ndi.NDIlib_recv_create_v3(ctypes.byref(settings))
if not recv:
    sys.exit("приймач не створився")
frame = VideoFrame()
deadline = time.time() + 15
got = 0
# --record N: приймати N секунд і зберегти кожен кадр (зменшеним) у теку «кадр.png» без розширення — для tools/fx-check.py.
if "--record" in sys.argv:
    seconds = float(sys.argv[sys.argv.index("--record") + 1])
    folder = out[:-4] if out.endswith(".png") else out
    os.makedirs(folder, exist_ok=True)
    from PIL import Image
    time.sleep(1.0)
    start, n = time.time(), 0
    while time.time() - start < seconds:
        kind = ndi.NDIlib_recv_capture_v2(recv, ctypes.byref(frame), None, None, 500)
        if kind != 1:
            continue
        data = ctypes.string_at(frame.p_data, frame.line_stride_in_bytes * frame.yres)
        fourcc = frame.FourCC.to_bytes(4, "little").decode(errors="replace")
        if fourcc == "UYVY":
            # Яскравість — кожен другий байт (Y), кольору для перевірки не треба.
            image = Image.frombuffer("L", (frame.xres, frame.yres), bytes(data[1::2]), "raw", "L", frame.line_stride_in_bytes // 2, 1)
        else:
            image = Image.frombuffer("RGBA", (frame.xres, frame.yres), data, "raw", "RGBA", frame.line_stride_in_bytes, 1).convert("RGB")
        image.resize((320, 180)).save(os.path.join(folder, "f%05d_%06d.png" % (n, int((time.time() - start) * 1000))))
        n += 1
        ndi.NDIlib_recv_free_video_v2(recv, ctypes.byref(frame))
    print("збережено %d кадрів у %s" % (n, folder))
    ndi.NDIlib_recv_destroy(recv)
    sys.exit(0)
# --seconds N: приймати N секунд і порахувати кадри (для заміру потоку), картинку не зберігати.
if "--seconds" in sys.argv:
    seconds = float(sys.argv[sys.argv.index("--seconds") + 1])
    time.sleep(1.5)   # дати з'єднанню встановитись
    start, count, size = time.time(), 0, ""
    audio = AudioFrame()
    sounds, samples, peak, fmt = 0, 0, 0.0, ""
    while time.time() - start < seconds:
        kind = ndi.NDIlib_recv_capture_v2(recv, ctypes.byref(frame), ctypes.byref(audio), None, 500)
        if kind == 1:
            count += 1
            size = "%dx%d" % (frame.xres, frame.yres)
            ndi.NDIlib_recv_free_video_v2(recv, ctypes.byref(frame))
        elif kind == 2:   # звук: float, канали окремо
            sounds += 1
            samples += audio.no_samples
            fmt = "%d Гц, %d кан." % (audio.sample_rate, audio.no_channels)
            for i in range(0, audio.no_samples, 7):
                peak = max(peak, abs(audio.p_data[i]))
            ndi.NDIlib_recv_free_audio_v2(recv, ctypes.byref(audio))
    elapsed = time.time() - start
    print("прийнято %d кадрів %s за %.1f с — %.1f к/с" % (count, size, elapsed, count / elapsed))
    if sounds:
        print("звук: %d шматків, %s, %.1f с звуку, пік %.3f (%.1f дБ)" % (sounds, fmt, samples / max(1, int(fmt.split()[0])),
              peak, 20 * __import__("math").log10(max(peak, 1e-9))))
    else:
        print("звуку не було")
    ndi.NDIlib_recv_destroy(recv)
    sys.exit(0)
while time.time() < deadline:
    kind = ndi.NDIlib_recv_capture_v2(recv, ctypes.byref(frame), None, None, 1000)
    if kind != 1:   # 1 — відеокадр
        continue
    got += 1
    if got < 2:     # перший кадр буває неповним — беремо другий
        ndi.NDIlib_recv_free_video_v2(recv, ctypes.byref(frame))
        continue
    size = frame.line_stride_in_bytes * frame.yres
    data = ctypes.string_at(frame.p_data, size)
    fourcc = frame.FourCC.to_bytes(4, "little").decode(errors="replace")
    print("кадр %dx%d, %s, %d/%d к/с, рядок %d байт" % (frame.xres, frame.yres, fourcc, frame.frame_rate_N, frame.frame_rate_D, frame.line_stride_in_bytes))
    from PIL import Image
    mode = "RGBA" if fourcc in ("RGBA", "RGBX") else "RGBA"
    image = Image.frombuffer(mode, (frame.xres, frame.yres), data, "raw", "RGBA", frame.line_stride_in_bytes, 1)
    alpha = image.getchannel("A").getextrema()
    print("прозорість у кадрі (мін, макс):", alpha)
    if fourcc == "RGBA":
        # Прозорий кадр кладемо на шахову підкладку, щоб було видно, що тла немає.
        board = Image.new("RGBA", image.size, (60, 60, 60, 255))
        for y in range(0, image.size[1], 40):
            for x in range((y // 40 % 2) * 40, image.size[0], 80):
                board.paste((95, 95, 95, 255), (x, y, x + 40, y + 40))
        image = Image.alpha_composite(board, image)
    image.convert("RGB").save(out)
    ndi.NDIlib_recv_free_video_v2(recv, ctypes.byref(frame))
    break
ndi.NDIlib_recv_destroy(recv)
print("збережено" if got >= 2 else "кадрів не було", out if got >= 2 else "")
sys.exit(0 if got >= 2 else 1)
