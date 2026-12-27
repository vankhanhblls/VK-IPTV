"""Parser cho danh sach IPTV dinh dang M3U/M3U8 ho tro #KODIPROP (ClearKey/Widevine) va #EXTVLCOPT."""

from __future__ import annotations

import base64
import hashlib
import json
import re
from dataclasses import asdict, dataclass, field
from typing import Dict, List, Optional
from urllib.parse import parse_qsl, unquote, urlencode, urlparse, urlunparse


_ATTR_RE = re.compile(r'([a-zA-Z0-9_-]+)="([^"]*)"')
_MD_LINK_RE = re.compile(r'\[(https?://[^\]]+)\]\((https?://[^)]+)\)')
_HEX_PAIR_RE = re.compile(r'\b([0-9a-fA-F]{32}):([0-9a-fA-F]{32})\b')
_URL_RE = re.compile(r'(?:https?|udp|rtp|rtsp|rtmp)://[^\s"\'<>]+', re.IGNORECASE)
_SUPPORTED_SCHEMES = ("http://", "https://", "udp://", "rtp://", "rtsp://", "rtmp://")


@dataclass
class Channel:
    id: str
    name: str
    url: str
    chno: str = ""
    tvg_id: str = ""
    tvg_name: str = ""
    logo: str = ""
    group: str = "Chua phan loai"
    tvg_shift: str = ""
    stream_type: str = "unknown"
    license_type: str = ""
    clear_keys: Dict[str, str] = field(default_factory=dict)
    license_url: str = ""
    headers: Dict[str, str] = field(default_factory=dict)

    def to_dict(self) -> dict:
        return asdict(self)


def _clean_url(raw_url: str) -> str:
    """Lam sach link bi dinh markdown hoac tham so theo doi fbclid."""
    url = raw_url.strip()
    if not url:
        return ""

    md_match = _MD_LINK_RE.fullmatch(url)
    if md_match:
        url = md_match.group(1)
    else:
        url = _MD_LINK_RE.sub(r"\1", url)

    parsed = urlparse(url)
    if parsed.query:
        filtered_qs = [
            (k, v)
            for k, v in parse_qsl(parsed.query, keep_blank_values=True)
            if k.lower() not in {"fbclid"}
        ]
        url = urlunparse(parsed._replace(query=urlencode(filtered_qs)))
    return url


def _b64url_to_hex(value: str) -> str:
    padded = value.strip() + "=" * (-len(value.strip()) % 4)
    raw = base64.urlsafe_b64decode(padded.encode("ascii"))
    return raw.hex()


def _parse_license_key(raw_value: str) -> tuple[Dict[str, str], str]:
    """Chuyen license_key thanh dict {kid_hex: key_hex} hoac license_url."""
    val = raw_value.strip()
    if not val:
        return {}, ""

    if val.startswith(("http://", "https://")):
        return {}, _clean_url(val)

    # Dang JSON: {"kid": "key", ...} hoac JWK {"keys": [{"kid": ..., "k": ...}]}
    if val.startswith("{"):
        try:
            data = json.loads(val)
        except json.JSONDecodeError:
            return {}, ""

        if isinstance(data, dict):
            if "keys" in data and isinstance(data["keys"], list):
                keys: Dict[str, str] = {}
                for item in data["keys"]:
                    if isinstance(item, dict) and item.get("kid") and item.get("k"):
                        try:
                            kid_hex = _b64url_to_hex(str(item["kid"]))
                            key_hex = _b64url_to_hex(str(item["k"]))
                            keys[kid_hex.lower()] = key_hex.lower()
                        except Exception:
                            continue
                return keys, ""

            keys = {}
            for k, v in data.items():
                if isinstance(k, str) and isinstance(v, str):
                    keys[k.strip().lower()] = v.strip().lower()
            return keys, ""

    # Dang kid:key (hoac nhieu cap ngan cach boi dau phay)
    keys = {}
    for pair in re.split(r"[\s,]+", val):
        if ":" in pair:
            kid, key = pair.split(":", 1)
            kid = kid.strip().lower()
            key = key.strip().lower()
            if kid and key:
                keys[kid] = key
    return keys, ""


def _detect_stream_type(url: str) -> str:
    lower = url.lower()
    if lower.startswith(("udp://", "rtp://")):
        return "udp"
    if lower.startswith("rtsp://"):
        return "rtsp"
    if lower.startswith("rtmp://"):
        return "rtmp"
    if ".mpd" in lower or "/dash" in lower or "manifest" in lower:
        return "dash"
    if ".m3u8" in lower or "/hls" in lower:
        return "hls"
    if ".flv" in lower:
        return "flv"
    if ".ts" in lower or lower.endswith("/ts"):
        return "ts"
    if ".mp4" in lower or ".mkv" in lower:
        return "direct"
    return "unknown"


