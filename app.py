"""Web server IPTV bang Flask ho tro DASH ClearKey, HLS va Stream Proxy."""

from __future__ import annotations

import os
import re
import socket
import struct
from pathlib import Path
from typing import Dict, List
from urllib.parse import urlparse

import requests
from flask import Flask, Response, jsonify, render_template, request, stream_with_context
from requests.adapters import HTTPAdapter

from m3u_parser import Channel, parse_m3u

BASE_DIR = Path(__file__).resolve().parent
PLAYLIST_DIR = BASE_DIR / "playlists"
PLAYLIST_DIR.mkdir(exist_ok=True)
DEFAULT_PLAYLIST = "default.m3u"

DEFAULT_UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
    "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
)

app = Flask(__name__)

# Session dung chung voi pool lon de tai su dung ket noi TLS/HTTP keep-alive cho segment DASH/HLS
http_session = requests.Session()
adapter = HTTPAdapter(pool_connections=64, pool_maxsize=128, max_retries=1)
http_session.mount("http://", adapter)
http_session.mount("https://", adapter)
http_session.headers.update({"Connection": "keep-alive"})

# Bo nho dem channel theo id de proxy tra cuu header nhanh
channel_registry: Dict[str, Channel] = {}


def _safe_filename(name: str) -> str:
    stem = Path(name.strip()).stem
    cleaned = re.sub(r"[^a-zA-Z0-9._-]+", "-", stem).strip("-.")
    if not cleaned:
        cleaned = "playlist"
    return f"{cleaned}.m3u"


def _list_playlist_files() -> List[str]:
    files = sorted(
        p.name
        for p in PLAYLIST_DIR.iterdir()
        if p.is_file() and p.suffix.lower() in {".m3u", ".m3u8"}
    )
    if DEFAULT_PLAYLIST in files:
        files.remove(DEFAULT_PLAYLIST)
        files.insert(0, DEFAULT_PLAYLIST)
    return files


def _load_playlist(filename: str) -> List[Channel]:
    safe_name = Path(filename).name
    path = PLAYLIST_DIR / safe_name
    if not path.is_file():
        raise FileNotFoundError(f"Khong tim thay danh sach: {safe_name}")

    raw = path.read_text(encoding="utf-8", errors="replace")
    channels = parse_m3u(raw)
    for ch in channels:
        channel_registry[ch.id] = ch
    return channels


def _warm_registry() -> None:
    for fname in _list_playlist_files():
        try:
            _load_playlist(fname)
        except Exception:
            continue


@app.route("/")
def index():
    return render_template("index.html")


@app.route("/api/playlists", methods=["GET"])
def api_list_playlists():
    files = _list_playlist_files()
    return jsonify({"playlists": files, "default": DEFAULT_PLAYLIST if DEFAULT_PLAYLIST in files else (files[0] if files else "")})


@app.route("/api/channels", methods=["GET"])
def api_channels():
    playlist_name = request.args.get("playlist", DEFAULT_PLAYLIST)
    try:
        channels = _load_playlist(playlist_name)
    except FileNotFoundError as exc:
        return jsonify({"error": str(exc)}), 404

    groups: List[str] = []
    seen = set()
    for ch in channels:
        if ch.group not in seen:
            seen.add(ch.group)
            groups.append(ch.group)

    return jsonify(
        {
            "playlist": Path(playlist_name).name,
            "count": len(channels),
            "groups": groups,
            "channels": [ch.to_dict() for ch in channels],
        }
    )


@app.route("/api/playlists/import", methods=["POST"])
def api_import_playlist():
    raw_content = ""
    raw_name = ""

    if request.content_type and "multipart/form-data" in request.content_type:
        uploaded = request.files.get("file")
        if not uploaded or not uploaded.filename:
            return jsonify({"error": "Chua chon tep M3U/M3U8."}), 400
        raw_name = request.form.get("name") or uploaded.filename
        raw_content = uploaded.read().decode("utf-8", errors="replace")
    else:
        payload = request.get_json(silent=True) or {}
        raw_name = str(payload.get("name") or "custom")
        source_url = str(payload.get("url") or "").strip()
        raw_content = str(payload.get("content") or "").strip()

        if source_url and not raw_content:
            parsed = urlparse(source_url)
            if parsed.scheme not in {"http", "https"}:
                return jsonify({"error": "URL danh sach phai bat dau bang http:// hoac https://."}), 400
            try:
                resp = http_session.get(source_url, headers={"User-Agent": DEFAULT_UA}, timeout=15)
                resp.raise_for_status()
                raw_content = resp.text
                if raw_name == "custom":
                    url_stem = Path(parsed.path).stem
                    if url_stem:
                        raw_name = url_stem
            except requests.RequestException as exc:
                return jsonify({"error": f"Khong tai duoc URL danh sach: {exc}"}), 502

    if not raw_content.strip():
        return jsonify({"error": "Noi dung M3U dang trong."}), 400

    channels = parse_m3u(raw_content)
    if not channels:
        return jsonify({"error": "Khong tim thay kenh hop le nao trong noi dung M3U."}), 400

    filename = _safe_filename(raw_name)
    target_path = PLAYLIST_DIR / filename
    target_path.write_text(raw_content, encoding="utf-8")

    for ch in channels:
        channel_registry[ch.id] = ch

    return jsonify(
        {
            "playlist": filename,
            "count": len(channels),
            "channels": [ch.to_dict() for ch in channels],
        }
    )


