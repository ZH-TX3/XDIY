#!/usr/bin/env python3
# -*- coding: utf-8 -*-
# Probe TVBox builtin sources (stdlib only, Python 3.10+)
# Run: uv run tools/probe_sources.py [--in ...] [--out ...] [--report [path]] [--timeout 15] [--workers 8]
from __future__ import annotations

import argparse
import base64
import concurrent.futures as cf
import io
import json
import re
import socket
import ssl
import sys
import time
import urllib.error
import urllib.request
import zipfile
from datetime import datetime
from pathlib import Path
from urllib.parse import quote, urljoin, urlsplit, urlunsplit

UA = "okhttp/4.12.0"
MAX_BODY = 4 * 1024 * 1024
MAX_JAR = 6 * 1024 * 1024
JPEG_MAGIC = b"\xff\xd8\xff"
PNG_MAGIC = b"\x89PNG\r\n\x1a\n"
IMG_EXT = (".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp")
GUARD_MARKERS = (b"BaseSpiderGuard", b"Lcom/github/catvod/spider/DexNative;")
KIND_ORDER = {"json": 0, "json_comments": 1, "multi": 2, "image": 3, "html": 4, "dead": 5}
DEFAULT_IN = "app/src/main/assets/builtin_sources.json"


# ---------- URL / HTTP ----------

def to_ascii_url(url: str) -> str:
    url = url.strip()
    if "://" not in url:
        url = "http://" + url
    parts = urlsplit(url)
    host = parts.hostname or ""
    try:
        host_ascii = host.encode("idna").decode("ascii")
    except Exception:
        host_ascii = host
    netloc = host_ascii
    try:
        if parts.port:
            netloc += f":{parts.port}"
    except ValueError:
        pass
    if parts.username:
        userinfo = quote(parts.username)
        if parts.password:
            userinfo += ":" + quote(parts.password)
        netloc = userinfo + "@" + netloc
    path = quote(parts.path or "/", safe="/%:@!$&'()*+,;=-._~")
    query = quote(parts.query, safe="=&%/:?@!$'()*+,;-._~")
    return urlunsplit((parts.scheme, netloc, path, query, ""))


def _err_note(exc: BaseException) -> str:
    if isinstance(exc, (socket.timeout, TimeoutError)):
        return "超时"
    if isinstance(exc, socket.gaierror):
        return "DNS 失败"
    if isinstance(exc, ssl.SSLError):
        return "SSL 失败"
    if isinstance(exc, urllib.error.URLError):
        reason = exc.reason
        if isinstance(reason, (socket.timeout, TimeoutError)):
            return "超时"
        if isinstance(reason, socket.gaierror):
            return "DNS 失败"
        if isinstance(reason, ssl.SSLError):
            return "SSL 失败"
        return "连接失败:" + str(reason)[:60]
    return "连接失败:" + str(exc)[:60]


def http_get(url: str, timeout: float):
    """-> (http_code, content_type, body, latency_ms, err_note)"""
    req = urllib.request.Request(
        url,
        headers={
            "User-Agent": UA,
            "Accept": "*/*",
            "Accept-Encoding": "identity",
            "Connection": "close",
        },
    )
    ctx = ssl._create_unverified_context()
    t0 = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=timeout, context=ctx) as resp:
            body = resp.read(MAX_BODY)
            ms = int((time.perf_counter() - t0) * 1000)
            return resp.status, resp.headers.get("Content-Type", ""), body, ms, None
    except urllib.error.HTTPError as e:
        ms = int((time.perf_counter() - t0) * 1000)
        ctype = e.headers.get("Content-Type", "") if e.headers else ""
        return e.code, ctype, b"", ms, None
    except BaseException as e:  # noqa: BLE001 - urllib raises a zoo
        ms = int((time.perf_counter() - t0) * 1000)
        return 0, "", b"", ms, _err_note(e)


# ---------- JSON / config parsing ----------

