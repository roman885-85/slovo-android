#!/usr/bin/python3
# -*- coding: utf-8 -*-
"""Стенд: імітатори приймачів Chromecast, DLNA й AirPlay на цьому комп'ютері.

Справжнього Chromecast, телевізора чи Apple TV під рукою може не бути, а
помилку в розмові з приймачем (кадрування, порядок запитів, адреси) видно й
на імітаторі: він приймає ті самі запити, що й пристрій, відповідає так само
і записує, що йому сказали. Адресу кадру чи відео імітатор справді забирає —
через `adb forward tcp:8090 tcp:8090`, тож перевіряється і наш веб-сервер.

    tools/fake-receivers.py [тека для журналу]

Порти: Chromecast 8009 (TLS, самопідписаний сертифікат), AirPlay 7000,
DLNA 8200 (опис: http://<цей комп'ютер>:8200/description.xml) і відповідач
SSDP на 1900 (UDP) — програма знаходить «телевізор» сама, коли її просять
підключитись за адресою 10.0.2.2. З емулятора Android цей комп'ютер — 10.0.2.2.

Потік зали (HLS для Chromecast і AirPlay, MPEG-TS для DLNA) імітатор теж
забирає: перелік шматків і останній шматок, а MPEG-TS — перші 2 МБ, і
показує, що в ньому, через ffprobe (доріжки, тривалість).

Це перевірка протоколу, а не заміна перевірки на залізі.
"""
import http.server
import json
import os
import re
import socket
import ssl
import struct
import subprocess
import sys
import threading
import time
import urllib.request

OUT = sys.argv[1] if len(sys.argv) > 1 else "/tmp/slovo-fake"
os.makedirs(OUT, exist_ok=True)
LOG = open(os.path.join(OUT, "log.txt"), "a", buffering=1)
lock = threading.Lock()


def say(kind, text):
    with lock:
        line = "%s %-10s %s" % (time.strftime("%H:%M:%S"), kind, text)
        print(line, flush=True)
        LOG.write(line + "\n")


def probe_ts(path, kind):
    try:
        r = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "stream=codec_name,width,height,sample_rate,channels:format=duration",
                            "-of", "compact", path], capture_output=True, text=True, timeout=20)
        say(kind, "  ffprobe: " + " ; ".join(l for l in r.stdout.splitlines() if l) + (" ПОМИЛКА " + r.stderr.strip()[:200] if r.stderr.strip() else ""))
    except Exception as e:
        say(kind, "  ffprobe не вдався: %s" % e)


