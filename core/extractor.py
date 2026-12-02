"""
AquaMusic Online Extractor.
Innertube direct search and yt-dlp metadata/stream URL extraction.
"""

import os
import re
import shutil
import time
import threading
from concurrent.futures import ThreadPoolExecutor
import requests
import yt_dlp
from core.cookies import get_cookie_file

# ── Caches ──────────────────────────────────────────────────────────────────
_url_cache: dict[str, dict] = {}
_URL_CACHE_TTL = 900  # 15 minutes

_search_cache: dict[str, dict] = {}
_SEARCH_CACHE_TTL = 300  # 5 minutes

_cache_lock = threading.Lock()

# ── Thread pool for background extraction ───────────────────────────────────
_executor = ThreadPoolExecutor(max_workers=8, thread_name_prefix="aquamusic-extract")

# ── Persistent HTTP session for Innertube API ──────────────────────────────
_http_session = requests.Session()
_http_session.headers.update({
    "User-Agent": "Mozilla/5.0 (X11; Linux x86_64; rv:128.0) Gecko/20100101 Firefox/128.0",
    "Accept-Language": "en-US,en;q=0.9",
})


def _is_url(query: str) -> bool:
    """Check if input is a web URL."""
    return bool(re.match(r"^https?://", query.strip(), re.IGNORECASE))


def _is_playlist_url(url: str) -> bool:
    """Check if URL represents a playlist."""
    return bool(re.search(r"(?:list=|\/playlist\b)", url, re.IGNORECASE))


def _extract_video_id_from_url(url: str) -> str | None:
    """Extract YouTube video ID from various URL formats."""
    patterns = [
        r"(?:v=|\/watch\?v=|\/embed\/|\/v\/|youtu\.be\/|\/shorts\/)([a-zA-Z0-9_-]{11})",
        r"^([a-zA-Z0-9_-]{11})$",
    ]
    for p in patterns:
        m = re.search(p, url.strip())
        if m:
            return m.group(1)
    return None


def get_bundled_bin_dir() -> str | None:
    """Return bundled <APP_DIR>/bin directory if it exists."""
    app_root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    bin_dir = os.path.join(app_root, "bin")
    return bin_dir if os.path.isdir(bin_dir) else None


def ensure_bundled_runtime_paths():
    """Prepend bundled bin directory to PATH once if present."""
    bin_dir = get_bundled_bin_dir()
    if bin_dir:
        current = os.environ.get("PATH", "")
        parts = current.split(os.pathsep) if current else []
        if bin_dir not in parts:
            os.environ["PATH"] = f"{bin_dir}{os.pathsep}{current}" if current else bin_dir


def get_ffmpeg_location() -> str | None:
    """Return directory containing ffmpeg/ffprobe, preferring bundled bin/."""
    ensure_bundled_runtime_paths()
    bin_dir = get_bundled_bin_dir()
    if bin_dir and os.path.isfile(os.path.join(bin_dir, "ffmpeg")):
        return bin_dir
    sys_ffmpeg = shutil.which("ffmpeg")
    return os.path.dirname(sys_ffmpeg) if sys_ffmpeg else None


def _detect_js_runtimes() -> dict:
    """Detect installed JS runtimes for yt-dlp EJS challenge solving."""
    ensure_bundled_runtime_paths()
    bin_dir = get_bundled_bin_dir()
    runtimes = {}
    for name, bins in (("deno", ("deno",)), ("node", ("node", "nodejs")), ("quickjs", ("qjs", "quickjs"))):
        for bin_name in bins:
            if bin_dir:
                bundled = os.path.join(bin_dir, bin_name)
                if os.path.isfile(bundled) and os.access(bundled, os.X_OK):
                    runtimes[name] = {"path": bundled}
                    break
            path = shutil.which(bin_name)
            if path:
                runtimes[name] = {"path": path}
                break
    return runtimes


def build_ydl_opts(use_cookies: bool = False, extra_opts: dict | None = None) -> dict:
    """
    Build resilient yt-dlp options.
    Uses yt-dlp's adaptive default player_client selection and tries cookieless
    extraction before falling back to Firefox cookies.
    """
    opts = {
        "quiet": True,
        "no_warnings": True,
        "socket_timeout": 15,
        "http_chunk_size": 10485760,
        "concurrent_fragment_downloads": 4,
    }
    js_runtimes = _detect_js_runtimes()
    if js_runtimes:
        opts["js_runtimes"] = js_runtimes
        opts["remote_components"] = ["ejs:github"]

    if use_cookies:
        cookie_file = get_cookie_file()
        if cookie_file:
            opts["cookiefile"] = cookie_file

    if extra_opts:
        opts.update(extra_opts)
    return opts