def strip_json_comments(text: str) -> str:
    out: list[str] = []
    i, n = 0, len(text)
    in_str = esc = False
    while i < n:
        c = text[i]
        if in_str:
            out.append(c)
            if esc:
                esc = False
            elif c == "\\":
                esc = True
            elif c == '"':
                in_str = False
            i += 1
            continue
        if c == '"':
            in_str = True
            out.append(c)
            i += 1
        elif c == "/" and i + 1 < n and text[i + 1] == "/":
            while i < n and text[i] not in "\r\n":
                i += 1
        elif c == "/" and i + 1 < n and text[i + 1] == "*":
            i += 2
            while i + 1 < n and not (text[i] == "*" and text[i + 1] == "/"):
                i += 1
            i += 2
        else:
            out.append(c)
            i += 1
    s = "".join(out)
    return re.sub(r",(\s*[}\]])", r"\1", s)


def decode_text(b: bytes) -> str:
    for enc in ("utf-8-sig", "utf-8", "gb18030"):
        try:
            return b.decode(enc)
        except UnicodeDecodeError:
            continue
    return b.decode("utf-8", errors="replace")


def _snippet(b: bytes, limit: int = 200) -> str:
    s = re.sub(r"\s+", " ", decode_text(b[:limit])).strip()
    return s[:160]


def _raw_decode(cand: str):
    """-> (obj, trailing). raw_decode ignores junk after the JSON value (ad injects etc.)"""
    try:
        obj, end = json.JSONDecoder().raw_decode(cand)
        return obj, bool(cand[end:].strip())
    except Exception:
        return None, False


def try_parse_json(text: str):
    """-> (obj, had_comments, trailing_garbage)"""
    t = text.lstrip("﻿ \t\r\n")
    cand = t
    if not cand.startswith(("{", "[")):
        m = re.search(r"[{\[]", t)
        last = max(t.rfind("}"), t.rfind("]"))
        if m and last > m.start():
            cand = t[m.start():last + 1]
        elif m:
            cand = t[m.start():]
    obj, trailing = _raw_decode(cand)
    if obj is not None:
        return obj, False, trailing
    stripped = strip_json_comments(cand)
    obj, trailing = _raw_decode(stripped)
    if obj is not None:
        return obj, True, trailing
    last = max(stripped.rfind("}"), stripped.rfind("]"))
    if last > 0:
        obj, _ = _raw_decode(stripped[:last + 1])
        if obj is not None:
            return obj, True, True
    return None, False, False


def analyze_config(obj):
    """-> (kind, sites, count, direct, spider) or None
    direct = sites with type 0/1 (no spider jar needed)"""
    if isinstance(obj, dict):
        spider = obj.get("spider") if isinstance(obj.get("spider"), str) else None
        sites = obj.get("sites")
        if isinstance(sites, list):
            direct = sum(
                1 for s in sites
                if isinstance(s, dict) and str(s.get("type", "")).strip() in ("0", "1")
            )
            return "json", len(sites), 0, direct, spider
        urls = obj.get("urls")
        if isinstance(urls, list):
            return "multi", 0, len(urls), 0, spider
        if "storeHouse" in obj:
            sh = obj["storeHouse"]
            if isinstance(sh, str):
                n = len([u for u in re.split(r"[\s,;]+", sh) if u.strip()])
            elif isinstance(sh, list):
                n = len(sh)
            else:
                n = 0
            return "multi", 0, n, 0, spider
    if isinstance(obj, list) and obj and isinstance(obj[0], dict) and ("url" in obj[0] or "api" in obj[0]):
        return "multi", 0, len(obj), 0, None
    return None


def parse_image_config(body: bytes):
    runs = sorted(set(re.findall(rb"[A-Za-z0-9+/]{120,}={0,2}", body)), key=len, reverse=True)
    for run in runs[:5]:
        s = run.decode("ascii")
        s += "=" * (-len(s) % 4)
        try:
            raw = base64.b64decode(s, validate=False)
        except Exception:
            continue
        obj, _, _ = try_parse_json(decode_text(raw))
        if isinstance(obj, dict):
            return obj
    return None