def _normalize_raw_text(raw_text: str) -> List[str]:
    """Chuan hoa ca file M3U nhieu dong lan text bi gop thanh 1 dong."""
    text = raw_text.replace("\r\n", "\n").replace("\r", "\n")
    # Loai bo link markdown [https://...](https://...) truoc khi tach dong
    text = _MD_LINK_RE.sub(r"\1", text)

    # Neu text bi gop tren 1 dong (vd copy tu tin nhan/Facebook), tu dong xuong dong truoc tag
    text = re.sub(r"\s+(?=#(?:EXTINF|KODIPROP|EXTVLCOPT|EXTM3U)\b)", "\n", text)
    # Tach URL stream nam ngay sau JSON license_key hoac cuoi dong KODIPROP/EXTVLCOPT
    text = re.sub(r"(\})\s+((?:https?|udp|rtp|rtsp|rtmp)://)", r"\1\n\2", text, flags=re.IGNORECASE)

    lines: List[str] = []
    for line in text.split("\n"):
        stripped = line.strip()
        if stripped:
            lines.append(stripped)
    return lines


def _extract_extinf_name(extinf_line: str) -> str:
    """Lay ten kenh sau dau phay cuoi cung nam ngoai dau ngoac kep."""
    in_quotes = False
    comma_idx = -1
    for i, ch in enumerate(extinf_line):
        if ch == '"':
            in_quotes = not in_quotes
        elif ch == "," and not in_quotes:
            comma_idx = i
    if comma_idx != -1:
        return extinf_line[comma_idx + 1 :].strip()
    return ""


def _parse_shorthand_blocks(raw_text: str) -> List[Channel]:
    """Phan tich dinh dang rut gon: Ten kenh + URL + cac cap hex kid:key."""
    cleaned = _MD_LINK_RE.sub(r"\1", raw_text.replace("\r\n", "\n").replace("\r", "\n"))
    matches = list(_URL_RE.finditer(cleaned))
    if not matches:
        return []

    channels: List[Channel] = []
    prev_tail_end = 0

    for idx, match in enumerate(matches):
        url = _clean_url(match.group(0))
        name_chunk = cleaned[prev_tail_end : match.start()].strip()
        # Bo cac cap hex kid:key con sot lai o dau doan ten (neu thuoc kenh truoc)
        name_chunk = _HEX_PAIR_RE.sub("", name_chunk).strip(" -|,\n\t")
        name = re.sub(r"\s+", " ", name_chunk) if name_chunk else f"Kenh {idx + 1}"

        next_start = matches[idx + 1].start() if idx + 1 < len(matches) else len(cleaned)
        after_url = cleaned[match.end() : next_start]

        clear_keys: Dict[str, str] = {}
        last_pair_end = 0
        for pair_m in _HEX_PAIR_RE.finditer(after_url):
            clear_keys[pair_m.group(1).lower()] = pair_m.group(2).lower()
            last_pair_end = pair_m.end()

        prev_tail_end = match.end() + last_pair_end

        raw_id = f"sh:{idx}:{name}:{url}"
        cid = hashlib.sha1(raw_id.encode("utf-8")).hexdigest()[:12]
        channels.append(
            Channel(
                id=cid,
                name=name,
                url=url,
                group="Danh sach nhap nhanh",
                stream_type=_detect_stream_type(url),
                license_type="clearkey" if clear_keys else "",
                clear_keys=clear_keys,
            )
        )

    return channels


def _parse_txt_genre_lines(raw_text: str) -> List[Channel]:
    """Phan tich dinh dang file .txt pho bien: 'Ten Nhom,#genre#' va 'Ten Kenh,URL'."""
    lines = [ln.strip() for ln in raw_text.replace("\r\n", "\n").replace("\r", "\n").split("\n") if ln.strip()]
    channels: List[Channel] = []
    current_group = "Danh sach TXT"
    last_channel: Optional[Channel] = None

    for line in lines:
        if line.startswith("#"):
            continue
        if ",#genre#" in line.lower():
            grp = line.split(",", 1)[0].strip()
            if grp:
                current_group = grp
            last_channel = None
            continue

        # Ho tro dong kid:key nam ngay duoi dong 'Ten Kenh,URL'
        if last_channel is not None and _HEX_PAIR_RE.search(line) and "://" not in line:
            for pm in _HEX_PAIR_RE.finditer(line):
                last_channel.clear_keys[pm.group(1).lower()] = pm.group(2).lower()
                last_channel.license_type = "clearkey"
            continue

        if "," in line:
            name_part, rest = line.split(",", 1)
            url_clean = _clean_url(rest.strip())
            if url_clean.lower().startswith(_SUPPORTED_SCHEMES):
                name = name_part.strip() or f"Kenh {len(channels) + 1}"
                cid = hashlib.sha1(f"txt:{len(channels)}:{name}:{url_clean}".encode("utf-8")).hexdigest()[:12]
                ch = Channel(
                    id=cid,
                    name=name,
                    url=url_clean,
                    chno=str(len(channels) + 1),
                    group=current_group,
                    stream_type=_detect_stream_type(url_clean),
                )
                channels.append(ch)
                last_channel = ch
                continue

        last_channel = None

    return channels