def _base_opts(use_cookies: bool = False) -> dict:
    """Backwards-compatible alias for build_ydl_opts."""
    return build_ydl_opts(use_cookies=use_cookies)


def extract_info_resilient(
    urls: str | list[str],
    base_opts: dict,
    download: bool = False,
    require_audio_stream: bool = False,
) -> dict | None:
    """
    Run yt-dlp extract_info with automatic fallback across cookieless default clients,
    Firefox cookies (for age-restricted/auth-gated tracks), and explicit client fallbacks.
    """
    url_list = [urls] if isinstance(urls, str) else [u for u in urls if u]
    cookie_file = get_cookie_file()

    attempts: list[dict] = []
    no_cookie_opts = dict(base_opts)
    no_cookie_opts.pop("cookiefile", None)

    # 1. Fast cookieless visionos client (avoids ~7s EJS solver overhead)
    fast_opts = dict(no_cookie_opts)
    fast_opts.pop("remote_components", None)
    fast_ext_args = dict(fast_opts.get("extractor_args") or {})
    fast_yt_args = dict(fast_ext_args.get("youtube") or {})
    fast_yt_args["player_client"] = ["visionos"]
    fast_ext_args["youtube"] = fast_yt_args
    fast_opts["extractor_args"] = fast_ext_args
    attempts.append(fast_opts)

    # 2. Cookieless with yt-dlp's adaptive default clients (avoids logged-in SABR blocks)
    attempts.append(no_cookie_opts)

    # 3. Fallback with Firefox cookies if available (for age-restricted/auth-gated tracks)
    if cookie_file:
        with_cookie_opts = dict(no_cookie_opts)
        with_cookie_opts["cookiefile"] = cookie_file
        attempts.append(with_cookie_opts)

    # 4. Last-resort client fallback without cookies
    client_fallback_opts = dict(no_cookie_opts)
    ext_args = dict(client_fallback_opts.get("extractor_args") or {})
    yt_args = dict(ext_args.get("youtube") or {})
    yt_args["player_client"] = ["tv", "web"]
    ext_args["youtube"] = yt_args
    client_fallback_opts["extractor_args"] = ext_args
    attempts.append(client_fallback_opts)

    last_err = None
    for attempt_opts in attempts:
        for url in url_list:
            try:
                with yt_dlp.YoutubeDL(attempt_opts) as ydl:
                    info = ydl.extract_info(url, download=download)
                if not info:
                    continue
                if require_audio_stream and not info.get("url") and not info.get("formats"):
                    continue
                return info
            except Exception as err:
                last_err = err

    if last_err is not None:
        raise last_err
    return None



def _format_duration(seconds: int | float | None) -> str:
    """Format seconds into MM:SS or HH:MM:SS."""
    if not seconds:
        return "0:00"
    seconds = int(seconds)
    if seconds >= 3600:
        h = seconds // 3600
        m = (seconds % 3600) // 60
        s = seconds % 60
        return f"{h}:{m:02d}:{s:02d}"
    m = seconds // 60
    s = seconds % 60
    return f"{m}:{s:02d}"


def _parse_duration_str(text: str) -> tuple[int, str]:
    """Parse duration string like '3:45' or '1:12:05' into (seconds, string)."""
    if not text:
        return 0, "0:00"
    parts = text.strip().split(":")
    try:
        if len(parts) == 2:
            s = int(parts[0]) * 60 + int(parts[1])
        elif len(parts) == 3:
            s = int(parts[0]) * 3600 + int(parts[1]) * 60 + int(parts[2])
        else:
            s = int(parts[0])
        return s, text.strip()
    except Exception:
        return 0, text.strip()


def _extract_track_info(entry: dict) -> dict:
    """Normalize a yt-dlp info dict into our track format."""
    video_id = entry.get("id", "")
    thumbnail = entry.get("thumbnail", "")

    thumbnails = entry.get("thumbnails", [])
    if thumbnails:
        for t in reversed(thumbnails):
            if t.get("url"):
                thumbnail = t["url"]
                break

    if not thumbnail and video_id:
        thumbnail = f"https://i.ytimg.com/vi/{video_id}/hqdefault.jpg"

    return {
        "id": video_id,
        "title": entry.get("title") or "Unknown Title",
        "artist": entry.get("artist") or entry.get("uploader") or entry.get("channel") or "Unknown Artist",
        "album": entry.get("album", ""),
        "duration": entry.get("duration", 0),
        "duration_str": _format_duration(entry.get("duration")),
        "duration_fmt": _format_duration(entry.get("duration")),
        "thumbnail": thumbnail,
        "url": f"https://music.youtube.com/watch?v={video_id}" if video_id else "",
        "webpage_url": entry.get("webpage_url", f"https://www.youtube.com/watch?v={video_id}"),
        "is_online": True,
    }