def classify(body: bytes, ctype: str) -> dict:
    ctype_l = (ctype or "").lower()
    if body.startswith(JPEG_MAGIC) or body.startswith(PNG_MAGIC) or ctype_l.startswith("image/"):
        obj = parse_image_config(body)
        if obj is None:
            return {"kind": "image", "sites": 0, "count": 0, "direct": 0, "spider": None, "note": "图片源，未能解出配置"}
        info = analyze_config(obj) or ("image", 0, 0, 0, None)
        sites, count, direct, spider = info[1], info[2], info[3], info[4]
        note = "图片 base64"
        if sites:
            note += f"，sites={sites}"
        elif count:
            note += f"，urls={count}"
        return {"kind": "image", "sites": sites, "count": count, "direct": direct, "spider": spider, "note": note}

    if not body:
        return {"kind": "dead", "sites": 0, "count": 0, "direct": 0, "spider": None, "note": "空响应"}

    text = decode_text(body)
    obj, commented, trailing = try_parse_json(text)
    if obj is not None:
        info = analyze_config(obj)
        if info:
            kind, sites, count, direct, spider = info
            if kind == "json":
                if commented:
                    kind = "json_comments"
                    note = f"有 // 注释，sites={sites}"
                else:
                    note = f"sites={sites}"
            else:
                key = "urls" if isinstance(obj, dict) and "urls" in obj else (
                    "storeHouse" if isinstance(obj, dict) and "storeHouse" in obj else "items"
                )
                note = f"{key}={count}"
                if commented:
                    note = "有注释，" + note
            if trailing:
                note += "，尾部有杂数据"
            return {"kind": kind, "sites": sites, "count": count, "direct": direct, "spider": spider, "note": note}
        note = "JSON 但不是配置（无 sites/urls）"
        kind = "json_comments" if commented else "json"
        return {"kind": kind, "sites": 0, "count": 0, "direct": 0, "spider": None, "note": note}

    low = text[:4096].lower()
    if "<html" in low or "<!doctype" in low or "<head" in low or "<body" in low:
        links = re.findall(r"https?://[^\s\"'<>]+", text)
        json_links = [l for l in links if re.search(r"\.(json|txt)(\?|$)", l, re.I)]
        note = "落地页不是配置"
        if json_links:
            note += f"，页内链接:{json_links[0][:80]}"
        return {"kind": "html", "sites": 0, "count": 0, "direct": 0, "spider": None, "note": note}

    return {"kind": "dead", "sites": 0, "count": 0, "direct": 0, "spider": None,
            "note": "非 JSON/图片内容:" + _snippet(body)}


# ---------- spider jar (guard) inspection ----------

def _looks_image(head: bytes) -> bool:
    if head.startswith((JPEG_MAGIC, PNG_MAGIC, b"GIF87a", b"GIF89a")):
        return True
    return head.startswith(b"RIFF") and head[8:12] == b"WEBP"


def _url_join(base: str, rel: str) -> str:
    """urljoin that survives proxy bases like https://gh-proxy.org/https://host/x.json"""
    if "://" in rel:
        return rel
    parts = urlsplit(base)
    path = parts.path
    if path.find("://") > 0:
        nested = urljoin(path[1:], rel)
        return urlunsplit((parts.scheme, parts.netloc, "/" + nested, "", ""))
    return urljoin(base, rel)


def resolve_spider(base_url: str, raw) -> tuple[str | None, bool]:
    """Strip ;md5;... suffix, resolve relative to config URL. -> (url, img_hint)"""
    if not isinstance(raw, str):
        return None, False
    s = raw.strip()
    img_hint = False
    if s.lower().startswith("img+"):
        s = s[4:]
        img_hint = True
    s = s.split(";", 1)[0].strip()
    if not s:
        return None, img_hint
    url = _url_join(base_url, s)
    if "://" not in url:
        return None, img_hint
    return url, img_hint


