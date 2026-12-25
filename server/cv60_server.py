#!/usr/bin/env python3
"""
CV60 external server reference implementation.

Usage:
    python cv60_server.py --http-port 8000 --video-port 9000 --telemetry-port 9001

Device settings:
    videoHost / videoPort            -> host:9000
    telemetryHost / telemetryPort    -> host:9001
    commandBaseUrl                   -> http://host:8000

The server speaks three deliberately small protocols:

1. Video+audio TCP (video-port):
   one JSON handshake line, then binary packets:
     uint8 type (1=video, 2=audio)
     uint8 flags (bit0=keyframe)
     uint16 reserved
     uint32 payload length (big endian)
     uint64 timestamp ms (big endian)
     payload
   Video payload is H.264 Annex-B. Audio payload is AAC ADTS.

2. Telemetry TCP (telemetry-port): UTF-8 JSON lines.

3. Command/status/upload HTTP (http-port):
   GET  /api/v1/devices/<device>/commands/next
   POST /api/v1/devices/<device>/commands/<id>/status
   POST /api/v1/devices/<device>/upload?kind=...&name=...

Only the Python standard library is required.  If ffmpeg is available and
the stream contains both video and audio, the server also tries to create
an output.mp4 for convenient viewing.
"""

import argparse
import html
import json
import mimetypes
import os
import re
import shutil
import socketserver
import struct
import subprocess
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, quote, unquote, urlsplit


def now_iso():
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())


def safe_storage(name):
    return quote(name or "device", safe="") or "device"


def safe_filename(name):
    name = os.path.basename(name or "")
    name = name.replace("\\", "_").replace("/", "_")
    if not name or name in (".", ".."):
        return None
    return name


class ServerState:
    def __init__(self, data_dir):
        self.data_dir = os.path.abspath(data_dir)
        os.makedirs(self.data_dir, exist_ok=True)
        self.lock = threading.RLock()
        self.devices = {}

    def device(self, name):
        name = name or "unknown"
        device = self.devices.get(name)
        if device is None:
            device = {
                "name": name,
                "storage": safe_storage(name),
                "lastSeen": 0.0,
                "telemetry": None,
                "telemetryAt": 0.0,
                "queue": [],
                "commands": {},
                "commandOrder": [],
                "uploads": [],
                "video": {"active": False, "sessions": []},
            }
            self.devices[name] = device
        return device

    def snapshot(self, device):
        commands = []
        for command_id in device["commandOrder"][-20:]:
            command = device["commands"].get(command_id)
            if command is not None:
                commands.append(command)
        return {
            "name": device["name"],
            "storage": device["storage"],
            "lastSeen": device["lastSeen"],
            "telemetry": device["telemetry"],
            "telemetryAt": device["telemetryAt"],
            "queue": device["queue"],
            "commands": commands,
            "uploads": device["uploads"][-20:],
            "video": device["video"],
        }

    def all_snapshots(self):
        with self.lock:
            values = list(self.devices.values())
            values.sort(key=lambda d: d["lastSeen"], reverse=True)
            return [self.snapshot(device) for device in values]


class AdminServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True

    def __init__(self, address, handler, state):
        self.state = state
        super().__init__(address, handler)


class VideoServer(socketserver.ThreadingTCPServer):
    allow_reuse_address = True
    daemon_threads = True

    def __init__(self, address, handler, state):
        self.state = state
        super().__init__(address, handler)


class TelemetryServer(socketserver.ThreadingTCPServer):
    allow_reuse_address = True
    daemon_threads = True

    def __init__(self, address, handler, state):
        self.state = state
        super().__init__(address, handler)