def fetch(url, kind):
    """Забрати те, що нам веліли показати, — як зробив би приймач. Адресу емулятора міняємо на проброшений порт."""
    local = re.sub(r"//10\.0\.2\.\d+:", "//127.0.0.1:", url)
    if ".m3u8" in local:
        try:
            with urllib.request.urlopen(local, timeout=12) as r:
                text = r.read().decode(errors="replace")
                say(kind, "  HLS: перелік %s, CORS %s:\n%s" % (r.headers.get("Content-Type"), r.headers.get("Access-Control-Allow-Origin"), text.strip()))
            segs = [l for l in text.splitlines() if l and not l.startswith("#")]
            base = local.rsplit("/", 1)[0] + "/"
            got = os.path.join(OUT, "hls-last.ts")
            with urllib.request.urlopen(base + segs[-1], timeout=12) as r, open(got, "wb") as f:
                data = r.read()
                f.write(data)
            say(kind, "  HLS: шматок %s — %d байт, початок %s" % (segs[-1], len(data), data[:1].hex()))
            probe_ts(got, kind)
        except Exception as e:
            say(kind, "  HLS НЕ забрано %s: %s" % (local, e))
        return
    if local.endswith("/live.ts"):
        try:
            req = urllib.request.Request(local, headers={"getcontentFeatures.dlna.org": "1"})
            got = os.path.join(OUT, "live-first.ts")
            # Як телевізор: бере, скільки дають, 6 с. Порожні пакети (PID 0x1FFF — «залп» і вирівнювання швидкості)
            # рахуємо окремо й у файл не пишемо: важливо, чи йдуть кадри відео й після залпу, а не скільки байтів.
            with urllib.request.urlopen(req, timeout=12) as r, open(got, "wb") as f:
                say(kind, "  MPEG-TS: %s, DLNA %s, %s" % (r.headers.get("Content-Type"), r.headers.get("contentFeatures.dlna.org"), r.headers.get("transferMode.dlna.org")))
                total, null, media, first_null_at, start = 0, 0, 0, None, time.time()
                buf = b""
                while time.time() - start < 6:
                    chunk = r.read(65536)
                    if not chunk:
                        break
                    total += len(chunk)
                    buf += chunk
                    whole = len(buf) - len(buf) % 188
                    for i in range(0, whole, 188):
                        pkt = buf[i:i + 188]
                        if ((pkt[1] & 0x1F) << 8 | pkt[2]) == 0x1FFF:
                            null += 188
                            if first_null_at is None:
                                first_null_at = time.time() - start
                        else:
                            media += 188
                            f.write(pkt)
                    buf = buf[whole:]
            say(kind, "  MPEG-TS: забрано %d байт за 6 с: відео й звук %d, порожніх %d (перший порожній — через %.2f с)" % (
                total, media, null, first_null_at if first_null_at is not None else -1))
            r2 = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v", "-count_frames", "-show_entries", "stream=codec_name,nb_read_frames",
                                 "-of", "compact", got], capture_output=True, text=True, timeout=30)
            say(kind, "  MPEG-TS: кадрів відео " + r2.stdout.strip().replace("\n", " "))
            probe_ts(got, kind)
        except Exception as e:
            say(kind, "  MPEG-TS НЕ забрано %s: %s" % (local, e))
        return
    try:
        req = urllib.request.Request(local, headers={"Range": "bytes=0-65535"})
        with urllib.request.urlopen(req, timeout=8) as r:
            data = r.read()
            say(kind, "  забрано %d байт, тип %s, код %d, початок %s" % (len(data), r.headers.get("Content-Type"), r.status, data[:4].hex()))
    except Exception as e:
        say(kind, "  НЕ забрано %s: %s" % (local, e))


# ---------- Chromecast (CASTv2) ----------

def varint(buf, at):
    value, shift = 0, 0
    while True:
        b = buf[at]
        at += 1
        value |= (b & 0x7F) << shift
        shift += 7
        if not b & 0x80:
            return value, at


def parse(buf):
    fields, at = {}, 0
    while at < len(buf):
        tag, at = varint(buf, at)
        if tag & 7 == 0:
            fields[tag >> 3], at = varint(buf, at)
        elif tag & 7 == 2:
            n, at = varint(buf, at)
            fields[tag >> 3] = buf[at:at + n]
            at += n
        else:
            break
    return fields


def enc_varint(n):
    out = b""
    while n > 0x7F:
        out += bytes([(n & 0x7F) | 0x80])
        n >>= 7
    return out + bytes([n])


def message(source, dest, namespace, payload):
    body = b"\x08\x00"
    for tag, value in ((0x12, source), (0x1A, dest), (0x22, namespace)):
        raw = value.encode()
        body += bytes([tag]) + enc_varint(len(raw)) + raw
    raw = json.dumps(payload).encode()
    body += b"\x28\x00\x32" + enc_varint(len(raw)) + raw
    return struct.pack(">I", len(body)) + body