def _zip_guard(blob: bytes) -> bool | None:
    """True=guarded, False=clean, None=not a readable zip."""
    try:
        zf = zipfile.ZipFile(io.BytesIO(blob))
    except Exception:
        return None
    guard = False
    try:
        for info in zf.infolist():
            name = info.filename.lower()
            if name.endswith(".guard"):
                guard = True
                continue
            if name.endswith(".dex") and info.file_size <= 64 * 1024 * 1024:
                try:
                    dex = zf.read(info)
                except Exception:
                    continue
                if any(m in dex for m in GUARD_MARKERS):
                    guard = True
    except Exception:
        return None
    finally:
        try:
            zf.close()
        except Exception:
            pass
    return guard


def scan_jar_guard(data: bytes) -> bool | None:
    """True=guarded, False=clean, None=not a zip/unreadable. Handles prepended bytes."""
    r = _zip_guard(data)
    if r is not None:
        return r
    idx = data.find(b"PK\x03\x04")
    for _ in range(64):
        if idx <= 0:
            break
        r = _zip_guard(data[idx:])
        if r is not None:
            return r
        idx = data.find(b"PK\x03\x04", idx + 4)
    return None


def fetch_spider(url: str, timeout: float, sniff_image: bool = False):
    """Stream into memory only. -> (kind, data, err) kind: 'image'|'jar'|None
    sniff_image=True keeps image bytes (for embedded-jar inspection)."""
    req = urllib.request.Request(
        url,
        headers={
            "User-Agent": UA,
            "Accept": "*/*",
            "Accept-Encoding": "identity",
            "Connection": "close",
        },
    )
    ctx = ssl._create_unverified_context()
    try:
        with urllib.request.urlopen(req, timeout=timeout, context=ctx) as resp:
            ctype = (resp.headers.get("Content-Type") or "").lower()
            clen = resp.headers.get("Content-Length") or ""
            total = int(clen) if clen.isdigit() else None
            head = resp.read(1024)
            is_img = ctype.startswith("image/") or _looks_image(head)
            if is_img and not sniff_image:
                return "image", None, None
            kind = "image" if is_img else "jar"
            if total is not None and total > MAX_JAR:
                return kind, None, "过大"
            data = head + resp.read(MAX_JAR + 1 - len(head))
            if len(data) > MAX_JAR:
                return kind, None, "过大"
            return kind, data, None
    except urllib.error.HTTPError as e:
        return None, None, f"HTTP {e.code}"
    except BaseException as e:  # noqa: BLE001
        return None, None, _err_note(e)


def extract_image_jar(data: bytes) -> bytes | None:
    """Find an embedded zip/jar inside image bytes (raw append or base64)."""
    idx = data.find(b"PK\x03\x04")
    if idx >= 0:
        blob = data[idx:]
        if scan_jar_guard(blob) is not None:
            return blob
    runs = sorted(set(re.findall(rb"[A-Za-z0-9+/]{120,}={0,2}", data)), key=len, reverse=True)
    for run in runs[:8]:
        s = run.decode("ascii")
        s += "=" * (-len(s) % 4)
        try:
            raw = base64.b64decode(s, validate=False)
        except Exception:
            continue
        j = raw.find(b"PK\x03\x04")
        if j > 0:
            raw = raw[j:]
        if scan_jar_guard(raw) is not None:
            return raw
    eoi = data.rfind(b"\xff\xd9")
    if eoi > 0 and len(data) - eoi > 400:
        tail = re.sub(rb"[^A-Za-z0-9+/=]", b"", data[eoi + 2:])
        tail += b"=" * (-len(tail) % 4)
        if len(tail) >= 120:
            try:
                raw = base64.b64decode(tail, validate=False)
                j = raw.find(b"PK\x03\x04")
                if j > 0:
                    raw = raw[j:]
                if scan_jar_guard(raw) is not None:
                    return raw
            except Exception:
                pass
    return None