def parse_m3u(raw_text: str) -> List[Channel]:
    """Phan tich noi dung M3U/M3U8, file TXT (Ten,URL / #genre#) hoac rut gon (Ten + URL + kid:key)."""
    if "#EXTINF:" not in raw_text and "#EXTM3U" not in raw_text:
        txt_channels = _parse_txt_genre_lines(raw_text)
        if txt_channels:
            return txt_channels
        shorthand = _parse_shorthand_blocks(raw_text)
        if shorthand:
            return shorthand

    lines = _normalize_raw_text(raw_text)
    channels: List[Channel] = []

    pending_attrs: Dict[str, str] = {}
    pending_name: str = ""
    pending_headers: Dict[str, str] = {}
    pending_license_type: str = ""
    pending_clear_keys: Dict[str, str] = {}
    pending_license_url: str = ""
    has_extinf = False

    def reset_pending() -> None:
        nonlocal pending_attrs, pending_name, pending_headers
        nonlocal pending_license_type, pending_clear_keys, pending_license_url, has_extinf
        pending_attrs = {}
        pending_name = ""
        pending_headers = {}
        pending_license_type = ""
        pending_clear_keys = {}
        pending_license_url = ""
        has_extinf = False

    for line in lines:
        if line.startswith("#EXTM3U"):
            continue

        if line.startswith("#EXTINF:"):
            reset_pending()
            has_extinf = True
            pending_attrs = {k.lower(): v for k, v in _ATTR_RE.findall(line)}
            pending_name = _extract_extinf_name(line) or pending_attrs.get("tvg-name", "")
            continue

        if line.startswith("#EXTVLCOPT:"):
            opt = line[len("#EXTVLCOPT:") :].strip()
            if "=" in opt:
                k, v = opt.split("=", 1)
                k_low = k.strip().lower()
                v_clean = v.strip()
                if k_low == "http-user-agent":
                    pending_headers["User-Agent"] = v_clean
                elif k_low == "http-referrer":
                    pending_headers["Referer"] = v_clean
                elif k_low == "http-origin":
                    pending_headers["Origin"] = v_clean
            continue

        if line.startswith("#KODIPROP:"):
            prop = line[len("#KODIPROP:") :].strip()
            if "=" in prop:
                k, v = prop.split("=", 1)
                k_low = k.strip().lower()
                v_clean = v.strip()

                if k_low == "inputstream.adaptive.license_type":
                    low_val = v_clean.lower()
                    if "clearkey" in low_val:
                        pending_license_type = "clearkey"
                    elif "widevine" in low_val:
                        pending_license_type = "widevine"
                    else:
                        pending_license_type = low_val
                elif k_low == "inputstream.adaptive.license_key":
                    ck, lic_url = _parse_license_key(v_clean)
                    if ck:
                        pending_clear_keys.update(ck)
                        if not pending_license_type:
                            pending_license_type = "clearkey"
                    if lic_url:
                        pending_license_url = lic_url
                elif k_low == "inputstream.adaptive.stream_headers":
                    for part in v_clean.split("&"):
                        if "=" in part:
                            hk, hv = part.split("=", 1)
                            pending_headers[unquote(hk).strip()] = unquote(hv).strip()
            continue

        if line.startswith("#"):
            continue

        # Dong URL stream (ho tro HTTP/HTTPS/UDP/RTP/RTSP/RTMP)
        stream_url = _clean_url(line)
        if not stream_url.lower().startswith(_SUPPORTED_SCHEMES):
            continue

        name = pending_name or f"Kenh {len(channels) + 1}"
        logo = _clean_url(pending_attrs.get("tvg-logo", ""))
        group = pending_attrs.get("group-title", "").strip() or "Chua phan loai"
        chno = pending_attrs.get("tvg-chno", "").strip()
        tvg_id = pending_attrs.get("tvg-id", "").strip()
        tvg_name = pending_attrs.get("tvg-name", "").strip()
        tvg_shift = pending_attrs.get("tvg-shift", "").strip()

        raw_id = f"{len(channels)}:{chno}:{name}:{stream_url}"
        cid = hashlib.sha1(raw_id.encode("utf-8")).hexdigest()[:12]

        channels.append(
            Channel(
                id=cid,
                name=name,
                url=stream_url,
                chno=chno,
                tvg_id=tvg_id,
                tvg_name=tvg_name,
                logo=logo,
                group=group,
                tvg_shift=tvg_shift,
                stream_type=_detect_stream_type(stream_url),
                license_type=pending_license_type,
                clear_keys=dict(pending_clear_keys),
                license_url=pending_license_url,
                headers=dict(pending_headers),
            )
        )
        reset_pending()

    return channels