def cast_client(conn):
    try:
        while True:
            head = b""
            while len(head) < 4:
                chunk = conn.recv(4 - len(head))
                if not chunk:
                    return
                head += chunk
            size = struct.unpack(">I", head)[0]
            data = b""
            while len(data) < size:
                chunk = conn.recv(size - len(data))
                if not chunk:
                    return
                data += chunk
            f = parse(data)
            namespace = f.get(4, b"").decode()
            dest = f.get(3, b"").decode()
            payload = json.loads(f.get(6, b"{}").decode() or "{}")
            kind = payload.get("type", "")
            if kind == "PING":
                conn.sendall(message("receiver-0", "sender-0", namespace, {"type": "PONG"}))
                continue
            say("Chromecast", "%s → %s: %s" % (namespace.split(".")[-1], dest, json.dumps(payload, ensure_ascii=False)[:400]))
            if kind == "LAUNCH":
                status = {"type": "RECEIVER_STATUS", "requestId": payload.get("requestId"),
                          "status": {"applications": [{"appId": payload.get("appId"), "transportId": "web-1", "sessionId": "s1"}]}}
                conn.sendall(message("receiver-0", "*", namespace, status))
            elif kind == "LOAD":
                media = payload.get("media", {})
                threading.Thread(target=fetch, args=(media.get("contentId", ""), "Chromecast"), daemon=True).start()
                reply = {"type": "MEDIA_STATUS", "requestId": payload.get("requestId"),
                         "status": [{"mediaSessionId": 1, "playerState": "PLAYING"}]}
                conn.sendall(message("web-1", "sender-0", namespace, reply))
            elif "url" in payload:
                fetch(payload["url"], "Chromecast")
    except Exception as e:
        say("Chromecast", "з'єднання закрито: %s" % e)
    finally:
        conn.close()


def cast_server():
    key, crt = os.path.join(OUT, "cast.key"), os.path.join(OUT, "cast.crt")
    if not os.path.exists(crt):
        subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", key, "-out", crt,
                        "-days", "30", "-subj", "/CN=fake-chromecast"], check=True, capture_output=True)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(crt, key)
    s = socket.socket()
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(("0.0.0.0", 8009))
    s.listen(5)
    say("Chromecast", "слухаю 8009 (TLS)")
    while True:
        raw, addr = s.accept()
        try:
            conn = ctx.wrap_socket(raw, server_side=True)
        except Exception as e:
            say("Chromecast", "TLS не склалось: %s" % e)
            continue
        say("Chromecast", "підключився %s" % addr[0])
        threading.Thread(target=cast_client, args=(conn,), daemon=True).start()


# ---------- AirPlay (старий протокол) ----------