@app.route("/api/xtream/import", methods=["POST"])
def api_import_xtream():
    """Nhap danh sach kenh truc tiep tu Xtream Codes API (Live TV)."""
    payload = request.get_json(silent=True) or {}
    server = str(payload.get("server") or "").strip().rstrip("/")
    username = str(payload.get("username") or "").strip()
    password = str(payload.get("password") or "").strip()
    raw_name = str(payload.get("name") or "xtream").strip()
    stream_ext = str(payload.get("format") or "m3u8").strip().lower()
    if stream_ext not in {"m3u8", "ts"}:
        stream_ext = "m3u8"

    if not server or not username or not password:
        return jsonify({"error": "Can nhap du Server URL, Username va Password Xtream Codes."}), 400

    parsed = urlparse(server)
    if parsed.scheme not in {"http", "https"} or not parsed.netloc:
        return jsonify({"error": "Server URL phai bat dau bang http:// hoac https://."}), 400

    api_base = f"{server}/player_api.php"
    try:
        cat_resp = http_session.get(
            api_base,
            params={"username": username, "password": password, "action": "get_live_categories"},
            headers={"User-Agent": DEFAULT_UA},
            timeout=15,
        )
        cat_resp.raise_for_status()
        categories_raw = cat_resp.json()
        cat_map: Dict[str, str] = {}
        if isinstance(categories_raw, list):
            for c in categories_raw:
                if isinstance(c, dict) and c.get("category_id") is not None:
                    cat_map[str(c["category_id"])] = str(c.get("category_name") or "Live TV")

        streams_resp = http_session.get(
            api_base,
            params={"username": username, "password": password, "action": "get_live_streams"},
            headers={"User-Agent": DEFAULT_UA},
            timeout=25,
        )
        streams_resp.raise_for_status()
        streams_raw = streams_resp.json()
    except (requests.RequestException, ValueError) as exc:
        return jsonify({"error": f"Khong ket noi duoc may chu Xtream Codes: {exc}"}), 502

    if not isinstance(streams_raw, list) or not streams_raw:
        return jsonify({"error": "Tai khoan Xtream khong co kenh Live TV nao hoac sai thong tin dang nhap."}), 400

    m3u_lines = ["#EXTM3U"]
    for idx, item in enumerate(streams_raw, start=1):
        if not isinstance(item, dict):
            continue
        stream_id = item.get("stream_id")
        if stream_id is None:
            continue
        name = str(item.get("name") or f"Channel {idx}").replace("\n", " ").strip()
        logo = str(item.get("stream_icon") or "").replace('"', "").strip()
        epg_id = str(item.get("epg_channel_id") or "").replace('"', "").strip()
        cat_id = str(item.get("category_id") or "")
        group = cat_map.get(cat_id, "Xtream Live").replace('"', "").strip()
        num = str(item.get("num") or idx)
        stream_url = f"{server}/live/{username}/{password}/{stream_id}.{stream_ext}"

        m3u_lines.append(
            f'#EXTINF:-1 tvg-chno="{num}" tvg-id="{epg_id}" tvg-logo="{logo}" group-title="{group}", {name}'
        )
        m3u_lines.append(stream_url)

    m3u_text = "\n".join(m3u_lines) + "\n"
    channels = parse_m3u(m3u_text)
    if not channels:
        return jsonify({"error": "Khong chuyen doi duoc kenh nao tu Xtream."}), 400

    filename = _safe_filename(raw_name if raw_name != "xtream" else f"xtream-{parsed.hostname or 'live'}")
    (PLAYLIST_DIR / filename).write_text(m3u_text, encoding="utf-8")
    for ch in channels:
        channel_registry[ch.id] = ch

    return jsonify(
        {
            "playlist": filename,
            "count": len(channels),
            "channels": [ch.to_dict() for ch in channels],
        }
    )