def _search_innertube(query: str, max_results: int = 15) -> list[dict]:
    """
    Direct Innertube JSON search (fast, ~1-2s).
    """
    url = "https://www.youtube.com/youtubei/v1/search"
    payload = {
        "context": {
            "client": {
                "clientName": "WEB",
                "clientVersion": "2.20240101.00.00",
                "hl": "en",
                "gl": "US",
            }
        },
        "query": query,
    }

    resp = _http_session.post(url, json=payload, timeout=10)
    resp.raise_for_status()
    data = resp.json()

    results = []
    contents = (
        data.get("contents", {})
        .get("twoColumnSearchResultsRenderer", {})
        .get("primaryContents", {})
        .get("sectionListRenderer", {})
        .get("contents", [])
    )

    for sec in contents:
        items = sec.get("itemSectionRenderer", {}).get("contents", [])
        for it in items:
            vr = it.get("videoRenderer")
            if not vr:
                continue

            vid = vr.get("videoId")
            if not vid:
                continue

            title_runs = vr.get("title", {}).get("runs", [])
            title = "".join(run.get("text", "") for run in title_runs) or "Unknown Title"

            owner_runs = vr.get("ownerText", {}).get("runs", [])
            artist = "".join(run.get("text", "") for run in owner_runs) or "Unknown Artist"

            length_text = vr.get("lengthText", {}).get("simpleText", "")
            duration_sec, duration_str = _parse_duration_str(length_text)

            thumbs = vr.get("thumbnail", {}).get("thumbnails", [])
            thumb = thumbs[-1].get("url") if thumbs else f"https://i.ytimg.com/vi/{vid}/hqdefault.jpg"

            results.append({
                "id": vid,
                "title": title,
                "artist": artist,
                "album": "",
                "duration": duration_sec,
                "duration_str": duration_str,
                "duration_fmt": duration_str,
                "thumbnail": thumb,
                "url": f"https://music.youtube.com/watch?v={vid}",
                "webpage_url": f"https://www.youtube.com/watch?v={vid}",
                "is_online": True,
            })

            if len(results) >= max_results:
                break
        if len(results) >= max_results:
            break

    return results


def search(query: str, max_results: int = 15) -> dict:
    """
    Unified search entry point for text queries or YouTube URLs.
    Detects playlists, single tracks, and combined video+playlist links.
    """
    query = query.strip()
    if not query:
        return {"type": "search", "query": "", "results": []}

    if _is_url(query):
        video_id = _extract_video_id_from_url(query)
        is_pl = _is_playlist_url(query)

        if is_pl:
            playlist_data = get_playlist_info(query)
            if video_id:
                try:
                    single_track = get_track_info(video_id)
                    if single_track:
                        playlist_data["single_track"] = single_track
                except Exception:
                    pass

            if playlist_data.get("results"):
                return playlist_data

            # Fallback if playlist extraction returned empty (e.g. YouTube mix) but video_id exists
            if video_id:
                track = get_track_info(video_id)
                if track:
                    return {"type": "track", "query": query, "results": [track]}
            return playlist_data
        else:
            track = get_track_info_by_url(query)
            if track:
                return {"type": "track", "query": query, "results": [track]}
            return {"type": "track", "query": query, "results": []}
    else:
        return search_text(query, max_results)