class AirPlay(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def answer(self):
        size = int(self.headers.get("Content-Length") or 0)
        body = self.rfile.read(size) if size else b""
        note = ""
        if self.path == "/photo":
            note = "JPEG %d байт, початок %s, ключ %s, перехід %s" % (len(body), body[:3].hex(), self.headers.get("X-Apple-AssetKey", "")[:8], self.headers.get("X-Apple-Transition"))
            open(os.path.join(OUT, "airplay-photo.jpg"), "wb").write(body)
        elif body:
            note = body.decode(errors="replace").strip().replace("\n", " | ")
        say("AirPlay", "%s %s  сеанс %s  %s" % (self.command, self.path, self.headers.get("X-Apple-Session-ID", "")[:8], note))
        if self.path == "/play":
            m = re.search(r"Content-Location: (\S+)", body.decode(errors="replace"))
            if m:
                threading.Thread(target=fetch, args=(m.group(1), "AirPlay"), daemon=True).start()
        if self.path in ("/info", "/server-info"):
            reply = b"<?xml version=\"1.0\"?><plist version=\"1.0\"><dict><key>model</key><string>AppleTV2,1</string></dict></plist>"
            self.send_response(200)
            self.send_header("Server", "AirTunes/220.68")
            self.send_header("Content-Type", "text/x-apple-plist+xml")
            self.send_header("Content-Length", str(len(reply)))
            self.end_headers()
            self.wfile.write(reply)
            return
        self.send_response(200)
        self.send_header("Content-Length", "0")
        self.end_headers()

    do_PUT = do_POST = do_GET = answer


# ---------- DLNA / UPnP ----------

DESCRIPTION = """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device>
<deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType><friendlyName>Імітатор телевізора</friendlyName>
<manufacturer>Стенд</manufacturer><modelName>Fake TV 1</modelName><UDN>uuid:5f1a7e00-0000-4000-8000-00000000f00d</UDN>
<serviceList><service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
<serviceId>urn:upnp-org:serviceId:AVTransport</serviceId><controlURL>/upnp/control/AVTransport1</controlURL>
<eventSubURL>/upnp/event/AVTransport1</eventSubURL><SCPDURL>/AVTransport.xml</SCPDURL></service>
<service><serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType>
<serviceId>urn:upnp-org:serviceId:ConnectionManager</serviceId><controlURL>/upnp/control/ConnectionManager1</controlURL>
<eventSubURL>/upnp/event/ConnectionManager1</eventSubURL><SCPDURL>/ConnectionManager.xml</SCPDURL></service></serviceList></device></root>"""

# Що «бере» імітатор: SLOVO_FAKE_SINK=video — лише відео (як телевізор, що не показує картинок).
SINK = "http-get:*:video/mp2t:*,http-get:*:video/mpeg:*,http-get:*:video/mp4:*" if os.environ.get("SLOVO_FAKE_SINK") == "video" \
    else "http-get:*:image/jpeg:*,http-get:*:image/png:*,http-get:*:video/mp2t:*,http-get:*:video/mpeg:*,http-get:*:video/mp4:*"


STRICT = os.environ.get("SLOVO_FAKE_DLNA", "").startswith("strict")


class Dlna(http.server.BaseHTTPRequestHandler):
    state = "NO_MEDIA_PRESENT"

    def log_message(self, *a):
        pass

    def do_GET(self):
        body = DESCRIPTION.encode()
        self.send_response(200)
        self.send_header("Content-Type", "text/xml; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)
        say("DLNA", "GET %s (опис пристрою)" % self.path)

    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0)).decode(errors="replace")
        action = (self.headers.get("SOAPACTION") or "").strip('"').split("#")[-1]
        if action == "GetProtocolInfo":
            say("DLNA", "GetProtocolInfo → %s" % SINK)
            reply = ('<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:GetProtocolInfoResponse '
                     'xmlns:u="urn:schemas-upnp-org:service:ConnectionManager:1"><Source></Source><Sink>%s</Sink></u:GetProtocolInfoResponse>'
                     '</s:Body></s:Envelope>' % SINK).encode()
            self.send_response(200)
            self.send_header("Content-Type", "text/xml; charset=utf-8")
            self.send_header("Content-Length", str(len(reply)))
            self.end_headers()
            self.wfile.write(reply)
            return
        if action == "GetTransportInfo":
            reply = ('<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:GetTransportInfoResponse '
                     'xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"><CurrentTransportState>%s</CurrentTransportState>'
                     '<CurrentTransportStatus>OK</CurrentTransportStatus><CurrentSpeed>1</CurrentSpeed></u:GetTransportInfoResponse>'
                     '</s:Body></s:Envelope>' % Dlna.state).encode()
            self.send_response(200)
            self.send_header("Content-Type", "text/xml; charset=utf-8")
            self.send_header("Content-Length", str(len(reply)))
            self.end_headers()
            self.wfile.write(reply)
            return
        # SLOVO_FAKE_DLNA=strict — як телевізор, що не бере нової адреси, поки показує попередню (відмова 705).
        if STRICT and action == "SetAVTransportURI" and Dlna.state == "PLAYING":
            say("DLNA", "SetAVTransportURI під час показу → відмова 705")
            reply = ('<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><s:Fault>'
                     '<faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0">'
                     '<errorCode>705</errorCode><errorDescription>Transport is locked</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>').encode()
            self.send_response(500)
            self.send_header("Content-Type", "text/xml; charset=utf-8")
            self.send_header("Content-Length", str(len(reply)))
            self.end_headers()
            self.wfile.write(reply)
            return
        # SetNextAVTransportURI + Next: перемкнути без зупинки (SLOVO_FAKE_DLNA=strict-nonext — не вміє).
        if action == "SetNextAVTransportURI":
            if os.environ.get("SLOVO_FAKE_DLNA") == "strict-nonext":
                say("DLNA", "SetNextAVTransportURI → не вмію (401)")
                reply = ('<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><s:Fault>'
                         '<faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0">'
                         '<errorCode>401</errorCode><errorDescription>Invalid Action</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>').encode()
                self.send_response(500)
                self.send_header("Content-Type", "text/xml; charset=utf-8")
                self.send_header("Content-Length", str(len(reply)))
                self.end_headers()
                self.wfile.write(reply)
                return
            nxt = re.search(r"<NextURI>(.*?)</NextURI>", body)
            Dlna.next = nxt.group(1).replace("&amp;", "&") if nxt else ""
            say("DLNA", "SetNextAVTransportURI %s" % Dlna.next)
        elif action == "Next" and getattr(Dlna, "next", ""):
            say("DLNA", "Next → показую %s" % Dlna.next)
            threading.Thread(target=fetch, args=(Dlna.next, "DLNA"), daemon=True).start()
            Dlna.next = ""
            Dlna.state = "PLAYING"
        if action == "Play":
            Dlna.state = "PLAYING"
        elif action == "Stop":
            Dlna.state = "STOPPED"
        elif action == "SetAVTransportURI":
            Dlna.state = "STOPPED"
        uri = re.search(r"<CurrentURI>(.*?)</CurrentURI>", body)
        klass = re.search(r"upnp:class&gt;(.*?)&lt;", body)
        say("DLNA", "%s %s %s" % (action, uri.group(1).replace("&amp;", "&") if uri else "", klass.group(1) if klass else ""))
        meta = re.search(r"protocolInfo=&quot;(.*?)&quot;", body)
        if meta:
            say("DLNA", "  protocolInfo %s" % meta.group(1))
        if uri:
            threading.Thread(target=fetch, args=(uri.group(1).replace("&amp;", "&"), "DLNA"), daemon=True).start()
        reply = ('<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:%sResponse '
                 'xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"/></s:Body></s:Envelope>' % action).encode()
        self.send_response(200)
        self.send_header("Content-Type", "text/xml; charset=utf-8")
        self.send_header("Content-Length", str(len(reply)))
        self.end_headers()
        self.wfile.write(reply)