def _mux_session(directory, fps, has_audio):
    ffmpeg = shutil.which("ffmpeg")
    video = os.path.join(directory, "video.h264")
    audio = os.path.join(directory, "audio.aac")
    if not ffmpeg or not os.path.isfile(video) or os.path.getsize(video) == 0:
        return None
    output = os.path.join(directory, "output.mp4")
    args = [
        ffmpeg, "-y", "-loglevel", "error", "-r", str(fps or 25),
        "-i", video,
    ]
    if has_audio and os.path.isfile(audio) and os.path.getsize(audio) > 0:
        args += ["-i", audio]
    args += ["-c", "copy", "-shortest", output]
    try:
        subprocess.run(args, timeout=90, check=False,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    except Exception:
        return None
    return output if os.path.isfile(output) and os.path.getsize(output) > 0 else None


class VideoHandler(socketserver.StreamRequestHandler):
    def handle(self):
        state = self.server.state
        device = None
        session = None
        directory = None
        video_file = None
        audio_file = None
        video_bytes = 0
        audio_bytes = 0
        try:
            raw = self.rfile.readline(65536)
            if not raw:
                return
            handshake = json.loads(raw.decode("utf-8", "replace"))
            device_name = handshake.get("device") or "unknown"
            device = state.device(device_name)
            session_id = time.strftime("%Y%m%d_%H%M%S") + "_" + uuid.uuid4().hex[:8]
            directory = os.path.join(
                state.data_dir, device["storage"], "streams", session_id)
            os.makedirs(directory, exist_ok=True)
            with open(os.path.join(directory, "handshake.json"), "w",
                      encoding="utf-8") as handle:
                json.dump(handshake, handle, ensure_ascii=False, indent=2)
            video_file = open(os.path.join(directory, "video.h264"), "wb")
            audio_file = open(os.path.join(directory, "audio.aac"), "wb")
            session = {
                "id": session_id,
                "started": now_iso(),
                "active": True,
                "width": handshake.get("width"),
                "height": handshake.get("height"),
                "fps": handshake.get("fps", 25),
                "videoBytes": 0,
                "audioBytes": 0,
                "mp4": False,
            }
            with state.lock:
                device = state.device(device_name)
                device["lastSeen"] = time.time()
                device["video"]["active"] = True
                device["video"]["sessions"].append(session)
                device["video"]["sessions"] = device["video"]["sessions"][-30:]
            while True:
                header = self.rfile.read(16)
                if len(header) < 16:
                    break
                packet_type, flags, _reserved, length, _timestamp = struct.unpack(
                    ">BBHIQ", header)
                if length > 64 * 1024 * 1024:
                    break
                payload = self.rfile.read(length)
                if len(payload) < length:
                    break
                if packet_type == 1:
                    video_file.write(payload)
                    video_bytes += length
                elif packet_type == 2:
                    audio_file.write(payload)
                    audio_bytes += length
                with state.lock:
                    device["lastSeen"] = time.time()
                    session["videoBytes"] = video_bytes
                    session["audioBytes"] = audio_bytes
                    device["video"]["active"] = True
        except Exception as exc:
            print("[video] error:", exc, flush=True)
        finally:
            if video_file is not None:
                try:
                    video_file.close()
                except Exception:
                    pass
            if audio_file is not None:
                try:
                    audio_file.close()
                except Exception:
                    pass
            if directory is not None:
                try:
                    output = _mux_session(directory, session.get("fps", 25)
                                          if session else 25,
                                          session and session.get("audioBytes", 0) > 0)
                    if output:
                        with state.lock:
                            session["mp4"] = True
                except Exception as exc:
                    print("[video] mux error:", exc, flush=True)
            if device is not None and session is not None:
                with state.lock:
                    session["active"] = False
                    device["lastSeen"] = time.time()
                    active = any(item.get("active")
                                 for item in device["video"]["sessions"])
                    device["video"]["active"] = active


class TelemetryHandler(socketserver.StreamRequestHandler):
    def handle(self):
        state = self.server.state
        device = None
        device_name = None
        try:
            while True:
                line = self.rfile.readline(1024 * 1024)
                if not line:
                    break
                try:
                    data = json.loads(line.decode("utf-8", "replace"))
                except Exception:
                    continue
                device_name = data.get("device") or device_name or "unknown"
                with state.lock:
                    device = state.device(device_name)
                    device["telemetry"] = data
                    device["telemetryAt"] = time.time()
                    device["lastSeen"] = time.time()
                if device is not None:
                    try:
                        os.makedirs(os.path.join(
                            state.data_dir, device["storage"]), exist_ok=True)
                        with open(os.path.join(
                                state.data_dir, device["storage"], "telemetry.jsonl"),
                                "a", encoding="utf-8") as handle:
                            handle.write(json.dumps(data, ensure_ascii=False) + "\n")
                    except Exception:
                        pass
        except Exception as exc:
            print("[telemetry] error:", exc, flush=True)


class AdminHandler(BaseHTTPRequestHandler):
    server_version = "CV60Reference/1.0"

    @property
    def state(self):
        return self.server.state

    def log_message(self, fmt, *args):
        return

    def _cors(self):
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "Content-Type")

    def _json(self, code, payload):
        data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self._cors()
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def _send_bytes(self, code, content_type, data, extra_headers=None):
        self.send_response(code)
        self._cors()
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(data)))
        if extra_headers:
            for key, value in extra_headers.items():
                self.send_header(key, value)
        self.end_headers()
        self.wfile.write(data)

    def _body(self):
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            return b""
        if length < 0 or length > 256 * 1024 * 1024:
            return b""
        return self.rfile.read(length)

    def _segments(self):
        path = urlsplit(self.path).path
        return [unquote(segment) for segment in path.split("/")]

    def do_OPTIONS(self):
        self.send_response(204)
        self._cors()
        self.send_header("Content-Length", "0")
        self.end_headers()

    def do_GET(self):
        path = urlsplit(self.path).path
        if path == "/":
            self._send_bytes(200, "text/html; charset=utf-8",
                             ADMIN_HTML.encode("utf-8"))
            return
        if path == "/favicon.ico":
            self._send_bytes(204, "image/x-icon", b"")
            return
        if path == "/api/v1/devices":
            self._json(200, {"devices": self.state.all_snapshots()})
            return
        if path.startswith("/media/"):
            self._serve_media()
            return
        segments = self._segments()
        if len(segments) >= 6 and segments[1:4] == ["api", "v1", "devices"]:
            device_name = segments[4]
            if segments[5] == "commands" and len(segments) == 7 \
                    and segments[6] == "next":
                self._next_command(device_name)
                return
        if len(segments) == 5 and segments[1:4] == ["api", "v1", "devices"]:
            device_name = segments[4]
            with self.state.lock:
                device = self.state.devices.get(device_name)
                if device is None:
                    self._json(404, {"error": "device not found"})
                else:
                    self._json(200, self.state.snapshot(device))
            return
        self._json(404, {"error": "not found"})

    def _next_command(self, device_name):
        with self.state.lock:
            device = self.state.device(device_name)
            if not device["queue"]:
                self.send_response(204)
                self._cors()
                self.send_header("Content-Length", "0")
                self.end_headers()
                return
            command = device["queue"].pop(0)
            record = device["commands"].get(command["id"])
            if record is not None:
                record["deliveredAt"] = time.time()
            device["lastSeen"] = time.time()
            self._json(200, {"command": command})

    def _serve_media(self):
        segments = self._segments()
        if len(segments) < 3:
            self._json(404, {"error": "not found"})
            return
        relative = os.path.join(*segments[2:])
        target = os.path.abspath(os.path.join(self.state.data_dir, relative))
        if not target.startswith(self.state.data_dir + os.sep) or not os.path.isfile(target):
            self._json(404, {"error": "not found"})
            return
        content_type = mimetypes.guess_type(target)[0] or "application/octet-stream"
        with open(target, "rb") as handle:
            data = handle.read()
        self._send_bytes(200, content_type, data)

    def do_POST(self):
        parsed = urlsplit(self.path)
        segments = self._segments()
        if len(segments) == 6 and segments[1:4] == ["api", "v1", "devices"] \
                and segments[5] == "commands":
            device_name = segments[4]
            self._enqueue_command(device_name)
            return
        if len(segments) == 8 and segments[1:4] == ["api", "v1", "devices"] \
                and segments[5] == "commands" and segments[7] == "status":
            self._command_status(segments[4], segments[6])
            return
        if len(segments) == 6 and segments[1:4] == ["api", "v1", "devices"] \
                and segments[5] == "upload":
            self._upload(segments[4], parse_qs(parsed.query))
            return
        self._json(404, {"error": "not found"})

    def _enqueue_command(self, device_name):
        try:
            body = json.loads(self._body().decode("utf-8", "replace") or "{}")
        except Exception:
            self._json(400, {"error": "invalid JSON"})
            return
        command_type = body.get("type")
        if not command_type:
            self._json(400, {"error": "type required"})
            return
        params = body.get("params") if isinstance(body.get("params"), dict) else {}
        command_id = str(body.get("id") or ("cmd-" + uuid.uuid4().hex[:12]))
        command = {
            "id": command_id,
            "type": command_type,
            "params": params,
            "createdAt": time.time(),
        }
        with self.state.lock:
            device = self.state.device(device_name)
            device["queue"].append(command)
            device["commands"][command_id] = {
                "id": command_id,
                "type": command_type,
                "params": params,
                "createdAt": command["createdAt"],
                "deliveredAt": None,
                "statuses": [],
            }
            device["commandOrder"].append(command_id)
            device["commandOrder"] = device["commandOrder"][-100:]
            device["lastSeen"] = time.time()
        self._json(201, {"command": command})

    def _command_status(self, device_name, command_id):
        try:
            body = json.loads(self._body().decode("utf-8", "replace") or "{}")
        except Exception:
            self._json(400, {"error": "invalid JSON"})
            return
        status = body.get("status")
        if not status:
            self._json(400, {"error": "status required"})
            return
        with self.state.lock:
            device = self.state.device(device_name)
            record = device["commands"].get(command_id)
            if record is None:
                record = {
                    "id": command_id,
                    "type": "unknown",
                    "params": {},
                    "createdAt": time.time(),
                    "deliveredAt": None,
                    "statuses": [],
                }
                device["commands"][command_id] = record
                device["commandOrder"].append(command_id)
            entry = dict(body)
            entry["receivedAt"] = time.time()
            record["statuses"].append(entry)
            device["lastSeen"] = time.time()
        self._json(200, {"ok": True})

    def _upload(self, device_name, query):
        name = safe_filename((query.get("name") or [""])[0])
        kind = re.sub(r"[^A-Za-z0-9_.-]", "_", (query.get("kind") or [""])[0]) or "file"
        if not name:
            self._json(400, {"error": "name required"})
            return
        data = self._body()
        with self.state.lock:
            device = self.state.device(device_name)
            directory = os.path.join(
                self.state.data_dir, device["storage"], "uploads", kind)
            os.makedirs(directory, exist_ok=True)
            target = os.path.join(directory, name)
            temp = target + ".part"
            with open(temp, "wb") as handle:
                handle.write(data)
            os.replace(temp, target)
            device["uploads"].append({
                "kind": kind,
                "name": name,
                "size": len(data),
                "at": time.time(),
            })
            device["uploads"] = device["uploads"][-100:]
            device["lastSeen"] = time.time()
        self._json(200, {"ok": True, "name": name, "kind": kind,
                         "size": len(data)})