def search_text(query: str, max_results: int = 15) -> dict:
    """
    Search YouTube by text query with caching.
    Uses Innertube first, falls back to yt-dlp flat search.
    """
    cache_key = f"{query.lower()}:{max_results}"

    with _cache_lock:
        if cache_key in _search_cache:
            cached = _search_cache[cache_key]
            if (time.time() - cached["_cached_at"]) < _SEARCH_CACHE_TTL:
                return cached["data"]

    # 1. Direct Innertube search
    try:
        results = _search_innertube(query, max_results=max_results)
        if results:
            result = {"type": "search", "query": query, "results": results}
            with _cache_lock:
                _search_cache[cache_key] = {"data": result, "_cached_at": time.time()}
            # Pre-warm top 5 search results in background thread for instant playback
            for r in results[:5]:
                vid = r.get("id")
                if vid:
                    _executor.submit(get_stream_url, vid)
            return result
    except Exception as e:
        print(f"[Extractor] Innertube search fallback: {e}")

    # 2. Fallback to lightweight yt-dlp flat search
    try:
        opts = {
            "quiet": True,
            "no_warnings": True,
            "extract_flat": True,
            "skip_download": True,
            "ignoreerrors": True,
            "socket_timeout": 10,
        }
        with yt_dlp.YoutubeDL(opts) as ydl:
            info = ydl.extract_info(f"ytsearch{max_results}:{query}", download=False)

        results = []
        if info and "entries" in info:
            for entry in info["entries"]:
                if entry:
                    results.append(_extract_track_info(entry))

        result = {"type": "search", "query": query, "results": results}
        with _cache_lock:
            _search_cache[cache_key] = {"data": result, "_cached_at": time.time()}
        return result
    except Exception as e:
        print(f"[Extractor] yt-dlp search error: {e}")
        return {"type": "search", "query": query, "results": [], "error": str(e)}


def get_track_info_by_url(url: str) -> dict | None:
    """Extract metadata for a single track from its URL."""
    video_id = _extract_video_id_from_url(url)
    if video_id:
        return get_track_info(video_id)

    opts = build_ydl_opts(extra_opts={"format": "bestaudio/best"})
    try:
        info = extract_info_resilient(url, opts, download=False)
        if info:
            return _extract_track_info(info)
    except Exception as e:
        print(f"[Extractor] Track info error for {url}: {e}")
    return None


def get_track_info(video_id: str) -> dict | None:
    """Extract metadata for a single track by video ID."""
    now = time.time()
    with _cache_lock:
        if video_id in _url_cache:
            cached = _url_cache[video_id]
            if (now - cached["_cached_at"]) < _URL_CACHE_TTL:
                return {
                    "id": video_id,
                    "title": cached.get("title", "Unknown Title"),
                    "artist": cached.get("artist", "Unknown Artist"),
                    "album": cached.get("album", ""),
                    "duration": cached.get("duration", 0),
                    "duration_str": _format_duration(cached.get("duration", 0)),
                    "duration_fmt": _format_duration(cached.get("duration", 0)),
                    "thumbnail": cached.get("thumbnail", f"https://i.ytimg.com/vi/{video_id}/hqdefault.jpg"),
                    "url": f"https://music.youtube.com/watch?v={video_id}",
                    "webpage_url": f"https://www.youtube.com/watch?v={video_id}",
                    "is_online": True,
                }

    opts = build_ydl_opts(extra_opts={"format": "ba[ext=m4a]/ba[ext=webm]/bestaudio/ba/b/best"})
    try:
        info = extract_info_resilient(
            [
                f"https://music.youtube.com/watch?v={video_id}",
                f"https://www.youtube.com/watch?v={video_id}",
            ],
            opts,
            download=False,
        )
        if info:
            return _extract_track_info(info)
    except Exception as e:
        print(f"[Extractor] Track info error for {video_id}: {e}")
    return None


def invalidate_stream_url(video_id: str):
    """Invalidate cached stream URL so fresh ones are requested on error."""
    with _cache_lock:
        _url_cache.pop(video_id, None)


def _pick_progressive_audio_format(formats: list[dict]) -> dict | None:
    """Select the best direct progressive audio format (preferring HTTPS M4A/WebM <=170kbps)."""
    if not formats:
        return None

    def _is_progressive(fmt: dict) -> bool:
        proto = str(fmt.get("protocol") or "").lower()
        return proto.startswith("http") and "m3u8" not in proto

    audio_only = [
        f for f in formats
        if f.get("url") and f.get("acodec") != "none" and f.get("vcodec") in (None, "none")
    ]
    with_audio = [f for f in formats if f.get("url") and f.get("acodec") != "none"]

    pools = (
        [f for f in audio_only if _is_progressive(f)],
        audio_only,
        [f for f in with_audio if _is_progressive(f)],
        with_audio,
    )
    for pool in pools:
        if not pool:
            continue
        pool.sort(key=lambda f: (f.get("ext") == "m4a", f.get("abr") or 0), reverse=True)
        return next((f for f in pool if (f.get("abr") or 0) <= 170), pool[0])
    return None