def check_spider(base_url: str, raw, timeout: float) -> tuple[str | None, bool | None, str]:
    """-> (spider_kind, spider_guard, note_bit)"""
    url, img_hint = resolve_spider(base_url, raw)
    if not url:
        return None, None, "spider 无法解析"
    au = to_ascii_url(url)
    likely_img = img_hint or urlsplit(au).path.lower().endswith(IMG_EXT)
    kind, data, err = fetch_spider(au, timeout, sniff_image=True)
    if data is None:
        if kind == "image" or likely_img:
            if err == "过大":
                return "image", None, "spider 图片过大未判定"
            return "image", None, f"spider 图片拉取失败({err})"
        if err == "过大":
            return "jar", None, "jar 过大未判定"
        return "jar", None, f"spider 拉取失败({err})"
    if kind == "image":
        jar = extract_image_jar(data)
        if jar is None:
            return "image", None, "spider 是图片(无内嵌 jar)"
        guard = scan_jar_guard(jar)
        if guard is True:
            return "image", True, "spider 图片内嵌 jar 加固(guard)"
        if guard is False:
            return "image", False, "spider 图片内嵌 jar 正常"
        return "image", None, "spider 图片内嵌 jar 未判定"
    guard = scan_jar_guard(data)
    if guard is None:
        return "jar", None, "jar 非 zip 未判定"
    return "jar", guard, "jar 加固(guard)" if guard else "jar 正常"


# ---------- probing ----------

def now_iso() -> str:
    return datetime.now().astimezone().isoformat(timespec="seconds")


def _attempt(target: str, via: str, timeout: float) -> dict:
    code, ctype, body, ms, err = http_get(to_ascii_url(target), timeout)
    checked_at = now_iso()
    mirror_used = target if via == "mirror" else None
    if err:
        return {
            "status": "fail", "kind": "dead", "http_code": 0, "size": 0,
            "sites": 0, "count": 0, "direct": 0, "usable": 0,
            "spider_guard": None, "spider_kind": None, "latency_ms": ms,
            "note": err, "via": via, "mirror_used": mirror_used, "checked_at": checked_at,
        }
    if code != 200:
        return {
            "status": "fail", "kind": "dead", "http_code": code, "size": len(body),
            "sites": 0, "count": 0, "direct": 0, "usable": 0,
            "spider_guard": None, "spider_kind": None, "latency_ms": ms,
            "note": f"HTTP {code}", "via": via, "mirror_used": mirror_used, "checked_at": checked_at,
        }
    cls = classify(body, ctype)
    ok = cls["kind"] != "dead"
    note = cls["note"]
    if via == "mirror":
        note = "mirror 命中，" + note
    sites, direct = cls["sites"], cls["direct"]
    sp_kind = sp_guard = None
    if ok and cls.get("spider"):
        sp_kind, sp_guard, bit = check_spider(to_ascii_url(target), cls["spider"], timeout)
        if bit:
            note += "，" + bit
    if cls["kind"] == "multi":
        direct_out = usable = None
    else:
        direct_out = direct
        usable = direct if sp_guard is True else sites
    if sites > 0 and cls["kind"] in ("json", "json_comments", "image"):
        note += f"，直连 {direct}/{sites}"
    return {
        "status": "ok" if ok else "fail",
        "kind": cls["kind"],
        "http_code": code,
        "size": len(body),
        "sites": sites,
        "count": cls["count"],
        "direct": direct_out,
        "usable": usable,
        "spider_guard": sp_guard,
        "spider_kind": sp_kind,
        "latency_ms": ms,
        "note": note,
        "via": via,
        "mirror_used": mirror_used,
        "checked_at": checked_at,
    }


def probe_item(item: dict, timeout: float, retries: int = 1) -> dict:
    url = (item.get("url") or "").strip()
    mirror = (item.get("mirror") or "").strip() or None
    attempts = [(url, "direct")]
    if mirror:
        attempts.append((mirror, "mirror"))

    last = None
    for target, via in attempts:
        if not target:
            continue
        for _ in range(max(0, retries) + 1):
            last = _attempt(target, via, timeout)
            if last["status"] == "ok":
                return last
    assert last is not None
    if mirror and last["via"] == "mirror":
        if last["http_code"] not in (0, 200):
            last["note"] += f"（mirror 也 {last['http_code']}）"
        elif last["http_code"] == 0:
            last["note"] += "（mirror 也失败）"
    return last