ADMIN_HTML = r"""<!doctype html>
<html lang="ru">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>CV60 — удалённый сервер</title>
<style>
  :root { color-scheme: dark; }
  * { box-sizing: border-box; }
  body { margin:0; background:#0c1117; color:#e7eef5; font-family:"Segoe UI",Arial,sans-serif; }
  header { padding:18px 24px; background:#121b24; border-bottom:1px solid #253342; display:flex; justify-content:space-between; gap:12px; align-items:center; }
  h1 { margin:0; font-size:20px; }
  .muted { color:#8fa2b5; }
  main { padding:20px; max-width:1500px; margin:0 auto; }
  .card { background:#121b24; border:1px solid #253342; border-radius:12px; padding:16px; margin-bottom:16px; }
  .card h2 { margin:0 0 8px; font-size:17px; }
  .row { display:flex; flex-wrap:wrap; gap:8px; align-items:center; }
  .grid { display:grid; grid-template-columns:repeat(auto-fit,minmax(180px,1fr)); gap:8px; margin:10px 0; }
  .kv { background:#0d151d; border:1px solid #202d3a; border-radius:8px; padding:8px 10px; font-size:12px; }
  .kv b { display:block; color:#8fa2b5; font-weight:500; margin-bottom:3px; }
  button { border:1px solid #2b3e50; background:#1a2734; color:#e7eef5; border-radius:8px; padding:8px 11px; cursor:pointer; }
  button:hover { border-color:#40c5d2; }
  button.accent { background:#40c5d2; color:#062126; border-color:#40c5d2; font-weight:650; }
  code, .mono { font-family:Consolas,monospace; font-size:12px; }
  .commands, .uploads, .sessions { margin-top:10px; border-top:1px solid #22303e; padding-top:8px; }
  .line { padding:4px 0; border-bottom:1px solid #1c2732; font-size:12px; display:flex; flex-wrap:wrap; gap:6px; }
  .status { color:#f1b24a; }
  a { color:#5dd7e4; text-decoration:none; }
  a:hover { text-decoration:underline; }
  .empty { color:#8fa2b5; padding:15px 0; }
</style>
</head>
<body>
<header>
  <div><h1>CV60 — удалённый сервер</h1><div class="muted">Телеметрия, команды и загрузки</div></div>
  <div class="muted">Обновление каждую секунду</div>
</header>
<main>
  <div id="error" class="card" style="display:none;border-color:#a33"></div>
  <div id="devices"></div>
</main>
<script>
function esc(value) {
  return String(value === null || value === undefined ? '' : value)
    .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
}
function ts(value) {
  if (!value) return '—';
  let ms = value;
  if (typeof value === 'number' && value < 1000000000000) ms = value * 1000;
  const date = new Date(ms);
  return isNaN(date.getTime()) ? '—' : date.toLocaleString('ru-RU');
}
function number(value, digits) {
  const n = Number(value);
  return Number.isFinite(n) ? n.toFixed(digits || 1) : '—';
}
function mediaLink(device, path) {
  return '/media/' + encodeURIComponent(device.storage) + '/' + path;
}
function commandLine(command) {
  const statuses = (command.statuses || []).map(s => s.status).join(' → ');
  const last = (command.statuses || [])[command.statuses.length - 1];
  let tail = '';
  if (last) {
    if (last.ok !== undefined) tail += ' · ok=' + esc(last.ok);
    if (last.error) tail += ' · ошибка: ' + esc(last.error);
    if (last.result) tail += ' · ' + esc(JSON.stringify(last.result));
  }
  return '<div class="line"><span class="mono">' + esc(command.type) + '</span>'
    + '<span class="status">' + esc(statuses || 'ещё не читана') + '</span>'
    + '<span class="muted">' + esc(command.id) + '</span>' + tail + '</div>';
}
function renderDevice(device) {
  const telemetry = device.telemetry;
  const pose = telemetry && telemetry.pose ? telemetry.pose : {};
  const gps = pose && pose.gpsValid;
  let telemetryHtml = '<div class="empty">Телеметрия ещё не приходила.</div>';
  if (telemetry) {
    telemetryHtml = '<div class="grid">'
      + '<div class="kv"><b>Камера</b>' + (telemetry.cameraRunning ? 'работает' : 'остановлена') + '</div>'
      + '<div class="kv"><b>Live</b>' + (telemetry.live ? 'да' : 'нет') + ' · ' + esc(telemetry.width) + '×' + esc(telemetry.height) + '</div>'
      + '<div class="kv"><b>Запись</b>' + (telemetry.recording ? 'да' : 'нет') + '</div>'
      + '<div class="kv"><b>Тур</b>' + (telemetry.tourActive ? 'да' : 'нет') + '</div>'
      + '<div class="kv"><b>Курс</b>' + number(telemetry.headingDeg, 1) + '°</div>'
      + '<div class="kv"><b>Шаги</b>' + esc(telemetry.steps) + ' · ' + esc(telemetry.positionSource) + '</div>'
      + '<div class="kv"><b>GPS</b>' + (gps ? number(pose.latitude, 7) + ', ' + number(pose.longitude, 7) : 'нет') + '</div>'
      + '<div class="kv"><b>Обновлено</b>' + esc(ts(device.telemetryAt)) + '</div>'
      + '</div>';
  }
  const buttons = [
    ['take_photo', 'Фото'], ['take_and_send_photo', 'Фото + отправить'],
    ['send_photo', 'Последнее фото'], ['start_recording', 'Старт записи'],
    ['stop_recording', 'Стоп записи'], ['stop_and_send_video', 'Стоп + отправить'],
    ['send_video', 'Последнее видео'], ['start_tour', 'Старт тура'],
    ['stop_tour', 'Стоп тура']
  ].map(item => '<button class="' + (item[0].indexOf('send') >= 0 ? 'accent' : '')
    + '" data-device="' + esc(device.name) + '" data-command="' + item[0] + '">'
    + esc(item[1]) + '</button>').join('');
  const commands = (device.commands || []).slice().reverse().map(commandLine).join('')
    || '<div class="empty">Команд пока нет.</div>';
  const uploads = (device.uploads || []).slice().reverse().map(item =>
    '<div class="line"><a href="' + mediaLink(device,
      'uploads/' + encodeURIComponent(item.kind) + '/' + encodeURIComponent(item.name))
      + '" target="_blank" rel="noopener">' + esc(item.kind) + ' / ' + esc(item.name)
      + '</a><span class="muted">' + esc(item.size) + ' байт</span></div>').join('')
    || '<div class="empty">Загрузок пока нет.</div>';
  const sessions = (device.video && device.video.sessions || []).slice().reverse().map(session => {
    const base = 'streams/' + encodeURIComponent(session.id) + '/';
    const links = '';
    let html = '<div class="line"><span>' + esc(session.id) + '</span>'
      + '<span class="muted">' + (session.active ? 'активен' : 'завершён') + ' · '
      + esc(session.width) + '×' + esc(session.height) + ' · '
      + esc(session.videoBytes) + ' байт видео</span>';
    html += '<a href="' + mediaLink(device, base + 'video.h264') + '" target="_blank" rel="noopener">h264</a>';
    if (session.audioBytes > 0) {
      html += '<a href="' + mediaLink(device, base + 'audio.aac') + '" target="_blank" rel="noopener">aac</a>';
    }
    if (session.mp4) {
      html += '<a href="' + mediaLink(device, base + 'output.mp4') + '" target="_blank" rel="noopener">mp4</a>';
    }
    return html + '</div>';
  }).join('') || '<div class="empty">Видеопотоков пока нет.</div>';
  return '<section class="card">'
    + '<h2>' + esc(device.name) + '</h2>'
    + '<div class="muted">Последняя активность: ' + esc(ts(device.lastSeen))
    + ' · видео: ' + (device.video && device.video.active ? 'идёт' : 'нет') + '</div>'
    + telemetryHtml
    + '<div class="row">' + buttons + '</div>'
    + '<div class="commands"><b>Команды</b>' + commands + '</div>'
    + '<div class="uploads"><b>Загрузки</b>' + uploads + '</div>'
    + '<div class="sessions"><b>Видеопотоки</b>' + sessions + '</div>'
    + '</section>';
}
async function refresh() {
  try {
    const response = await fetch('/api/v1/devices', { cache: 'no-store' });
    if (!response.ok) throw new Error('HTTP ' + response.status);
    const data = await response.json();
    document.getElementById('error').style.display = 'none';
    const devices = data.devices || [];
    document.getElementById('devices').innerHTML = devices.length
      ? devices.map(renderDevice).join('')
      : '<div class="card empty">Пока нет подключённых устройств.</div>';
  } catch (error) {
    const box = document.getElementById('error');
    box.style.display = 'block';
    box.textContent = 'Ошибка связи с сервером: ' + error;
  }
}
document.addEventListener('click', async function (event) {
  const button = event.target.closest('button[data-command]');
  if (!button) return;
  const device = button.getAttribute('data-device');
  const type = button.getAttribute('data-command');
  try {
    const response = await fetch('/api/v1/devices/' + encodeURIComponent(device)
      + '/commands', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ type: type, params: {} })
      });
    if (!response.ok) throw new Error('HTTP ' + response.status);
    await refresh();
  } catch (error) {
    alert('Не удалось отправить команду: ' + error);
  }
});
refresh();
setInterval(refresh, 1000);
</script>
</body>
</html>
"""


