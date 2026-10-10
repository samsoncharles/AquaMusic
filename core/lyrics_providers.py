import re
import base64
import requests
from typing import Optional, Dict, Any, List

class LyricsEngine:
    """
    Multi-tier resilient 4-provider synchronized lyrics waterfall engine.
    Providers:
      1. LRCLIB (Primary high-accuracy synced LRC & plain)
      2. Kugou Music (Massive synced catalog with millisecond timestamps)
      3. NetEase Cloud Music (Extensive synced LRC catalog)
      4. Megalobiz (Community crowd-sourced synchronized LRCs)
    """

    HEADERS = {
        "User-Agent": "Mozilla/5.0 (X11; Linux x86_64; rv:128.0) Gecko/20100101 Firefox/128.0",
        "Accept": "application/json, text/plain, */*",
    }

    @staticmethod
    def _has_cjk(text: str) -> bool:
        """Check if text contains Chinese, Japanese, or Korean characters."""
        if not text:
            return False
        return bool(re.search(r'[\u4e00-\u9fff\u3040-\u30ff\uac00-\ud7af\u1100-\u11ff]', text))

    @staticmethod
    def _normalize_tokens(text: str) -> set:
        """Tokenize text into lowercase alphanumeric words, ignoring common stopwords."""
        if not text:
            return set()
        text = re.sub(r'[\(\)\[\]\{\}\-–—_\.:,;!?\'"\/\\|&]', ' ', text.lower())
        stopwords = {
            'the', 'a', 'an', 'and', 'or', 'in', 'on', 'at', 'to', 'for', 'of', 'with', 'by',
            'from', 'is', 'it', 'na', 'official', 'video', 'audio', 'remix', 'music', 'ai'
        }
        return {w for w in text.split() if len(w) > 1 and w not in stopwords}

    @classmethod
    def is_plausible_match(cls, target_title: str, target_artist: str, cand_title: str, cand_artist: str, target_dur: float = 0.0, cand_dur: float = 0.0) -> bool:
        """
        Validates that a returned lyric candidate plausibly matches the song being played.
        Prevents completely wrong songs (like random K-pop or Chinese tracks for English/African songs)
        from being downloaded.
        """
        t_words = cls._normalize_tokens(target_title)
        c_words = cls._normalize_tokens(cand_title)
        if not t_words or not c_words:
            return False

        # 1. Script/Character set check: If target is Latin/non-CJK, candidate cannot be pure CJK
        if not cls._has_cjk(target_title) and not cls._has_cjk(target_artist):
            if cls._has_cjk(cand_title):
                cand_latin = cls._normalize_tokens(re.sub(r'[\u4e00-\u9fff\u3040-\u30ff\uac00-\ud7af\u1100-\u11ff]', '', cand_title))
                if not (cand_latin & t_words):
                    return False
            if cls._has_cjk(cand_artist) and not (c_words & t_words):
                return False

        # 2. Title word overlap
        common_title = t_words & c_words
        if not common_title:
            return False

        # 3. Duration tolerance: if both durations are known, reject if difference > 12s
        if target_dur > 15 and cand_dur > 15 and abs(target_dur - cand_dur) > 12:
            return False

        # 4. Artist validation
        t_art = cls._normalize_tokens(target_artist)
        c_art = cls._normalize_tokens(cand_artist)
        generic_artists = {'afro', 'afro music', 'various', 'various artists', 'unknown', 'unknown artist', 'top tracks'}
        clean_art = {w for w in t_art if w not in generic_artists}

        if clean_art and c_art:
            art_match = bool(clean_art & c_art)
            if not art_match:
                # If artist didn't match at all, title overlap must be comprehensive (at least 3 words or >= 70%)
                overlap_ratio = len(common_title) / len(t_words)
                if len(common_title) < 3 and overlap_ratio < 0.7:
                    return False

        return True

    @staticmethod
    def clean_title(title: str, artist: str = "") -> str:
        """Strip audio/video noise, AI prefixes, and featured tags for higher search hits."""
        if not title:
            return ""
        t = title
        # Extract title if title has 'AI Music Inspired By Artist - Song' pattern
        m = re.match(r'^(?:AI\s+Music\s+)?(?:Inspired\s+By\s+|Tribute\s+To\s+)?(.*?)\s*[-–—]\s*(.+)$', t, re.IGNORECASE)
        if m:
            if artist.lower() in ('afro music', 'various artists', 'unknown', 'unknown artist', '', 'na') or 'inspired by' in t.lower():
                t = m.group(2).strip()

        t = re.sub(r'\(Official.*?\)|\[Official.*?\]|\(Music Video\)|\(Audio\)|\(Official Audio\)|\[Audio\]|\(Visualizer\)|\(Lyric Video\)|\[Lyric Video\]', '', t, flags=re.IGNORECASE)
        t = re.sub(r'\(ft\..*?\)|\(feat\..*?\)|\[ft\..*?\]|\[feat\..*?\]|ft\..*|feat\..*', '', t, flags=re.IGNORECASE)
        t = re.sub(r'[\(\[\{][^\)\]\}]*$', '', t)
        t = re.sub(r'\s+', ' ', t).strip(' -:;,._')
        return t

    @staticmethod
    def clean_artist(artist: str, title: str = "") -> str:
        """Strip VEVO, generic channel tags, and extract real artist from AI/inspired titles."""
        if not artist or artist.lower() in ('unknown', 'unknown artist', 'various artists', 'na'):
            # Try to extract artist from title if format is 'Artist - Title'
            if ' - ' in title:
                parts = title.split(' - ', 1)
                return re.sub(r'^(?:AI\s+Music\s+)?(?:Inspired\s+By\s+|Tribute\s+To\s+)?', '', parts[0], flags=re.IGNORECASE).strip()
            return ""

        # If title has 'Inspired By Artist - ...' and artist is generic (e.g. Afro Music), extract real artist
        if artist.lower() in ('afro music', 'various', 'channel', 'top tracks') and title:
            m = re.match(r'^(?:AI\s+Music\s+)?(?:Inspired\s+By\s+|Tribute\s+To\s+)?(.*?)\s*[-–—]', title, re.IGNORECASE)
            if m and m.group(1).strip():
                return m.group(1).strip()

        a = re.sub(r'VEVO|Official', '', artist, flags=re.IGNORECASE)
        a = re.sub(r'\s+', ' ', a).strip(' -:;,._')
        return a

    @staticmethod
    def is_synced(content: str) -> bool:
        """Check if lyrics content contains valid LRC timestamps [mm:ss.xx]."""
        if not content:
            return False
        return bool(re.search(r'\[\d{2}:\d{2}(?:\.\d{2,3})?\]', content))

    @staticmethod
    def is_valid_lyrics_content(text: str) -> bool:
        """
        Validates that text contains actual song lyrics and is not just placeholder
        credit or copyright tags (e.g. '[00:00.00-1] 作词 : Mwanaisha Nyange').
        """
        if not text or not text.strip():
            return False
        cleaned_lines = []
        for line in text.splitlines():
            line_no_ts = re.sub(r'\[\d+:\d+(?:\.\d+)?(?:-\d+)?\]', '', line).strip()
            if not line_no_ts:
                continue
            if re.match(r'^(?:ti|ar|al|by|offset|length|re|ve):', line_no_ts, re.IGNORECASE):
                continue
            if re.match(r'^(?:作词|作曲|编曲|词曲|监制|混音|录音|和声|制作人|出品|发行|OP|SP)\s*[:：]', line_no_ts):
                continue
            cleaned_lines.append(line_no_ts)
        return len(cleaned_lines) >= 3

    @staticmethod
    def extract_preview(text: str, max_lines: int = 3) -> str:
        """Extract first few actual lyrics lines for user UI preview."""
        if not text:
            return ""
        lines = []
        for l in text.splitlines():
            clean = re.sub(r'\[\d+:\d+(?:\.\d+)?(?:-\d+)?\]', '', l).strip()
            if clean and not re.match(r'^(?:ti|ar|al|by|offset|length|作词|作曲|编曲):', clean, re.IGNORECASE):
                lines.append(clean)
                if len(lines) >= max_lines:
                    break
        return " / ".join(lines)

    # ── Provider 1: LRCLIB ───────────────────────────────────────────────────
    @classmethod
    def _fetch_lrclib(cls, title: str, artist: str = "", duration: float = 0.0) -> Optional[Dict[str, Any]]:
        clean_t = cls.clean_title(title, artist)
        clean_a = cls.clean_artist(artist, title)
        if not clean_t:
            return None

        # 1. Try strict metadata match via /api/get if artist is known
        if clean_a:
            try:
                params = {'track_name': clean_t, 'artist_name': clean_a}
                if duration and duration > 0:
                    params['duration'] = round(duration)
                resp = requests.get('https://lrclib.net/api/get', params=params, headers=cls.HEADERS, timeout=4)
                if resp.status_code == 200:
                    data = resp.json()
                    c_title = data.get('trackName') or clean_t
                    c_art = data.get('artistName') or clean_a
                    c_dur = data.get('duration') or 0
                    if cls.is_plausible_match(clean_t, clean_a, c_title, c_art, duration, c_dur):
                        synced = data.get('syncedLyrics')
                        if synced and cls.is_synced(synced) and cls.is_valid_lyrics_content(synced):
                            return {'type': 'lrc', 'content': synced, 'provider': 'lrclib'}
                        plain = data.get('plainLyrics')
                        if plain and cls.is_valid_lyrics_content(plain):
                            return {'type': 'plain', 'content': plain, 'provider': 'lrclib'}
            except Exception:
                pass

        # 2. Try query search fallback with verification
        query = f"{clean_a} {clean_t}".strip() if clean_a else clean_t
        try:
            resp = requests.get(f"https://lrclib.net/api/search?q={requests.utils.quote(query)}", headers=cls.HEADERS, timeout=4)
            if resp.status_code == 200:
                items = resp.json()
                if isinstance(items, list) and items:
                    for item in items:
                        c_title = item.get('trackName') or ''
                        c_art = item.get('artistName') or ''
                        c_dur = item.get('duration') or 0
                        if cls.is_plausible_match(clean_t, clean_a, c_title, c_art, duration, c_dur):
                            synced = item.get('syncedLyrics')
                            if synced and cls.is_synced(synced) and cls.is_valid_lyrics_content(synced):
                                return {'type': 'lrc', 'content': synced, 'provider': 'lrclib'}
                            plain = item.get('plainLyrics')
                            if plain and cls.is_valid_lyrics_content(plain):
                                return {'type': 'plain', 'content': plain, 'provider': 'lrclib'}
        except Exception:
            pass

        return None

    # ── Provider 2: Kugou Music ──────────────────────────────────────────────
    @classmethod
    def _fetch_kugou(cls, title: str, artist: str = "", duration: float = 0.0) -> Optional[Dict[str, Any]]:
        clean_t = cls.clean_title(title, artist)
        clean_a = cls.clean_artist(artist, title)
        if not clean_t:
            return None

        query = f"{clean_a} {clean_t}".strip() if clean_a else clean_t
        try:
            search_url = f"http://mobilecdn.kugou.com/api/v3/search/song?format=json&keyword={requests.utils.quote(query)}&page=1&pagesize=6"
            r = requests.get(search_url, headers=cls.HEADERS, timeout=4)
            if r.status_code != 200:
                return None
            
            data = r.json().get('data', {}).get('info', [])
            if not data:
                return None

            # Filter candidates using similarity and duration verification
            valid_candidates = []
            for item in data:
                c_title = item.get('songname', '')
                c_art = item.get('singername', '')
                c_dur = item.get('duration', 0)
                if cls.is_plausible_match(clean_t, clean_a, c_title, c_art, duration, c_dur):
                    valid_candidates.append(item)

            if not valid_candidates:
                return None

            chosen = valid_candidates[0]
            if duration and duration > 0:
                for item in valid_candidates:
                    item_dur = item.get('duration', 0)
                    if item_dur and abs(item_dur - duration) <= 4:
                        chosen = item
                        break

            hash_val = chosen.get('hash')
            if not hash_val:
                return None

            # Search lyric candidate by hash
            klyric_url = f"http://krcs.kugou.com/search?ver=1&man=yes&client=mobi&keyword=&duration=&hash={hash_val}"
            kr = requests.get(klyric_url, headers=cls.HEADERS, timeout=4)
            if kr.status_code != 200:
                return None

            cands = kr.json().get('candidates', [])
            if not cands:
                return None

            cand = cands[0]
            cid, access = cand.get('id'), cand.get('accesskey')
            if not cid or not access:
                return None

            # Download LRC
            dl_url = f"http://lyrics.kugou.com/download?ver=1&client=pc&id={cid}&accesskey={access}&fmt=lrc&charset=utf8"
            dl_r = requests.get(dl_url, headers=cls.HEADERS, timeout=4)
            if dl_r.status_code != 200:
                return None

            b64_content = dl_r.json().get('content', '')
            if not b64_content:
                return None

            raw_lrc = base64.b64decode(b64_content).decode('utf-8', errors='ignore')
            if cls.is_synced(raw_lrc) and cls.is_valid_lyrics_content(raw_lrc):
                return {'type': 'lrc', 'content': raw_lrc, 'provider': 'kugou'}
            elif raw_lrc.strip() and cls.is_valid_lyrics_content(raw_lrc):
                return {'type': 'plain', 'content': raw_lrc, 'provider': 'kugou'}
        except Exception:
            pass

        return None

    # ── Provider 3: NetEase Cloud Music ──────────────────────────────────────
    @classmethod
    def _fetch_netease(cls, title: str, artist: str = "", duration: float = 0.0) -> Optional[Dict[str, Any]]:
        clean_t = cls.clean_title(title, artist)
        clean_a = cls.clean_artist(artist, title)
        if not clean_t:
            return None

        query = f"{clean_a} {clean_t}".strip() if clean_a else clean_t
        headers = {
            **cls.HEADERS,
            "Referer": "https://music.163.com/",
            "Origin": "https://music.163.com"
        }
        try:
            search_url = "https://music.163.com/api/cloudsearch/pc"
            payload = {'s': query, 'type': 1, 'offset': 0, 'limit': 6}
            r = requests.post(search_url, data=payload, headers=headers, timeout=4)
            if r.status_code != 200:
                return None

            res = r.json().get('result', {})
            songs = res.get('songs', [])
            if not songs:
                return None

            valid_song = None
            for s in songs:
                s_title = s.get('name', '')
                s_art = (s.get('ar') or [{}])[0].get('name', '')
                s_dur = (s.get('dt') or 0) / 1000.0
                if cls.is_plausible_match(clean_t, clean_a, s_title, s_art, duration, s_dur):
                    valid_song = s
                    break

            if not valid_song:
                return None

            sid = valid_song.get('id')
            if not sid:
                return None

            # Fetch lyrics via NetEase song/media API
            lyric_url = f"https://music.163.com/api/song/media?id={sid}"
            lr = requests.get(lyric_url, headers=headers, timeout=4)
            if lr.status_code == 200:
                lyric_data = lr.json()
                lrc = lyric_data.get('lyric', '')
                if cls.is_synced(lrc) and cls.is_valid_lyrics_content(lrc):
                    return {'type': 'lrc', 'content': lrc, 'provider': 'netease'}
                elif lrc.strip() and cls.is_valid_lyrics_content(lrc):
                    return {'type': 'plain', 'content': lrc, 'provider': 'netease'}

            # Secondary fallback: song/lyric API
            lyric_url2 = f"https://music.163.com/api/song/lyric?os=pc&id={sid}&lv=-1&kv=-1&tv=-1"
            lr2 = requests.get(lyric_url2, headers=headers, timeout=4)
            if lr2.status_code == 200:
                lrc2 = lr2.json().get('lrc', {}).get('lyric', '')
                if cls.is_synced(lrc2) and cls.is_valid_lyrics_content(lrc2):
                    return {'type': 'lrc', 'content': lrc2, 'provider': 'netease'}
                elif lrc2.strip() and cls.is_valid_lyrics_content(lrc2):
                    return {'type': 'plain', 'content': lrc2, 'provider': 'netease'}
        except Exception:
            pass

        return None

    # ── Provider 4: Megalobiz ────────────────────────────────────────────────
    @classmethod
    def _fetch_megalobiz(cls, title: str, artist: str = "") -> Optional[Dict[str, Any]]:
        clean_t = cls.clean_title(title, artist)
        clean_a = cls.clean_artist(artist, title)
        if not clean_t:
            return None

        query = f"{clean_a} {clean_t}".strip() if clean_a else clean_t
        try:
            url = f"https://www.megalobiz.com/search/all?qry={requests.utils.quote(query)}"
            r = requests.get(url, headers=cls.HEADERS, timeout=4)
            if r.status_code != 200:
                return None

            m = re.search(r'href="(/lrc/maker/[^"]+)"', r.text)
            if not m:
                m = re.search(r'href="(/lrc/[^"]+)"', r.text)

            if m:
                detail_url = "https://www.megalobiz.com" + m.group(1)
                dr = requests.get(detail_url, headers=cls.HEADERS, timeout=4)
                if dr.status_code == 200:
                    text_m = re.search(r'<span[^>]*id="lrc_[^>]*>(.*?)</span>', dr.text, re.DOTALL)
                    if not text_m:
                        text_m = re.search(r'<div[^>]*class="lrc_text"[^>]*>(.*?)</div>', dr.text, re.DOTALL)
                    if text_m:
                        raw = text_m.group(1).replace('<br>', '\n').replace('<br/>', '\n').replace('<br />', '\n')
                        raw = re.sub(r'<[^>]+>', '', raw).strip()
                        if cls.is_synced(raw):
                            return {'type': 'lrc', 'content': raw, 'provider': 'megalobiz'}
        except Exception:
            pass

        return None

    # ── Provider 5: Genius Lyrics Scraper (High-Coverage Plain Text Fallback) ──
    @classmethod
    def _fetch_genius(cls, title: str, artist: str = "") -> Optional[Dict[str, Any]]:
        clean_t = cls.clean_title(title, artist)
        clean_a = cls.clean_artist(artist, title)
        if not clean_t:
            return None

        query = f"{clean_a} {clean_t}".strip() if clean_a else clean_t
        try:
            search_url = f"https://genius.com/api/search/multi?per_page=4&q={requests.utils.quote(query)}"
            r = requests.get(search_url, headers=cls.HEADERS, timeout=4)
            if r.status_code != 200:
                return None

            sections = r.json().get('response', {}).get('sections', [])
            song_path = None
            for sec in sections:
                if sec.get('type') == 'song':
                    for hit in sec.get('hits', []):
                        res_obj = hit.get('result', {})
                        g_title = res_obj.get('title', '')
                        g_art = (res_obj.get('primary_artist') or {}).get('name', '')
                        if cls.is_plausible_match(clean_t, clean_a, g_title, g_art):
                            song_path = res_obj.get('path')
                            break
                    if song_path:
                        break

            if song_path:
                song_url = f"https://genius.com{song_path}"
                pr = requests.get(song_url, headers=cls.HEADERS, timeout=4)
                if pr.status_code == 200:
                    containers = re.findall(r'<div[^>]*data-lyrics-container="true"[^>]*>(.*?)</div>', pr.text, re.DOTALL)
                    if containers:
                        raw = '\n'.join(containers)
                        raw = re.sub(r'<br\s*/?>', '\n', raw)
                        raw = re.sub(r'<[^>]+>', '', raw).strip()
                        if raw and len(raw.splitlines()) > 3:
                            return {'type': 'plain', 'content': raw, 'provider': 'genius'}
        except Exception:
            pass

        return None

    # ── Master Waterfall Fetcher ─────────────────────────────────────────────
    @classmethod
    def fetch_synced_lyrics(cls, title: str, artist: str = "", duration: float = 0.0) -> Dict[str, Any]:
        """
        Multi-tier waterfall execution through resilient providers:
        1. LRCLIB (Exact Match & Search)
        2. Kugou Music (High precision millisecond timestamps)
        3. NetEase Cloud Music (CloudSearch PC API)
        4. Megalobiz (Community synchronized LRC)
        5. Genius (Full-catalog plain lyrics fallback)
        Returns dictionary: {'type': 'lrc'|'plain'|'none', 'content': str, 'provider': str}
        """
        plain_candidate = None

        # Tier 1: LRCLIB
        res1 = cls._fetch_lrclib(title, artist, duration)
        if res1:
            if res1['type'] == 'lrc':
                return res1
            elif not plain_candidate:
                plain_candidate = res1

        # Tier 2: Kugou Music
        res2 = cls._fetch_kugou(title, artist, duration)
        if res2:
            if res2['type'] == 'lrc':
                return res2
            elif not plain_candidate:
                plain_candidate = res2

        # Tier 3: NetEase Cloud Music
        res3 = cls._fetch_netease(title, artist, duration)
        if res3:
            if res3['type'] == 'lrc':
                return res3
            elif not plain_candidate:
                plain_candidate = res3

        # Tier 4: Megalobiz
        res4 = cls._fetch_megalobiz(title, artist)
        if res4:
            if res4['type'] == 'lrc':
                return res4
            elif not plain_candidate:
                plain_candidate = res4

        # If any tier found plain lyrics, return plain before external web scraping
        if plain_candidate:
            return plain_candidate

        # Tier 5: Genius plain text scraper fallback
        res5 = cls._fetch_genius(title, artist)
        if res5 and res5.get('content'):
            return res5

        return {'type': 'none', 'content': '', 'provider': 'none'}

    # ── Manual Cross-Provider Search Method ──────────────────────────────────
    @classmethod
    def search_all_candidates(cls, title: str, artist: str = "", duration: float = 0.0, query: str = "") -> List[Dict[str, Any]]:
        """
        Queries all providers and aggregates candidate lyrics for manual user selection.
        Returns a list of candidate dictionaries with snippet previews and metadata.
        """
        candidates = []
        seen_hashes = set()
        clean_t = cls.clean_title(title, artist)
        clean_a = cls.clean_artist(artist, title)
        if not query or not query.strip():
            query = f"{clean_a} {clean_t}".strip() if clean_a else clean_t
        query = query.strip()

        # 1. LRCLIB Search
        try:
            url = f"https://lrclib.net/api/search?q={requests.utils.quote(query)}"
            r = requests.get(url, headers=cls.HEADERS, timeout=4)
            if r.status_code == 200:
                items = r.json()
                if isinstance(items, list):
                    for item in items[:6]:
                        synced = item.get('syncedLyrics') or ''
                        plain = item.get('plainLyrics') or ''
                        content = synced if (synced and cls.is_synced(synced)) else plain
                        if content and cls.is_valid_lyrics_content(content):
                            cand_id = f"lrclib_{item.get('id')}"
                            h = hash(content.strip()[:100])
                            if h not in seen_hashes:
                                seen_hashes.add(h)
                                candidates.append({
                                    "id": cand_id,
                                    "provider": "LRCLIB",
                                    "title": item.get('trackName') or clean_t,
                                    "artist": item.get('artistName') or clean_a,
                                    "duration": item.get('duration') or 0,
                                    "type": "lrc" if (synced and cls.is_synced(synced)) else "plain",
                                    "preview": cls.extract_preview(content),
                                    "content": content
                                })
        except Exception:
            pass

        # 2. NetEase Search
        try:
            headers = {**cls.HEADERS, "Referer": "https://music.163.com/", "Origin": "https://music.163.com"}
            search_url = "https://music.163.com/api/cloudsearch/pc"
            r = requests.post(search_url, data={'s': query, 'type': 1, 'offset': 0, 'limit': 6}, headers=headers, timeout=4)
            if r.status_code == 200:
                songs = r.json().get('result', {}).get('songs', [])
                for s in songs[:4]:
                    sid = s.get('id')
                    s_title = s.get('name', '')
                    s_art = (s.get('ar') or [{}])[0].get('name', '')
                    s_dur = (s.get('dt') or 0) / 1000.0
                    if sid:
                        lr = requests.get(f"https://music.163.com/api/song/lyric?os=pc&id={sid}&lv=-1&kv=-1&tv=-1", headers=headers, timeout=3)
                        if lr.status_code == 200:
                            lrc = lr.json().get('lrc', {}).get('lyric', '')
                            if lrc and cls.is_valid_lyrics_content(lrc):
                                h = hash(lrc.strip()[:100])
                                if h not in seen_hashes:
                                    seen_hashes.add(h)
                                    candidates.append({
                                        "id": f"netease_{sid}",
                                        "provider": "NetEase",
                                        "title": s_title or clean_t,
                                        "artist": s_art or clean_a,
                                        "duration": round(s_dur),
                                        "type": "lrc" if cls.is_synced(lrc) else "plain",
                                        "preview": cls.extract_preview(lrc),
                                        "content": lrc
                                    })
        except Exception:
            pass

        # 3. Kugou Search
        try:
            search_url = f"http://mobilecdn.kugou.com/api/v3/search/song?format=json&keyword={requests.utils.quote(query)}&page=1&pagesize=5"
            r = requests.get(search_url, headers=cls.HEADERS, timeout=4)
            if r.status_code == 200:
                infos = r.json().get('data', {}).get('info', [])
                for item in infos[:3]:
                    h_val = item.get('hash')
                    c_title = item.get('songname', '')
                    c_art = item.get('singername', '')
                    c_dur = item.get('duration', 0)
                    if h_val:
                        kr = requests.get(f"http://krcs.kugou.com/search?ver=1&man=yes&client=mobi&keyword=&duration=&hash={h_val}", headers=cls.HEADERS, timeout=3)
                        if kr.status_code == 200:
                            cands = kr.json().get('candidates', [])
                            if cands:
                                cand = cands[0]
                                cid, acc = cand.get('id'), cand.get('accesskey')
                                if cid and acc:
                                    dl_r = requests.get(f"http://lyrics.kugou.com/download?ver=1&client=pc&id={cid}&accesskey={acc}&fmt=lrc&charset=utf8", headers=cls.HEADERS, timeout=3)
                                    if dl_r.status_code == 200:
                                        b64 = dl_r.json().get('content', '')
                                        if b64:
                                            raw = base64.b64decode(b64).decode('utf-8', errors='ignore')
                                            if raw and cls.is_valid_lyrics_content(raw):
                                                h = hash(raw.strip()[:100])
                                                if h not in seen_hashes:
                                                    seen_hashes.add(h)
                                                    candidates.append({
                                                        "id": f"kugou_{cid}",
                                                        "provider": "Kugou",
                                                        "title": c_title or clean_t,
                                                        "artist": c_art or clean_a,
                                                        "duration": c_dur,
                                                        "type": "lrc" if cls.is_synced(raw) else "plain",
                                                        "preview": cls.extract_preview(raw),
                                                        "content": raw
                                                    })
        except Exception:
            pass

        # 4. Megalobiz Search
        try:
            search_url = f"https://www.megalobiz.com/search/all?qry={requests.utils.quote(query)}&display=more"
            r = requests.get(search_url, headers=cls.HEADERS, timeout=4)
            if r.status_code == 200:
                links = re.findall(r'<a\s+class="entity_name"[^>]*href="(/lrc/maker/[^"]+)"[^>]*title="([^"]+)"', r.text)
                for path, title_attr in links[:3]:
                    pr = requests.get(f"https://www.megalobiz.com{path}", headers=cls.HEADERS, timeout=3)
                    if pr.status_code == 200:
                        m = re.search(r'<span[^>]*id="lrc_[\w\d]+_details"[^>]*>(.*?)</span>', pr.text, re.DOTALL)
                        if m:
                            raw = m.group(1).replace('<br />', '\n').replace('<br/>', '\n').strip()
                            if raw and cls.is_valid_lyrics_content(raw):
                                h = hash(raw.strip()[:100])
                                if h not in seen_hashes:
                                    seen_hashes.add(h)
                                    candidates.append({
                                        "id": f"megalobiz_{hash(path)}",
                                        "provider": "Megalobiz",
                                        "title": title_attr or clean_t,
                                        "artist": clean_a,
                                        "duration": 0,
                                        "type": "lrc" if cls.is_synced(raw) else "plain",
                                        "preview": cls.extract_preview(raw),
                                        "content": raw
                                    })
        except Exception:
            pass

        # Prioritize LRC synchronized candidates over plain text
        candidates.sort(key=lambda c: (c['type'] == 'lrc', len(c['content'])), reverse=True)
        return candidates