# ---------- merging / sorting ----------

def build_entry(orig: dict, res: dict) -> dict:
    kind = res["kind"]
    out: dict = {
        "name": orig.get("name") or orig.get("url", ""),
        "url": orig.get("url", ""),
    }
    if orig.get("mirror"):
        out["mirror"] = orig["mirror"]
    out["kind"] = kind
    if kind == "multi":
        out["count"] = res["count"] or orig.get("count") or 0
    else:
        out["sites"] = res["sites"]
    out["direct_sites"] = res["direct"]
    out["usable_sites"] = res["usable"]
    out["spider_guard"] = res["spider_guard"]
    out["spider_kind"] = res["spider_kind"]
    for k, v in orig.items():
        if k in ("name", "url", "mirror", "kind", "sites", "count", "direct", "direct_sites",
                 "usable_sites", "spider_guard", "spider_kind",
                 "status", "http_code", "latency_ms", "checked_at", "note"):
            continue
        out[k] = v
    out["status"] = res["status"]
    out["http_code"] = res["http_code"]
    out["latency_ms"] = res["latency_ms"]
    out["checked_at"] = res["checked_at"]
    out["note"] = res["note"]
    return out


def report_row(orig: dict, res: dict) -> dict:
    return {
        "name": orig.get("name") or orig.get("url", ""),
        "url": orig.get("url", ""),
        "mirror_url": res.get("mirror_used"),
        "via": res.get("via"),
        "status": res["status"],
        "kind": res["kind"],
        "http_code": res["http_code"],
        "size": res.get("size", 0),
        "sites": res["sites"],
        "count": res["count"],
        "direct_sites": res["direct"],
        "usable_sites": res["usable"],
        "spider_guard": res["spider_guard"],
        "spider_kind": res["spider_kind"],
        "latency_ms": res["latency_ms"],
        "checked_at": res["checked_at"],
        "note": res["note"],
    }


# ---------- main ----------