def main():
    parser = argparse.ArgumentParser(description="CV60 external server")
    parser.add_argument("--http-port", type=int, default=8000)
    parser.add_argument("--video-port", type=int, default=9000)
    parser.add_argument("--telemetry-port", type=int, default=9001)
    parser.add_argument("--data-dir", default=os.path.join(
        os.path.dirname(os.path.abspath(__file__)), "data"))
    args = parser.parse_args()

    state = ServerState(args.data_dir)
    admin = AdminServer(("0.0.0.0", args.http_port), AdminHandler, state)
    video = VideoServer(("0.0.0.0", args.video_port), VideoHandler, state)
    telemetry = TelemetryServer(("0.0.0.0", args.telemetry_port),
                                TelemetryHandler, state)
    threading.Thread(target=video.serve_forever, daemon=True,
                     name="cv60-video-server").start()
    threading.Thread(target=telemetry.serve_forever, daemon=True,
                     name="cv60-telemetry-server").start()
    print("CV60 reference server", flush=True)
    print("  HTTP admin:  http://0.0.0.0:%d/" % args.http_port, flush=True)
    print("  Video TCP:   0.0.0.0:%d" % args.video_port, flush=True)
    print("  Telemetry:   0.0.0.0:%d" % args.telemetry_port, flush=True)
    print("  Data:        %s" % state.data_dir, flush=True)
    print("Set commandBaseUrl to http://<PC-IP>:%d" % args.http_port, flush=True)
    try:
        admin.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        admin.server_close()
        video.server_close()
        telemetry.server_close()


if __name__ == "__main__":
    main()