@app.route("/api/udp", methods=["GET"])
def api_udp_bridge():
    """Cau noi UDP/RTP (multicast & unicast) -> HTTP MPEG-TS cho trinh duyet web."""
    raw_url = request.args.get("url", "").strip()
    lower = raw_url.lower()
    if not lower.startswith(("udp://", "rtp://")):
        return jsonify({"error": "URL phai bat dau bang udp:// hoac rtp://"}), 400

    is_rtp = lower.startswith("rtp://")
    addr_part = raw_url.split("://", 1)[1].lstrip("@").split("/", 1)[0]
    if ":" not in addr_part:
        return jsonify({"error": "Thieu cong (port) trong dia chi UDP/RTP."}), 400

    host_str, port_str = addr_part.rsplit(":", 1)
    try:
        port = int(port_str)
        if not (1 <= port <= 65535):
            raise ValueError
    except ValueError:
        return jsonify({"error": "Cong UDP/RTP khong hop le."}), 400

    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    sock.settimeout(8.0)

    try:
        sock.bind(("", port))
        if host_str:
            packed_ip = socket.inet_aton(host_str)
            first_octet = packed_ip[0]
            if 224 <= first_octet <= 239:
                mreq = struct.pack("4s4s", packed_ip, socket.inet_aton("0.0.0.0"))
                sock.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, mreq)
    except OSError as exc:
        sock.close()
        return jsonify({"error": f"Khong mo duoc luong UDP/RTP ({host_str}:{port}): {exc}"}), 502

    def generate():
        try:
            while True:
                data, _ = sock.recvfrom(65535)
                if not data:
                    break
                # Cat 12-byte RTP header neu la goi RTP de trinh phat nhan dung MPEG-TS (0x47)
                if (is_rtp or (len(data) > 12 and data[0] != 0x47 and (data[0] & 0xC0) == 0x80)):
                    ts_idx = data.find(b"\x47", 12)
                    if ts_idx != -1:
                        data = data[ts_idx:]
                    elif len(data) > 12:
                        data = data[12:]
                yield data
        except socket.timeout:
            return
        finally:
            sock.close()

    return Response(
        stream_with_context(generate()),
        status=200,
        headers={
            "Content-Type": "video/mp2t",
            "Cache-Control": "no-cache, no-store",
            "Access-Control-Allow-Origin": "*",
        },
    )


@app.route("/api/playlists/<path:filename>", methods=["DELETE"])
def api_delete_playlist(filename: str):
    safe_name = Path(filename).name
    if safe_name == DEFAULT_PLAYLIST:
        return jsonify({"error": "Khong the xoa danh sach mac dinh."}), 400
    target = PLAYLIST_DIR / safe_name
    if not target.is_file():
        return jsonify({"error": "Khong tim thay danh sach can xoa."}), 404
    target.unlink()
    return jsonify({"deleted": safe_name})


@app.route("/api/proxy", methods=["GET", "POST", "OPTIONS"])
def api_proxy():
    if request.method == "OPTIONS":
        return Response(
            status=204,
            headers={
                "Access-Control-Allow-Origin": "*",
                "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
                "Access-Control-Allow-Headers": "Range, Content-Type, Authorization",
            },
        )

    target_url = request.args.get("url", "").strip()
    cid = request.args.get("cid", "").strip()

    parsed = urlparse(target_url)
    if parsed.scheme not in {"http", "https"} or not parsed.netloc:
        return jsonify({"error": "URL dich khong hop le."}), 400

    upstream_headers: Dict[str, str] = {"User-Agent": DEFAULT_UA}
    channel = channel_registry.get(cid)
    if channel and channel.headers:
        upstream_headers.update(channel.headers)

    if "Range" in request.headers:
        upstream_headers["Range"] = request.headers["Range"]
    if request.method == "POST" and "Content-Type" in request.headers:
        upstream_headers["Content-Type"] = request.headers["Content-Type"]

    try:
        upstream = http_session.request(
            method=request.method,
            url=target_url,
            headers=upstream_headers,
            data=request.get_data() if request.method == "POST" else None,
            stream=True,
            timeout=(10, 25),
            allow_redirects=True,
        )
    except requests.RequestException as exc:
        return jsonify({"error": f"Loi ket noi toi may chu phat: {exc}"}), 502

    passthrough_headers = {
        "Access-Control-Allow-Origin": "*",
        "Access-Control-Expose-Headers": "X-Original-URL, Content-Length, Content-Range",
        "X-Original-URL": upstream.url,
    }
    is_compressed = bool(upstream.headers.get("Content-Encoding"))
    for h_name in ("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges", "Cache-Control"):
        if h_name == "Content-Length" and is_compressed:
            continue
        if h_name in upstream.headers:
            passthrough_headers[h_name] = upstream.headers[h_name]

    def generate():
        try:
            # Chunk 16KB giup giam do tre byte dau tien (TTFB) khi phat tren di dong
            for chunk in upstream.iter_content(chunk_size=16384):
                if chunk:
                    yield chunk
        finally:
            upstream.close()

    return Response(
        stream_with_context(generate()),
        status=upstream.status_code,
        headers=passthrough_headers,
    )


def _get_lan_ip() -> str:
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("8.8.8.8", 80))
            return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"


if __name__ == "__main__":
    _warm_registry()
    host = os.environ.get("HOST", "0.0.0.0")
    port = int(os.environ.get("PORT", "5000"))
    lan_ip = _get_lan_ip()
    print(f"IPTV Monitor (May tinh):   http://127.0.0.1:{port}")
    if lan_ip != "127.0.0.1":
        print(f"IPTV Monitor (Dien thoai): http://{lan_ip}:{port}")
    app.run(host=host, port=port, debug=False, threaded=True)