def get_stream_url(video_id: str, force_refresh: bool = False) -> dict | None:
    """
    Get direct audio stream URL optimized for instant playback.
    Prefers progressive HTTPS audio (format 140 M4A or 251 Opus) for direct streaming.
    Caches results for _URL_CACHE_TTL.
    """
    now = time.time()

    if not force_refresh:
        with _cache_lock:
            if video_id in _url_cache:
                cached = _url_cache[video_id]
                if (now - cached["_cached_at"]) < _URL_CACHE_TTL:
                    return cached

    opts = build_ydl_opts(
        extra_opts={
            "format": (
                "ba[protocol^=http][ext=m4a]/ba[protocol^=http][ext=webm]/"
                "ba[protocol^=http][abr<=170]/ba[protocol^=http]/"
                "ba[ext=m4a]/ba[ext=webm]/bestaudio[abr<=160]/bestaudio/ba/b/best"
            )
        }
    )

    try:
        info = extract_info_resilient(
            [
                f"https://www.youtube.com/watch?v={video_id}",
                f"https://music.youtube.com/watch?v={video_id}",
            ],
            opts,
            download=False,
            require_audio_stream=True,
        )

        if not info:
            return None

        stream_url = info.get("url")
        ext = info.get("ext", "webm")
        filesize = info.get("filesize") or info.get("filesize_approx")
        abr = info.get("abr")
        http_headers = dict(info.get("http_headers") or {})

        # Prefer progressive HTTP/HTTPS over m3u8 if yt-dlp picked a manifest URL
        proto = str(info.get("protocol") or "").lower()
        if (not stream_url or "m3u8" in proto) and info.get("formats"):
            candidate = _pick_progressive_audio_format(info["formats"])
            if candidate and candidate.get("url"):
                stream_url = candidate["url"]
                ext = candidate.get("ext", "webm")
                filesize = candidate.get("filesize") or candidate.get("filesize_approx")
                abr = candidate.get("abr")
                if candidate.get("http_headers"):
                    http_headers = dict(candidate["http_headers"])

        if not stream_url:
            return None

        thumb = info.get("thumbnail", "")
        if not thumb and info.get("thumbnails"):
            thumb = info["thumbnails"][-1].get("url", "")
        if not thumb:
            thumb = f"https://i.ytimg.com/vi/{video_id}/hqdefault.jpg"

        result = {
            "id": video_id,
            "url": stream_url,
            "ext": ext,
            "filesize": filesize,
            "abr": abr,
            "http_headers": http_headers,
            "duration": info.get("duration"),
            "title": info.get("title", ""),
            "artist": info.get("artist") or info.get("uploader") or "",
            "album": info.get("album", ""),
            "thumbnail": thumb,
            "_cached_at": now,
        }

        with _cache_lock:
            _url_cache[video_id] = result
        return result

    except Exception as e:
        print(f"[Extractor] Stream URL error for {video_id}: {e}")
        return None



def get_playlist_info(url: str) -> dict:
    """Extract playlist metadata and track list."""
    opts = build_ydl_opts(
        extra_opts={
            "extract_flat": "in_playlist",
            "ignoreerrors": True,
        }
    )

    try:
        info = extract_info_resilient(url, opts, download=False)

        if not info:
            return {"type": "playlist", "query": url, "results": []}

        playlist_title = info.get("title") or "Unknown Playlist"
        playlist_id = info.get("id", "")

        results = []
        if "entries" in info:
            for i, entry in enumerate(info["entries"]):
                if entry:
                    vid = entry.get("id", "")
                    track = {
                        "id": vid,
                        "title": entry.get("title") or "Unknown Title",
                        "artist": entry.get("uploader") or entry.get("channel") or "Unknown Artist",
                        "album": entry.get("album", ""),
                        "duration": entry.get("duration", 0),
                        "duration_str": _format_duration(entry.get("duration")),
                        "duration_fmt": _format_duration(entry.get("duration")),
                        "thumbnail": entry.get("thumbnail") or (f"https://i.ytimg.com/vi/{vid}/hqdefault.jpg" if vid else ""),
                        "url": entry.get("url", f"https://music.youtube.com/watch?v={vid}"),
                        "webpage_url": entry.get("webpage_url", ""),
                        "playlist_index": i + 1,
                        "is_online": True,
                    }
                    results.append(track)

        return {
            "type": "playlist",
            "query": url,
            "results": results,
            "playlist_title": playlist_title,
            "playlist_id": playlist_id,
            "total_tracks": len(results),
        }

    except Exception as e:
        print(f"[Extractor] Playlist error: {e}")
        return {
            "type": "playlist",
            "query": url,
            "results": [],
            "error": str(e),
        }


def submit(fn, *args, **kwargs):
    """Submit a task to the background thread pool."""
    return _executor.submit(fn, *args, **kwargs)