def resolve_default(path: str, script_dir: Path) -> Path:
    p = Path(path)
    if p.exists():
        return p
    alt = script_dir.parent / path
    return alt if alt.exists() else p


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="Probe TVBox builtin sources")
    ap.add_argument("--in", dest="inp", default=DEFAULT_IN, help="input sources json")
    ap.add_argument("--out", dest="out", default=DEFAULT_IN, help="output sources json")
    ap.add_argument("--report", nargs="?", const="work/sources-report.json", default=None,
                    help="write detailed report json (default path work/sources-report.json)")
    ap.add_argument("--timeout", type=float, default=15.0)
    ap.add_argument("--workers", type=int, default=8)
    ap.add_argument("--retries", type=int, default=1, help="retry failed requests N times")
    ap.add_argument("--keep-dead", action="store_true", help="keep dead entries (default behaviour)")
    ap.add_argument("--drop-dead", action="store_true", help="drop dead entries from --out")
    ap.add_argument("--backup", default=None, help="optional backup path for old --out content")
    args = ap.parse_args(argv)

    script_dir = Path(__file__).resolve().parent
    in_path = resolve_default(args.inp, script_dir)
    out_path = Path(args.out) if Path(args.out).is_absolute() else Path(args.out)
    if not out_path.exists() and not out_path.is_absolute():
        alt = script_dir.parent / out_path
        if alt.parent.exists():
            out_path = alt

    sources = json.loads(in_path.read_text(encoding="utf-8"))
    if not isinstance(sources, list):
        print(f"[error] {in_path} is not a JSON array", file=sys.stderr)
        return 2

    results: list[dict] = [{}] * len(sources)
    t0 = time.perf_counter()
    with cf.ThreadPoolExecutor(max_workers=max(1, args.workers)) as pool:
        futs = {pool.submit(probe_item, item, args.timeout, args.retries): i for i, item in enumerate(sources)}
        for fut in cf.as_completed(futs):
            i = futs[fut]
            try:
                results[i] = fut.result()
            except BaseException as e:  # noqa: BLE001
                results[i] = {
                    "status": "fail", "kind": "dead", "http_code": 0, "size": 0,
                    "sites": 0, "count": 0, "direct": 0, "usable": 0,
                    "spider_guard": None, "spider_kind": None, "latency_ms": 0,
                    "note": f"内部错误:{str(e)[:60]}", "via": "direct", "mirror_used": None,
                    "checked_at": now_iso(),
                }
    elapsed = time.perf_counter() - t0

    entry_by_orig = {i: build_entry(sources[i], results[i]) for i in range(len(sources))}
    sorted_idx = sorted(
        range(len(sources)),
        key=lambda i: (
            0 if results[i]["status"] == "ok" else 1,
            -int(results[i].get("usable", 0) or 0),
            KIND_ORDER.get(results[i]["kind"], 9),
            i,
        ),
    )
    if args.drop_dead and not args.keep_dead:
        sorted_idx = [i for i in sorted_idx if results[i]["status"] == "ok"]
    report = [report_row(sources[i], results[i]) for i in sorted_idx]
    out_entries = [entry_by_orig[i] for i in sorted_idx]

    if args.backup and out_path.exists():
        bp = Path(args.backup)
        bp.parent.mkdir(parents=True, exist_ok=True)
        bp.write_bytes(out_path.read_bytes())

    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(json.dumps(out_entries, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")

    if args.report:
        rp = Path(args.report)
        rp.parent.mkdir(parents=True, exist_ok=True)
        rp.write_text(json.dumps(report, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")

    # verify output
    reloaded = json.loads(out_path.read_text(encoding="utf-8"))
    in_urls = [s.get("url") for s in sources]
    out_urls = [e.get("url") for e in reloaded]
    dropped = [u for u in in_urls if u not in out_urls]
    req_keys = ("name", "url", "kind", "status", "http_code", "latency_ms", "checked_at", "note",
                "direct_sites", "usable_sites", "spider_guard")
    missing = [e for e in reloaded if not all(k in e for k in req_keys)]
    order_ok = all(
        (0 if a["status"] == "ok" else 1, -(a["usable_sites"] or 0), KIND_ORDER.get(a["kind"], 9))
        <= (0 if b["status"] == "ok" else 1, -(b["usable_sites"] or 0), KIND_ORDER.get(b["kind"], 9))
        for a, b in zip(reloaded, reloaded[1:])
    )

    ok_cnt = sum(1 for e in out_entries if e["status"] == "ok")
    fail_cnt = len(out_entries) - ok_cnt
    print(f"probed {len(sources)} sources in {elapsed:.1f}s -> ok={ok_cnt} fail={fail_cnt}"
          + (" (dead dropped)" if args.drop_dead and not args.keep_dead else ""))
    print(f"wrote {out_path}" + (f" | report {args.report}" if args.report else ""))
    print(f"[verify] json=ok entries={len(reloaded)} missing_urls={len(dropped) if not (args.drop_dead and not args.keep_dead) else 'n/a(drop-dead)'} incomplete={len(missing)} order_ok={order_ok}")
    for e in out_entries:
        flag = "OK " if e["status"] == "ok" else "BAD"
        guard = {True: "guard", False: "plain", None: "-"}[e.get("spider_guard")]
        dash = lambda v: "-" if v is None else str(v)
        print(f"  {flag} {e['kind']:<12} sites={dash(e.get('sites')):<4} usable={dash(e.get('usable_sites')):<4} "
              f"direct={dash(e.get('direct_sites')):<4} guard={guard:<5} "
              f"http={e.get('http_code')} {e.get('latency_ms')}ms  {e.get('name')}  | {e.get('note')}")
    return 0


if __name__ == "__main__":
    try:
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
        sys.stderr.reconfigure(encoding="utf-8", errors="replace")
    except Exception:
        pass
    raise SystemExit(main())