def serve(handler, port, name):
    server = http.server.ThreadingHTTPServer(("0.0.0.0", port), handler)
    say(name, "слухаю %d" % port)
    server.serve_forever()


class Eureka(http.server.BaseHTTPRequestHandler):
    """Сторінка налаштувань Chromecast (порт 8008): звідси програма бере назву пристрою."""
    def log_message(self, *a):
        pass

    def do_GET(self):
        body = json.dumps({"name": "Імітатор Chromecast"}, ensure_ascii=False).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)
        say("Chromecast", "GET %s (назва)" % self.path)


def ssdp_server():
    """Відповідач SSDP: на «хто тут MediaRenderer?» каже, де опис імітатора телевізора."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    try:
        s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEPORT, 1)
    except Exception:
        pass
    s.bind(("0.0.0.0", 1900))
    say("SSDP", "слухаю 1900 (UDP)")
    while True:
        data, addr = s.recvfrom(4096)
        text = data.decode(errors="replace")
        if not text.startswith("M-SEARCH"):
            continue
        st = re.search(r"(?im)^ST:\s*(\S+)", text)
        st = st.group(1) if st else ""
        if "MediaRenderer" not in st and "AVTransport" not in st and st not in ("ssdp:all", "upnp:rootdevice"):
            continue
        if not (addr[0].startswith("127.") or addr[0].startswith("10.0.2.")):
            continue   # відповідаємо лише емулятору, а не справжнім пристроям у мережі (Home Assistant тощо)
        host = "10.0.2.2"
        reply = ("HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nST: %s\r\nUSN: uuid:5f1a7e00-0000-4000-8000-00000000f00d::%s\r\n"
                 "LOCATION: http://%s:8200/description.xml\r\nSERVER: Fake/1.0 UPnP/1.0 Slovo-stand/1.0\r\nEXT:\r\n\r\n" % (st, st, host))
        s.sendto(reply.encode(), addr)
        say("SSDP", "M-SEARCH %s від %s → %s" % (st, addr[0], host))


threading.Thread(target=ssdp_server, daemon=True).start()
threading.Thread(target=cast_server, daemon=True).start()
threading.Thread(target=serve, args=(AirPlay, 7000, "AirPlay"), daemon=True).start()
threading.Thread(target=serve, args=(Dlna, 8200, "DLNA"), daemon=True).start()
threading.Thread(target=serve, args=(Eureka, 8008, "Chromecast"), daemon=True).start()
try:
    while True:
        time.sleep(1)
except KeyboardInterrupt:
    pass
