import os
import sys
import re

# Bootstrap bundled vendor packages and binaries (deno, node, ffmpeg) when present
_APP_ROOT = os.path.dirname(os.path.abspath(__file__))
_VENDOR_DIR = os.path.join(_APP_ROOT, "vendor")
_BIN_DIR = os.path.join(_APP_ROOT, "bin")
if os.path.isdir(_VENDOR_DIR) and _VENDOR_DIR not in sys.path:
    sys.path.insert(0, _VENDOR_DIR)
if os.path.isdir(_BIN_DIR):
    _cur_path = os.environ.get("PATH", "")
    if _BIN_DIR not in _cur_path.split(os.pathsep):
        os.environ["PATH"] = f"{_BIN_DIR}{os.pathsep}{_cur_path}" if _cur_path else _BIN_DIR
import json
import time
import threading
import colorsys
import ssl
import shutil
import subprocess
import socket
import sqlite3
import hashlib
import secrets
from pathlib import Path
from flask import Flask, render_template, request, Response, jsonify, send_file, g, make_response
from werkzeug.serving import make_server
import requests as http_requests
from requests.adapters import HTTPAdapter
from urllib3.util.retry import Retry
from mutagen import File
from mutagen.flac import FLAC
from mutagen.oggvorbis import OggVorbis
from mutagen.mp4 import MP4

# Import local helper modules
import scanner
import art
import tagger
import waveform
from core import extractor, downloader, safe_folder
from core.lyrics_providers import LyricsEngine

# Handle PyInstaller frozen paths
if getattr(sys, 'frozen', False) and hasattr(sys, '_MEIPASS'):
    _template_folder = os.path.join(sys._MEIPASS, 'templates')
    _static_folder = os.path.join(sys._MEIPASS, 'static')
    app = Flask(__name__, template_folder=_template_folder, static_folder=_static_folder)
else:
    app = Flask(__name__)

app.config['TEMPLATES_AUTO_RELOAD'] = True

# HTTP Session for stream proxying with connection pooling and retry strategy
_stream_session = http_requests.Session()
_retry_strategy = Retry(total=2, backoff_factor=0.2, status_forcelist=[500, 502, 503, 504])
_adapter = HTTPAdapter(max_retries=_retry_strategy, pool_connections=25, pool_maxsize=50)
_stream_session.mount("https://", _adapter)
_stream_session.mount("http://", _adapter)

def load_cookies_into_session(session):
    """Loads active Firefox cookies into requests session for stream bypass if available."""
    try:
        from core import cookies
        cookie_file = cookies.get_cookie_file()
        if cookie_file and os.path.exists(cookie_file):
            import http.cookiejar
            cj = http.cookiejar.MozillaCookieJar(cookie_file)
            cj.load(ignore_discard=True, ignore_expires=True)
            session.cookies = cj
    except Exception:
        pass

load_cookies_into_session(_stream_session)

# Per-user storage keeps the installed application read-only and preserves library/history
APP_DATA_DIR = Path(os.environ.get('AQUAMUSIC_DATA_DIR', Path.home() / '.local' / 'share' / 'AquaMusic'))
APP_DATA_DIR.mkdir(parents=True, exist_ok=True)
LYRICS_CACHE_DIR = APP_DATA_DIR / 'lyrics'
LYRICS_CACHE_DIR.mkdir(parents=True, exist_ok=True)

# Track library data storage
LIBRARY = {}
LIBRARY_LOCK = threading.RLock()
LIBRARY_FILE = str(APP_DATA_DIR / 'library.json')
LOCAL_REPO_LIBRARY_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'library.json')
DATABASE_FILE = APP_DATA_DIR / 'aquamusic.db'
SHARE_FILE = APP_DATA_DIR / 'sharing.json'
SHARE_SERVER = None
SHARE_THREAD = None
SHARE_LOCK = threading.Lock()

def database_connection():
    conn = sqlite3.connect(DATABASE_FILE, timeout=30.0)
    conn.execute('PRAGMA busy_timeout = 30000')
    conn.execute('PRAGMA journal_mode = WAL')
    conn.execute('PRAGMA synchronous = NORMAL')
    return conn

def initialise_database():
    """Create durable application tables and migrate JSON cache if available."""
    with database_connection() as connection:
        connection.execute('PRAGMA journal_mode=WAL')
        connection.execute('PRAGMA synchronous=NORMAL')
        connection.execute('PRAGMA foreign_keys=ON')
        connection.execute('''
            CREATE TABLE IF NOT EXISTS tracks (
                id TEXT PRIMARY KEY,
                payload TEXT NOT NULL
            )
        ''')
        connection.execute('''
            CREATE TABLE IF NOT EXISTS app_state (
                key TEXT PRIMARY KEY,
                payload TEXT NOT NULL
            )
        ''')
        connection.execute('''
            CREATE TABLE IF NOT EXISTS access_requests (
                id TEXT PRIMARY KEY,
                ip TEXT NOT NULL,
                user_agent TEXT,
                status TEXT NOT NULL,
                created_at REAL NOT NULL,
                resolved_at REAL,
                duration_seconds INTEGER DEFAULT 0,
                token TEXT
            )
        ''')
        connection.execute('''
            CREATE TABLE IF NOT EXISTS active_sessions (
                token TEXT PRIMARY KEY,
                ip TEXT NOT NULL,
                duration_seconds INTEGER NOT NULL,
                expires_at REAL NOT NULL,
                created_at REAL NOT NULL,
                status TEXT NOT NULL
            )
        ''')
        has_migrated = connection.execute("SELECT 1 FROM app_state WHERE key = 'initial_migration_done'").fetchone()
        if not has_migrated:
            has_tracks = connection.execute('SELECT 1 FROM tracks LIMIT 1').fetchone()
            if not has_tracks:
                # Check ~/.local/share/AquaMusic/library.json or local ./library.json
                candidate_files = [LIBRARY_FILE, LOCAL_REPO_LIBRARY_FILE]
                for c_file in candidate_files:
                    if os.path.exists(c_file):
                        try:
                            legacy_tracks = json.loads(Path(c_file).read_text(encoding='utf-8'))
                            connection.executemany(
                                'INSERT OR REPLACE INTO tracks (id, payload) VALUES (?, ?)',
                                [(track_id, json.dumps(track, ensure_ascii=False))
                                 for track_id, track in legacy_tracks.items() if isinstance(track, dict)]
                            )
                            print(f'[Library] Migrated {len(legacy_tracks)} tracks from {c_file} to SQLite.')
                            break
                        except (OSError, json.JSONDecodeError) as error:
                            print(f'[Library] JSON migration from {c_file} skipped: {error}')
            connection.execute("INSERT OR REPLACE INTO app_state (key, payload) VALUES ('initial_migration_done', '\"true\"')")

def load_state(key, default):
    with database_connection() as connection:
        row = connection.execute('SELECT payload FROM app_state WHERE key = ?', (key,)).fetchone()
    if not row:
        return default
    try:
        return json.loads(row[0])
    except json.JSONDecodeError:
        return default

def save_state(key, value):
    payload = json.dumps(value, ensure_ascii=False)
    for attempt in range(4):
        try:
            with database_connection() as connection:
                connection.execute(
                    'INSERT INTO app_state (key, payload) VALUES (?, ?) '
                    'ON CONFLICT(key) DO UPDATE SET payload = excluded.payload',
                    (key, payload)
                )
            return
        except sqlite3.OperationalError as e:
            if "locked" in str(e).lower() and attempt < 3:
                time.sleep(0.08 * (2 ** attempt))
                continue
            raise


def get_active_safe_folder():
    """Get active safe download directory from settings, defaulting to ~/Music/AquaMusic/Downloads."""
    saved = load_state('safe_folder', None)
    if saved and isinstance(saved, str):
        ok, path = safe_folder.is_safe_path(saved)
        if ok:
            return path
    return safe_folder.get_default_safe_folder()

MAIN_SERVER_PORT = 5000

def load_share_config():
    defaults = {'enabled': False, 'port': 80, 'allow_external_admin': False}
    try:
        if SHARE_FILE.exists():
            defaults.update(json.loads(SHARE_FILE.read_text(encoding='utf-8')))
    except (OSError, json.JSONDecodeError):
        pass
    # Guest network sharing is strictly Port 80
    defaults['port'] = 80
    return defaults

def save_share_config(config):
    config['port'] = 80
    SHARE_FILE.write_text(json.dumps(config, indent=2), encoding='utf-8')

def lan_addresses():
    addresses = []
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as probe:
            probe.connect(('192.0.2.1', 80))
            address = probe.getsockname()[0]
            if not address.startswith('127.'):
                addresses.append(address)
    except OSError:
        pass
    try:
        for item in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            address = item[4][0]
            if not address.startswith('127.') and address not in addresses:
                addresses.append(address)
    except OSError:
        pass
    return addresses

def stop_share_server():
    global SHARE_SERVER, SHARE_THREAD
    with SHARE_LOCK:
        server = SHARE_SERVER
        SHARE_SERVER = None
        SHARE_THREAD = None
    if server:
        try:
            server.shutdown()
            server.server_close()
        except Exception:
            pass

def start_share_server(config=None):
    global SHARE_SERVER, SHARE_THREAD, MAIN_SERVER_PORT
    stop_share_server()
    if config is None:
        config = load_share_config()
    desired_port = 80
    bound = False
    try:
        server = make_server('0.0.0.0', desired_port, app, threaded=True)
        with SHARE_LOCK:
            SHARE_SERVER = server
            SHARE_THREAD = threading.Thread(target=server.serve_forever, daemon=True)
            SHARE_THREAD.start()
        bound = True
        print(f"[Sharing] Auxiliary server active on port {desired_port}.")
    except Exception as ex:
        print(f"[Sharing] Direct port {desired_port} binding note: {ex}")

    # If port 80 was requested but couldn't bind directly, configure Apache reverse proxy
    if not bound and desired_port == 80 and sys.platform.startswith('linux'):
        try:
            if hasattr(os, 'geteuid') and os.geteuid() == 0:
                conf_path = Path("/etc/apache2/sites-available/aquamusic.conf")
                conf_content = f"""# AquaMusic Port 80 Proxy for Network Sharing
<VirtualHost *:80>
    ProxyPreserveHost On
    ProxyRequests Off
    ProxyPass / http://127.0.0.1:{MAIN_SERVER_PORT}/
    ProxyPassReverse / http://127.0.0.1:{MAIN_SERVER_PORT}/
</VirtualHost>
"""
                conf_path.write_text(conf_content, encoding='utf-8')
                subprocess.run(["a2enmod", "proxy", "proxy_http"], capture_output=True)
                subprocess.run(["a2ensite", "aquamusic.conf"], capture_output=True)
                subprocess.run(["systemctl", "reload", "apache2"], capture_output=True)
                print(f"[Sharing] Apache2 reverse proxy configured on port 80 -> port {MAIN_SERVER_PORT}.")
            elif shutil.which("aquamusic-share-port80"):
                subprocess.run(["aquamusic-share-port80", str(MAIN_SERVER_PORT)], capture_output=True)
        except Exception as proxy_err:
            print(f"[Sharing] Apache proxy configuration note: {proxy_err}")

    config.update({'enabled': True, 'port': desired_port})
    save_share_config(config)
    return config

def load_library():
    """Loads the track library database from SQLite disk into memory."""
    global LIBRARY
    with LIBRARY_LOCK:
        try:
            with database_connection() as connection:
                rows = connection.execute('SELECT id, payload FROM tracks').fetchall()

            if rows:
                new_lib = {}
                for track_id, payload in rows:
                    try:
                        tr = json.loads(payload)
                        path = tr.get('path', '')
                        if tr.get('is_online') or os.path.splitext(path)[1].lower() in scanner.SUPPORTED_EXTENSIONS:
                            new_lib[track_id] = tr
                    except Exception:
                        continue
                LIBRARY = new_lib
                print(f"[Library] Loaded {len(LIBRARY)} tracks from local SQLite database.")
            else:
                LIBRARY = {}
        except Exception as e:
            print(f"[Library] Load failed: {e}. Starting with an empty library.")
            LIBRARY = {}

def upsert_track_to_db(track):
    """Upsert a single track directly to SQLite without touching other tracks."""
    if not track or not track.get('id'):
        return
    try:
        with database_connection() as connection:
            connection.execute(
                'INSERT OR REPLACE INTO tracks (id, payload) VALUES (?, ?)',
                (track['id'], json.dumps(track, ensure_ascii=False))
            )
    except Exception as e:
        print(f"[Library] Error upserting track {track.get('id')} to DB: {e}")

def delete_track_from_db(track_id):
    """Delete a single track from SQLite without wiping other tracks."""
    if not track_id:
        return
    try:
        with database_connection() as connection:
            connection.execute('DELETE FROM tracks WHERE id = ?', (track_id,))
    except Exception as e:
        print(f"[Library] Error deleting track {track_id} from DB: {e}")

def save_library():
    """Atomically save cached paths and metadata in SQLite without deleting entire table."""
    with LIBRARY_LOCK:
        try:
            items = list(LIBRARY.items())
            with database_connection() as connection:
                connection.executemany(
                    'INSERT OR REPLACE INTO tracks (id, payload) VALUES (?, ?)',
                    [(track_id, json.dumps(track, ensure_ascii=False)) for track_id, track in items]
                )
            print(f"[Library] Saved {len(items)} tracks to SQLite database.")
        except Exception as e:
            print(f"[Library] Save failed: {e}")


# Initialise and load database on boot
initialise_database()
load_library()

def auto_import_downloaded_track(filepath, video_id=None):
    """
    Scans a newly downloaded MP3 file and immediately registers it in LIBRARY and SQLite.
    """
    if not os.path.exists(filepath):
        return None

    track = scanner.scan_single_file(filepath)
    if track:
        track['is_downloaded'] = True
        if video_id:
            track['youtube_id'] = video_id
        with LIBRARY_LOCK:
            LIBRARY[track['id']] = track
        # Save to SQLite
        try:
            with database_connection() as connection:
                connection.execute(
                    'INSERT OR REPLACE INTO tracks (id, payload) VALUES (?, ?)',
                    (track['id'], json.dumps(track, ensure_ascii=False))
                )
        except Exception as e:
            print(f"[Library] Auto-import SQLite save error: {e}")
        print(f"[Library] Auto-imported: {track['title']} ({track['id']})")
        return track
    return None

def get_mime(path):
    """Returns the corresponding audio MIME type based on file extension."""
    ext = os.path.splitext(path)[1].lower()
    mapping = {
        '.mp3': 'audio/mpeg',
        '.flac': 'audio/flac',
        '.ogg': 'audio/ogg',
        '.opus': 'audio/ogg',
        '.m4a': 'audio/mp4',
        '.wav': 'audio/wav',
        '.wma': 'audio/x-ms-wma',
        '.aac': 'audio/aac',
        '.aiff': 'audio/x-aiff',
        '.ape': 'audio/ape',
        '.wv': 'audio/x-wavpack'
    }
    return mapping.get(ext, 'application/octet-stream')

def parse_range(range_header, size):
    """Parses HTTP Range header for streaming seeks."""
    match = re.match(r'bytes=(\d+)-(\d*)', range_header)
    if not match:
        return 0, size - 1
    
    start = int(match.group(1))
    end_str = match.group(2)
    end = int(end_str) if end_str else size - 1
    
    if start >= size:
        return None, None
    if end >= size:
        end = size - 1
    if start > end:
        start = end
        
    return start, end

# ── Session & Access Control Layer (Port 80 vs Port 5000) ───────────────────
def verify_session_token(token, client_ip=None):
    if not token:
        return False, None
    try:
        with database_connection() as conn:
            row = conn.execute(
                'SELECT token, ip, duration_seconds, expires_at, created_at, status FROM active_sessions WHERE token = ?',
                (token,)
            ).fetchone()
            if not row:
                return False, None
            t_token, t_ip, duration_sec, expires_at, created_at, status = row
            if status != 'active':
                return False, None
            if expires_at > 0 and time.time() > expires_at:
                conn.execute("UPDATE active_sessions SET status = 'expired' WHERE token = ?", (token,))
                return False, None
            return True, {
                'token': t_token,
                'ip': t_ip,
                'duration_seconds': duration_sec,
                'expires_at': expires_at,
                'time_remaining': max(0, int(expires_at - time.time())) if expires_at > 0 else -1,
                'created_at': created_at
            }
    except Exception as ex:
        print(f"[Session] Verification error: {ex}")
        return False, None

def get_client_ip():
    forwarded = request.headers.get('X-Forwarded-For')
    if forwarded:
        return forwarded.split(',')[0].strip()
    return request.remote_addr or '127.0.0.1'

def get_machine_ips():
    ips = {'127.0.0.1', '::1', 'localhost'}
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.settimeout(0.4)
        s.connect(('8.8.8.8', 80))
        ips.add(s.getsockname()[0])
        s.close()
    except Exception:
        pass
    try:
        hostname = socket.gethostname()
        for info in socket.getaddrinfo(hostname, None):
            ips.add(info[4][0])
    except Exception:
        pass
    return ips

def is_localhost_ip(ip):
    return ip in get_machine_ips()

@app.before_request
def check_access_and_permissions():
    # Public static assets are always accessible so error pages and public pages render with CSS
    if (request.path.startswith('/static/') or 
        request.path in ('/favicon.ico', '/favicon.png', '/favicon.svg')):
        return None

    client_ip = get_client_ip()
    host_port = 80
    if ':' in request.host:
        try:
            host_port = int(request.host.split(':')[1])
        except ValueError:
            host_port = 80
    elif request.environ.get('SERVER_PORT'):
        try:
            host_port = int(request.environ.get('SERVER_PORT'))
        except ValueError:
            host_port = 80

    share_cfg = load_share_config()
    allow_ext_admin = share_cfg.get('allow_external_admin', False)

    # Localhost on main port 5000 is Admin
    if is_localhost_ip(client_ip) and host_port == MAIN_SERVER_PORT:
        g.is_admin = True
        g.session = None
        return None

    # If accessed externally on port 5000, check if host allowed external admin
    if host_port == MAIN_SERVER_PORT and not is_localhost_ip(client_ip):
        if not allow_ext_admin:
            if request.path.startswith('/api/'):
                return jsonify({
                    'status': 'error',
                    'error': 'Access to Port 5000 is restricted to Localhost. Use Port 80 for network sharing.'
                }), 403
            return render_template('error.html',
                error_code=403,
                error_title="Port 5000 Restricted",
                error_message="Access to Port 5000 is restricted to Localhost on the Host machine. To stream music from this device on the local network, connect via Port 80."
            ), 403
        else:
            g.is_admin = True
            g.session = None
            return None

    # Port 80 or network guest connection
    g.is_admin = False
    token = request.cookies.get('aqua_session') or request.headers.get('X-Aqua-Session')
    valid, sess = verify_session_token(token, client_ip)
    g.session = sess if valid else None

    # Public SPA base route for guests
    if request.path == '/':
        return None

    # Access handshake routes & keep-awake heartbeat are always open
    if (request.path in ('/api/access/me', '/api/access/request', '/api/sharing', '/api/keep_awake') or
        request.path.startswith('/api/access/status')):
        return None

    # If guest has NO active session, block API routes
    if not valid:
        return jsonify({
            'status': 'unauthorized',
            'access_required': True,
            'client_ip': client_ip,
            'message': 'Access approval from AquaMusic host required.'
        }), 401

    # Role-Based Access Control on admin-only routes
    admin_only_prefixes = [
        ('/api/settings', ['POST', 'PUT']),
        ('/api/scan', ['POST']),
        ('/api/prune', ['POST']),
        ('/api/safe-folder', ['POST', 'PUT']),
        ('/api/access/decide', ['POST']),
        ('/api/access/pending', ['GET']),
        ('/api/access/sessions', ['GET']),
        ('/api/lyrics/batch-fetch', ['POST']),
    ]
    for prefix, methods in admin_only_prefixes:
        if request.path.startswith(prefix) and request.method in methods:
            return jsonify({
                'status': 'forbidden',
                'message': 'Administrative privileges required on the host device.'
            }), 403

    if request.path.startswith('/api/tracks/') and request.method == 'DELETE':
        return jsonify({
            'status': 'forbidden',
            'message': 'Only the host administrator can delete music files.'
        }), 403

    return None

# ── SPA Base Route ─────────────────────────────────────────────────────────
@app.route('/')
def index():
    return render_template('index.html')

# ── Local Library API Endpoints ─────────────────────────────────────────────
@app.route('/api/library', methods=['GET'])
def get_library():
    is_admin = g.get('is_admin', False)
    with LIBRARY_LOCK:
        unique_lib = {}
        seen_paths = set()
        for k, tr in LIBRARY.items():
            if not isinstance(tr, dict):
                continue
            tid = tr.get('id', k)
            p = tr.get('path')
            if p:
                if p in seen_paths:
                    continue
                seen_paths.add(p)
            if tid not in unique_lib:
                if not is_admin:
                    sanitized = dict(tr)
                    if p:
                        sanitized['path'] = os.path.basename(p)
                    unique_lib[tid] = sanitized
                else:
                    unique_lib[tid] = tr
    return jsonify(unique_lib)

@app.route('/api/library/tracks', methods=['DELETE'])
def remove_library_tracks():
    """Remove tracks from the application's library database without deleting from disk."""
    data = request.get_json(silent=True) or {}
    track_ids = data.get('track_ids', [])
    if not isinstance(track_ids, list) or not all(isinstance(track_id, str) for track_id in track_ids):
        return jsonify({'status': 'error', 'message': 'track_ids must be a list of track IDs'}), 400

    removed_ids = []
    with LIBRARY_LOCK:
        for track_id in set(track_ids):
            if track_id in LIBRARY:
                LIBRARY.pop(track_id, None)
                art.ART_CACHE.pop(track_id, None)
                removed_ids.append(track_id)

    if removed_ids:
        try:
            with database_connection() as connection:
                connection.executemany('DELETE FROM tracks WHERE id = ?', [(tid,) for tid in removed_ids])
        except Exception as e:
            print(f"[Library] Error removing tracks: {e}")
    return jsonify({'status': 'ok', 'removed_ids': removed_ids})

@app.route('/api/library', methods=['DELETE'])
def clear_library():
    """Clear the application's complete music index without touching audio files."""
    with LIBRARY_LOCK:
        removed_ids = list(LIBRARY.keys())
        LIBRARY.clear()
        art.ART_CACHE.clear()
    try:
        with database_connection() as connection:
            connection.execute('DELETE FROM tracks')
    except Exception as e:
        print(f"[Library] Error clearing tracks: {e}")
    return jsonify({'status': 'ok', 'removed_ids': removed_ids})

@app.route('/api/library/prune-missing', methods=['POST'])
def prune_missing_library_tracks():
    """Remove tracks from LIBRARY and SQLite DB whose files on disk no longer exist."""
    missing_ids = []
    with LIBRARY_LOCK:
        for tid, t in list(LIBRARY.items()):
            p = t.get('path')
            # If path is set and points to a file that no longer exists on disk
            if p and not os.path.exists(p):
                missing_ids.append(tid)
                LIBRARY.pop(tid, None)
                art.ART_CACHE.pop(tid, None)

    if missing_ids:
        try:
            with database_connection() as connection:
                connection.executemany('DELETE FROM tracks WHERE id = ?', [(tid,) for tid in missing_ids])
        except Exception as e:
            print(f"[Library] Error pruning missing tracks: {e}")

    return jsonify({'status': 'ok', 'pruned_count': len(missing_ids), 'pruned_ids': missing_ids})

def resolve_state_key(key):
    """
    Resolves the persistent state key.
    - Admins (Host machine localhost / port 5000) use the raw key directly
      ('playlists', 'preferences', 'ratings', 'queue', 'playback').
    - Network Guests on Port 80 use isolated per-guest keys scoped by their unique
      client ID, session token, or client IP, ensuring distinct playlists and settings.
    """
    if g.get('is_admin'):
        return key

    # Guest user isolation
    client_id = (
        request.headers.get('X-Aqua-Client-Id') or
        request.cookies.get('aqua_client_id') or
        request.args.get('client_id')
    )
    if not client_id:
        sess = g.get('session')
        if sess and sess.get('token'):
            client_id = f"sess_{sess['token'][:16]}"
        else:
            clean_ip = get_client_ip().replace(':', '_').replace('.', '_')
            client_id = f"ip_{clean_ip}"

    clean_id = re.sub(r'[^a-zA-Z0-9_-]', '_', str(client_id))[:48]
    return f"guest:{clean_id}:{key}"

@app.route('/api/state/<key>', methods=['GET', 'PUT', 'DELETE'])
def persistent_state(key):
    """Store user state (playlists, queue, settings) with the music database."""
    if not re.fullmatch(r'[a-z0-9_-]{1,64}', key):
        return jsonify({'status': 'error', 'message': 'Invalid state key'}), 400

    resolved_key = resolve_state_key(key)

    if request.method == 'GET':
        default_val = None
        # Provide sensible empty defaults for new guests
        if not g.get('is_admin'):
            if key == 'playlists':
                default_val = []
            elif key in ('preferences', 'ratings', 'playback'):
                default_val = {}
            elif key == 'queue':
                default_val = {'tracks': [], 'index': -1}
        return jsonify(load_state(resolved_key, default_val))

    if request.method == 'DELETE':
        try:
            with database_connection() as conn:
                conn.execute('DELETE FROM app_state WHERE key = ?', (resolved_key,))
            return jsonify({'status': 'ok'})
        except Exception as e:
            return jsonify({'status': 'error', 'message': str(e)}), 500

    value = request.get_json(silent=True)
    if value is None:
        return jsonify({'status': 'error', 'message': 'JSON data is required'}), 400
    save_state(resolved_key, value)
    return jsonify({'status': 'ok'})

_latest_player_cmd = {'cmd': None, 'time': 0}

@app.route('/api/player/command', methods=['GET', 'POST'])
def player_command():
    """Bridge for lockscreen extension to send playback commands directly to active players."""
    global _latest_player_cmd
    if request.method == 'POST':
        data = request.get_json(silent=True) or {}
        cmd = data.get('action') or data.get('command')
        if cmd:
            _latest_player_cmd = {
                'cmd': cmd,
                'position': data.get('position'),
                'time': time.time()
            }
            return jsonify({'status': 'ok', 'command': cmd, 'position': data.get('position')})
        return jsonify({'status': 'error', 'message': 'No command provided'}), 400
    return jsonify(_latest_player_cmd)

@app.route('/api/sharing', methods=['GET', 'POST'])
def sharing_settings():
    """Manage Port 80 guest network sharing and remote admin settings."""
    config = load_share_config()
    addresses = lan_addresses()
    config['port'] = 80

    if request.method == 'GET':
        config['addresses'] = addresses
        config['urls'] = [f"http://{addr}" for addr in addresses]
        if config.get('allow_external_admin'):
            config['admin_urls'] = [f"http://{addr}:{MAIN_SERVER_PORT}" for addr in addresses]
        return jsonify(config)

    payload = request.get_json(silent=True) or {}
    enabled = bool(payload.get('enabled', False))
    if 'allow_external_admin' in payload:
        config['allow_external_admin'] = bool(payload['allow_external_admin'])

    try:
        if enabled:
            config = start_share_server(config)
        else:
            stop_share_server()
            config['enabled'] = False
            save_share_config(config)
        config['addresses'] = addresses
        config['urls'] = [f"http://{addr}" for addr in addresses]
        if config.get('allow_external_admin'):
            config['admin_urls'] = [f"http://{addr}:{MAIN_SERVER_PORT}" for addr in addresses]
        return jsonify(config)
    except Exception as error:
        return jsonify({'status': 'error', 'message': str(error)}), 400

# ── Access Control Handshake & Session Management ───────────────────────────
@app.route('/api/access/me', methods=['GET'])
def get_current_access():
    client_ip = get_client_ip()
    if g.get('is_admin'):
        return jsonify({
            'role': 'admin',
            'is_admin': True,
            'client_ip': client_ip,
            'can_manage': True,
            'session_valid': True
        })
    sess = g.get('session')
    if sess:
        return jsonify({
            'role': 'guest',
            'is_admin': False,
            'client_ip': client_ip,
            'can_manage': False,
            'session_valid': True,
            'expires_at': sess['expires_at'],
            'duration_seconds': sess['duration_seconds'],
            'time_remaining': sess['time_remaining']
        })
    return jsonify({
        'role': 'guest',
        'is_admin': False,
        'client_ip': client_ip,
        'can_manage': False,
        'session_valid': False,
        'access_required': True
    })

@app.route('/api/access/request', methods=['POST'])
def request_access():
    client_ip = get_client_ip()
    req_id = secrets.token_hex(8)
    user_agent = request.headers.get('User-Agent', '')[:250]
    now = time.time()
    try:
        with database_connection() as conn:
            existing = conn.execute(
                "SELECT id, status FROM access_requests WHERE ip = ? AND status = 'pending' ORDER BY created_at DESC LIMIT 1",
                (client_ip,)
            ).fetchone()
            if existing:
                return jsonify({'status': 'pending', 'request_id': existing[0], 'client_ip': client_ip})

            conn.execute(
                "INSERT INTO access_requests (id, ip, user_agent, status, created_at) VALUES (?, ?, ?, 'pending', ?)",
                (req_id, client_ip, user_agent, now)
            )
        return jsonify({'status': 'pending', 'request_id': req_id, 'client_ip': client_ip})
    except Exception as ex:
        return jsonify({'status': 'error', 'message': str(ex)}), 500

@app.route('/api/access/status', methods=['GET'])
@app.route('/api/access/status/<req_id>', methods=['GET'])
def check_access_request_status(req_id=None):
    if not req_id:
        req_id = request.args.get('id')
    client_ip = get_client_ip()
    try:
        with database_connection() as conn:
            if req_id:
                row = conn.execute(
                    "SELECT id, ip, status, token, duration_seconds FROM access_requests WHERE id = ?",
                    (req_id,)
                ).fetchone()
            else:
                row = conn.execute(
                    "SELECT id, ip, status, token, duration_seconds FROM access_requests WHERE ip = ? ORDER BY created_at DESC LIMIT 1",
                    (client_ip,)
                ).fetchone()
            if not row:
                return jsonify({'status': 'none'})

            r_id, r_ip, status, token, duration_sec = row
            if status == 'approved' and token:
                sess_row = conn.execute("SELECT expires_at FROM active_sessions WHERE token = ?", (token,)).fetchone()
                expires_at = sess_row[0] if sess_row else 0
                resp = make_response(jsonify({
                    'status': 'approved',
                    'token': token,
                    'duration_seconds': duration_sec,
                    'expires_at': expires_at,
                    'time_remaining': max(0, int(expires_at - time.time())) if expires_at > 0 else -1
                }))
                max_age = int(duration_sec) if duration_sec > 0 else 31536000
                resp.set_cookie('aqua_session', token, max_age=max_age, path='/', samesite='Lax')
                return resp
            return jsonify({'status': status, 'request_id': r_id})
    except Exception as ex:
        return jsonify({'status': 'error', 'message': str(ex)}), 500

@app.route('/api/access/pending', methods=['GET'])
def get_pending_requests():
    if not g.get('is_admin'):
        return jsonify({'status': 'forbidden'}), 403
    try:
        with database_connection() as conn:
            cutoff = time.time() - 600
            rows = conn.execute(
                "SELECT id, ip, user_agent, created_at FROM access_requests WHERE status = 'pending' AND created_at > ? ORDER BY created_at DESC",
                (cutoff,)
            ).fetchall()
        items = [{
            'id': r[0],
            'ip': r[1],
            'user_agent': r[2],
            'created_at': r[3],
            'age_seconds': int(time.time() - r[3])
        } for r in rows]
        return jsonify({
            'pending': items,
            'requests': items
        })
    except Exception as ex:
        return jsonify({'status': 'error', 'message': str(ex)}), 500

@app.route('/api/access/decide', methods=['POST'])
def decide_access_request():
    if not g.get('is_admin'):
        return jsonify({'status': 'forbidden'}), 403
    data = request.get_json(silent=True) or {}
    req_id = data.get('request_id')
    decision = data.get('decision')
    duration_str = str(data.get('duration', 'lifetime')).lower()

    dur_map = {
        '30m': 1800,
        '1h': 3600,
        '4h': 14400,
        '24h': 86400,
        'lifetime': 0
    }
    duration_sec = dur_map.get(duration_str, 0)
    now = time.time()
    expires_at = (now + duration_sec) if duration_sec > 0 else 0

    try:
        with database_connection() as conn:
            row = conn.execute("SELECT ip FROM access_requests WHERE id = ?", (req_id,)).fetchone()
            if not row:
                return jsonify({'status': 'error', 'message': 'Request not found'}), 404
            client_ip = row[0]

            if decision == 'approve':
                token = secrets.token_hex(24)
                conn.execute(
                    "UPDATE access_requests SET status = 'approved', token = ?, duration_seconds = ?, resolved_at = ? WHERE id = ?",
                    (token, duration_sec, now, req_id)
                )
                conn.execute(
                    "INSERT OR REPLACE INTO active_sessions (token, ip, duration_seconds, expires_at, created_at, status) VALUES (?, ?, ?, ?, ?, 'active')",
                    (token, client_ip, duration_sec, expires_at, now)
                )
                return jsonify({'status': 'ok', 'decision': 'approved', 'token': token, 'duration': duration_str})
            else:
                conn.execute(
                    "UPDATE access_requests SET status = 'denied', resolved_at = ? WHERE id = ?",
                    (now, req_id)
                )
                return jsonify({'status': 'ok', 'decision': 'denied'})
    except Exception as ex:
        return jsonify({'status': 'error', 'message': str(ex)}), 500

@app.route('/api/access/sessions', methods=['GET'])
def get_active_sessions():
    if not g.get('is_admin'):
        return jsonify({'status': 'forbidden'}), 403
    try:
        with database_connection() as conn:
            rows = conn.execute(
                "SELECT token, ip, duration_seconds, expires_at, created_at, status FROM active_sessions WHERE status = 'active' ORDER BY created_at DESC"
            ).fetchall()
        now = time.time()
        sessions = []
        for r in rows:
            token, ip, duration_sec, exp, created_at, status = r
            if exp > 0 and now > exp:
                continue
            sessions.append({
                'token': token,
                'token_short': token[:8] + '...',
                'ip': ip,
                'duration_seconds': duration_sec,
                'expires_at': exp,
                'time_remaining': max(0, int(exp - now)) if exp > 0 else -1,
                'created_at': created_at
            })
        return jsonify({'sessions': sessions, 'count': len(sessions)})
    except Exception as ex:
        return jsonify({'status': 'error', 'message': str(ex)}), 500

@app.route('/api/access/sessions/<token>', methods=['DELETE'])
def terminate_session(token):
    if not g.get('is_admin'):
        return jsonify({'status': 'forbidden'}), 403
    try:
        with database_connection() as conn:
            conn.execute("UPDATE active_sessions SET status = 'revoked' WHERE token = ?", (token,))
        return jsonify({'status': 'ok', 'message': 'Session revoked successfully.'})
    except Exception as ex:
        return jsonify({'status': 'error', 'message': str(ex)}), 500

@app.route('/api/library/stats', methods=['GET'])
def get_stats():
    with LIBRARY_LOCK:
        tracks = list(LIBRARY.values())
    total_tracks = len(tracks)
    total_duration = sum(t.get('duration', 0.0) for t in tracks)
    total_size = sum(t.get('file_size', 0) for t in tracks)
    artists = set(t.get('artist', 'Unknown Artist') for t in tracks)
    albums = set((t.get('artist', 'Unknown Artist'), t.get('album', 'Unknown Album')) for t in tracks)
    return jsonify({
        'totalTracks': total_tracks,
        'totalDuration': total_duration,
        'totalArtists': len(artists),
        'totalAlbums': len(albums),
        'totalSize': total_size
    })

@app.route('/api/keep_awake', methods=['GET', 'POST'])
def keep_awake_heartbeat():
    """Client keep-awake heartbeat: inhibits system display sleep and resets screensaver timers."""
    if sys.platform.startswith('linux'):
        try:
            if os.environ.get('DISPLAY') or os.environ.get('WAYLAND_DISPLAY'):
                subprocess.run(['xset', 's', 'off'], capture_output=True, timeout=1)
                subprocess.run(['xset', '-dpms'], capture_output=True, timeout=1)
                subprocess.run(['xset', 's', 'noblank'], capture_output=True, timeout=1)
                subprocess.run(['xdg-screensaver', 'reset'], capture_output=True, timeout=1)
        except Exception:
            pass
    return jsonify({'status': 'active', 'timestamp': time.time()})

# ── Safe Folder Management Endpoints ────────────────────────────────────────
@app.route('/api/safe-folder', methods=['GET', 'POST'])
def manage_safe_folder():
    """Get or update user safe download directory."""
    if request.method == 'GET':
        active = get_active_safe_folder()
        default = safe_folder.get_default_safe_folder()
        return jsonify({'folder': active, 'default': default})

    data = request.get_json(silent=True) or {}
    new_path = data.get('folder', '').strip()
    if not new_path:
        new_path = safe_folder.get_default_safe_folder()

    ok, res = safe_folder.is_safe_path(new_path)
    if not ok:
        return jsonify({'status': 'error', 'message': res}), 400

    save_state('safe_folder', res)
    return jsonify({'status': 'ok', 'folder': res})

# ── Library Scanner ─────────────────────────────────────────────────────────
@app.route('/api/scan', methods=['POST'])
def trigger_scan():
    data = request.json or {}
    folder_path = data.get('folder_path', '').strip()
    if not folder_path:
        return jsonify({'status': 'error', 'message': 'No folder path provided'}), 400
        
    if not os.path.exists(folder_path) or not os.path.isdir(folder_path):
        return jsonify({'status': 'error', 'message': 'Directory path does not exist on server'}), 400

    if scanner.SCAN_STATE['status'] == 'scanning':
        return jsonify({'status': 'error', 'message': 'A folder scan is already in progress'}), 400

    with scanner.scan_lock:
        scanner.SCAN_STATE.update({
            'status': 'scanning',
            'total': 0,
            'scanned': 0,
            'current_file': 'Starting scan...',
            'errors': 0,
            'elapsed': 0,
        })

    def run_scan():
        scanner.scan_directory_recursive(folder_path, LIBRARY)
        save_library()

    thread = threading.Thread(target=run_scan)
    thread.daemon = True
    thread.start()

    return jsonify({'status': 'ok', 'message': 'Scan successfully initiated.'})

@app.route('/api/scan/status', methods=['GET'])
def scan_status():
    def event_stream():
        while True:
            with scanner.scan_lock:
                state = scanner.SCAN_STATE.copy()
            yield f"data: {json.dumps(state)}\n\n"
            if state['status'] in ('done', 'error', 'idle'):
                break
            time.sleep(0.5)
    return Response(event_stream(), mimetype="text/event-stream")

@app.route('/api/folders', methods=['GET'])
def explore_folders():
    path = request.args.get('path', '').strip()
    return jsonify(scanner.get_directory_listing(path))

@app.route('/api/auto_search', methods=['GET'])
def auto_search():
    results = scanner.auto_search_mp3_folders()
    return jsonify({'folders': results})

# Background auto-download tracking for streamed online songs (saved to server Safe Folder only)
_stream_download_inflight = set()
_stream_download_lock = threading.Lock()


def _download_streamed_track_async(video_id: str):
    """Download a streamed online track to the server's Safe Folder (Music/AquaMusic) in background."""
    if not video_id:
        return
    with _stream_download_lock:
        if video_id in _stream_download_inflight:
            return
        _stream_download_inflight.add(video_id)

    def _run():
        try:
            safe_dir = get_active_safe_folder()
            if downloader.find_downloaded_file(video_id, safe_dir):
                return
            downloader.download_track(
                video_id=video_id,
                download_dir=safe_dir,
                on_complete_callback=lambda fp, vid: auto_import_downloaded_track(fp, vid),
                update_status=False,
            )
        except Exception as exc:
            print(f"[StreamCache] Background save error for {video_id}: {exc}")
        finally:
            with _stream_download_lock:
                _stream_download_inflight.discard(video_id)

    threading.Thread(target=_run, daemon=True, name=f"stream-save-{video_id[:8]}").start()


# ── Unified Audio Streamer (Local Files + Online YouTube Proxy) ─────────────
@app.route('/api/stream/<track_id>', methods=['GET', 'HEAD', 'OPTIONS'])
def stream_audio(track_id):
    """
    Stream audio with HTTP Range support.
    1. Responds to CORS preflights immediately.
    2. If local track or downloaded file exists, streams natively via send_file.
    3. If online track, proxies direct stream URL from YouTube CDN with Range support.
    """
    if request.method == 'OPTIONS':
        resp = Response('', 200)
        resp.headers['Access-Control-Allow-Origin'] = '*'
        resp.headers['Access-Control-Allow-Methods'] = 'GET, HEAD, OPTIONS'
        resp.headers['Access-Control-Allow-Headers'] = 'Range, Content-Type, Authorization, Accept'
        resp.headers['Access-Control-Max-Age'] = '86400'
        return resp

    local_path = None

    # Check memory library first
    with LIBRARY_LOCK:
        if track_id in LIBRARY:
            local_path = LIBRARY[track_id].get('path')

    # If not in memory library or path doesn't exist, check Safe Folder
    if not local_path or not os.path.exists(local_path):
        safe_dir = get_active_safe_folder()
        found = downloader.find_downloaded_file(track_id, safe_dir)
        if found and os.path.exists(found):
            local_path = found

    # ── Option A: Stream Local File on Disk ──
    if local_path and os.path.exists(local_path):
        mime = get_mime(local_path)
        resp = send_file(local_path, mimetype=mime, conditional=True)
        resp.headers['Accept-Ranges'] = 'bytes'
        resp.headers['Access-Control-Allow-Origin'] = '*'
        resp.headers['Access-Control-Allow-Headers'] = 'Range, Content-Type'
        resp.headers['Access-Control-Expose-Headers'] = 'Content-Range, Content-Length, Accept-Ranges'
        return resp

    # Guard: 32-character hex ID belongs to local library, do not forward to YouTube
    if len(track_id) == 32 and all(c in '0123456789abcdefABCDEF' for c in track_id):
        return jsonify({"error": "Local audio file not found on disk"}), 404

    # ── Option B: Proxy Online YouTube Stream ──
    stream_info = extractor.get_stream_url(track_id)
    if not stream_info or not stream_info.get("url"):
        return jsonify({"error": "Could not extract stream URL for track"}), 404

    mime_map = {
        "webm": "audio/webm",
        "m4a": "audio/mp4",
        "mp4": "audio/mp4",
        "opus": "audio/ogg",
        "ogg": "audio/ogg",
        "mp3": "audio/mpeg",
    }

    def _build_upstream_headers(info_dict, range_header):
        headers = {
            "User-Agent": "Mozilla/5.0 (X11; Linux x86_64; rv:128.0) Gecko/20100101 Firefox/128.0",
            "Referer": "https://www.youtube.com/",
            "Origin": "https://www.youtube.com",
        }
        extracted_headers = info_dict.get("http_headers") or {}
        for k, v in extracted_headers.items():
            if v and k.lower() not in ("host", "range"):
                headers[k] = v
        if range_header:
            headers["Range"] = range_header
        return headers

    stream_url = stream_info["url"]
    ext = stream_info.get("ext", "webm")
    content_type = mime_map.get(ext, "audio/webm")
    range_hdr = request.headers.get("Range")
    upstream_headers = _build_upstream_headers(stream_info, range_hdr)

    try:
        upstream = _stream_session.get(
            stream_url,
            headers=upstream_headers,
            stream=True,
            timeout=(8, 60),
        )

        # If upstream URL expired or was blocked (403/404/410), refresh stream URL once
        if upstream.status_code >= 400:
            print(f"[Stream] Upstream returned {upstream.status_code} for {track_id}, refreshing stream info...")
            upstream.close()
            extractor.invalidate_stream_url(track_id)
            refreshed = extractor.get_stream_url(track_id, force_refresh=True)
            if refreshed and refreshed.get("url"):
                stream_url = refreshed["url"]
                ext = refreshed.get("ext", ext)
                content_type = mime_map.get(ext, "audio/webm")
                refresh_headers = _build_upstream_headers(refreshed, range_hdr)

                upstream = _stream_session.get(
                    stream_url,
                    headers=refresh_headers,
                    stream=True,
                    timeout=(8, 60),
                )

        if upstream.status_code >= 400:
            err_code = upstream.status_code
            upstream.close()
            return jsonify({"error": f"Upstream streaming failed with HTTP {err_code}"}), 502

        if request.method == 'GET':
            _download_streamed_track_async(track_id)

        resp_headers = {
            "Content-Type": content_type,
            "Accept-Ranges": "bytes",
            "Cache-Control": "no-cache",
            "X-Content-Type-Options": "nosniff",
            "Access-Control-Allow-Origin": "*",
            "Access-Control-Allow-Headers": "Range, Content-Type, Authorization, Accept, X-Requested-With",
            "Access-Control-Expose-Headers": "Content-Range, Content-Length, Accept-Ranges",
        }

        if upstream.headers.get("Content-Length"):
            resp_headers["Content-Length"] = upstream.headers["Content-Length"]
        if upstream.headers.get("Content-Range"):
            resp_headers["Content-Range"] = upstream.headers["Content-Range"]

        def generate_proxy():
            try:
                for chunk in upstream.iter_content(chunk_size=128 * 1024):
                    if chunk:
                        yield chunk
            except (GeneratorExit, ConnectionResetError, BrokenPipeError):
                pass
            except Exception as ex:
                print(f"[Stream] Proxy interrupted for {track_id}: {ex}")
            finally:
                upstream.close()

        status_code = 206 if (range_hdr and upstream.status_code == 206) else (upstream.status_code if upstream.status_code in (200, 206) else 200)
        return Response(generate_proxy(), status=status_code, headers=resp_headers)

    except Exception as e:
        print(f"[Stream] Upstream proxy error for {track_id}: {e}")
        return jsonify({"error": "Failed to stream online audio"}), 500

# ── Unified Cover Art & Dominant Color ──────────────────────────────────────
@app.route('/api/art/<track_id>', methods=['GET'])
def get_art(track_id):
    # 1. Try cache first
    cached = art.get_cached_art(track_id)
    if cached:
        return Response(cached[0], mimetype=cached[1], headers={"Cache-Control": "max-age=86400"})

    # 2. If in local library, extract from file
    with LIBRARY_LOCK:
        track = LIBRARY.get(track_id)

    if track and os.path.exists(track.get('path', '')):
        file_path = track['path']
        art_bytes, mime = art.extract_art(file_path)
        if art_bytes and mime:
            art.set_cached_art(track_id, art_bytes, mime)
            return Response(art_bytes, mimetype=mime, headers={"Cache-Control": "max-age=86400"})
        # Fallback to SVG
        svg = art.generate_default_art_svg(track.get('artist'), track.get('album'))
        return Response(svg, mimetype="image/svg+xml", headers={"Cache-Control": "max-age=86400"})

    # 3. If online track, fetch YouTube thumbnail
    art_bytes, mime = art.fetch_online_art(track_id)
    if art_bytes and mime:
        return Response(art_bytes, mimetype=mime, headers={"Cache-Control": "max-age=86400"})

    # 4. Default fallback
    svg = art.generate_default_art_svg("Online", "Music")
    return Response(svg, mimetype="image/svg+xml", headers={"Cache-Control": "max-age=86400"})

@app.route('/api/art/<track_id>/dominant', methods=['GET'])
def get_art_dominant(track_id):
    if track_id == 'default':
        return jsonify({'r': 56, 'g': 189, 'b': 248, 'hex': '#38bdf8'})

    cached = art.get_cached_art(track_id)
    if cached:
        return jsonify(art.get_dominant_color(cached[0]))

    with LIBRARY_LOCK:
        track = LIBRARY.get(track_id)

    if track and os.path.exists(track.get('path', '')):
        art_bytes, _ = art.extract_art(track['path'])
        if art_bytes:
            return jsonify(art.get_dominant_color(art_bytes))

    # Try online thumbnail
    art_bytes, _ = art.fetch_online_art(track_id)
    if art_bytes:
        return jsonify(art.get_dominant_color(art_bytes))

    # Deterministic fallback color (defaulting to Aqua cyan if generic)
    if track_id in ('', 'default', 'unknown'):
        return jsonify({'r': 56, 'g': 189, 'b': 248, 'hex': '#38bdf8'})

    seed_str = track_id
    val = 0
    for char in seed_str:
        val = (val * 31 + ord(char)) & 0xFFFFFFFF
    hue = (val * 137) % 360
    r_f, g_f, b_f = colorsys.hsv_to_rgb(hue / 360.0, 0.75, 0.75)
    r, g, b = int(r_f * 255), int(g_f * 255), int(b_f * 255)
    return jsonify({'r': r, 'g': g, 'b': b, 'hex': f"#{r:02x}{g:02x}{b:02x}"})

# ── Unified Waveform Endpoint ───────────────────────────────────────────────
@app.route('/api/waveform/<track_id>', methods=['GET'])
def get_waveform(track_id):
    with LIBRARY_LOCK:
        track = LIBRARY.get(track_id)

    if track and os.path.exists(track.get('path', '')):
        samples = waveform.generate_waveform_samples(track['path'])
    else:
        # Check if downloaded in safe folder
        found = downloader.find_downloaded_file(track_id, get_active_safe_folder())
        if found and os.path.exists(found):
            samples = waveform.generate_waveform_samples(found)
        else:
            # Deterministic waveform from video ID
            samples = waveform.generate_waveform_samples(track_id)

    return jsonify(samples)

# ── Multi-Tier Lyrics Engine (Local LRC + Offline Cache + Tags + LRCLIB) ────
@app.route('/api/lyrics/<track_id>', methods=['GET'])
def get_lyrics(track_id):
    req_title = (request.args.get('title') or '').strip()
    req_artist = (request.args.get('artist') or '').strip()

    title = req_title or None
    artist = req_artist or None
    local_path = None

    with LIBRARY_LOCK:
        track = LIBRARY.get(track_id)
        if track:
            title = title or track.get('title')
            artist = artist or track.get('artist')
            local_path = track.get('path')

    if not local_path or not os.path.exists(local_path):
        found = downloader.find_downloaded_file(track_id, get_active_safe_folder())
        if found and os.path.exists(found):
            local_path = found

    def _is_lrc_content_plausible(content: str) -> bool:
        if not content or not title:
            return True
        ti_m = re.search(r'\[ti:(.*?)\]', content, re.IGNORECASE)
        ar_m = re.search(r'\[ar:(.*?)\]', content, re.IGNORECASE)
        c_title = ti_m.group(1).strip() if ti_m else ''
        c_artist = ar_m.group(1).strip() if ar_m else ''
        if c_title or c_artist:
            return LyricsEngine.is_plausible_match(
                target_title=title,
                target_artist=artist or '',
                cand_title=c_title or title,
                cand_artist=c_artist or (artist or '')
            )
        return True

    # 1. Check local companion .lrc file next to audio file
    if local_path and os.path.exists(local_path):
        base_no_ext = os.path.splitext(local_path)[0]
        lrc_path = base_no_ext + '.lrc'
        if os.path.exists(lrc_path):
            try:
                with open(lrc_path, 'r', encoding='utf-8', errors='ignore') as f:
                    c = f.read()
                    if _is_lrc_content_plausible(c):
                        return jsonify({'type': 'lrc', 'content': c, 'offline_cached': True})
                    else:
                        print(f"[Lyrics] Purging mismatched local companion LRC: {lrc_path}")
                        try: os.remove(lrc_path)
                        except OSError: pass
            except Exception as e:
                print(f"[Lyrics] Failed reading local LRC: {e}")

    # 2. Check offline persistent cache directory ($APP_DATA_DIR/lyrics/<track_id>.lrc / .txt)
    cache_lrc = LYRICS_CACHE_DIR / f"{track_id}.lrc"
    if cache_lrc.exists():
        try:
            with open(cache_lrc, 'r', encoding='utf-8', errors='ignore') as f:
                c = f.read()
                if _is_lrc_content_plausible(c):
                    return jsonify({'type': 'lrc', 'content': c, 'offline_cached': True})
                else:
                    print(f"[Lyrics] Purging mismatched cached LRC: {cache_lrc}")
                    try: os.remove(cache_lrc)
                    except OSError: pass
        except Exception as e:
            print(f"[Lyrics] Failed reading cached LRC: {e}")

    cache_txt = LYRICS_CACHE_DIR / f"{track_id}.txt"
    if cache_txt.exists():
        try:
            with open(cache_txt, 'r', encoding='utf-8', errors='ignore') as f:
                return jsonify({'type': 'plain', 'content': f.read(), 'offline_cached': True})
        except Exception as e:
            print(f"[Lyrics] Failed reading cached text lyrics: {e}")

    # Also check slug cache if title & artist known
    slug_key = None
    if title:
        clean_slug = re.sub(r'[^a-zA-Z0-9_\-]+', '_', f"{artist or ''}_{title}".lower()).strip('_')
        if clean_slug:
            slug_key = clean_slug
            slug_lrc = LYRICS_CACHE_DIR / f"slug_{clean_slug}.lrc"
            if slug_lrc.exists():
                try:
                    with open(slug_lrc, 'r', encoding='utf-8', errors='ignore') as f:
                        c = f.read()
                        if _is_lrc_content_plausible(c):
                            return jsonify({'type': 'lrc', 'content': c, 'offline_cached': True})
                        else:
                            print(f"[Lyrics] Purging mismatched slug LRC: {slug_lrc}")
                            try: os.remove(slug_lrc)
                            except OSError: pass
                except Exception:
                    pass

    # 3. Check embedded tags
    if local_path and os.path.exists(local_path):
        try:
            audio = File(local_path)
            if audio is not None:
                if local_path.lower().endswith('.mp3') and audio.tags:
                    uslt = [v for k, v in audio.tags.items() if k.startswith('USLT')]
                    if uslt:
                        content = str(uslt[0])
                        # Cache embedded lyrics offline
                        try:
                            with open(cache_txt, 'w', encoding='utf-8') as f:
                                f.write(content)
                        except Exception:
                            pass
                        return jsonify({'type': 'plain', 'content': content, 'offline_cached': True})
                elif isinstance(audio, (FLAC, OggVorbis)) and audio.tags:
                    for k in ['LYRICS', 'lyrics']:
                        if k in audio.tags and audio.tags[k]:
                            content = audio.tags[k][0]
                            try:
                                with open(cache_txt, 'w', encoding='utf-8') as f:
                                    f.write(content)
                            except Exception:
                                pass
                            return jsonify({'type': 'plain', 'content': content, 'offline_cached': True})
                elif isinstance(audio, MP4) and audio.tags:
                    if '\xa9lyr' in audio.tags and audio.tags['\xa9lyr']:
                        content = audio.tags['\xa9lyr'][0]
                        try:
                            with open(cache_txt, 'w', encoding='utf-8') as f:
                                f.write(content)
                        except Exception:
                            pass
                        return jsonify({'type': 'plain', 'content': content, 'offline_cached': True})
        except Exception as e:
            print(f"[Lyrics] Embedded tag error: {e}")

    # 4. If online track or local track missing lyrics, fetch from 4-tier LyricsEngine
    if not title:
        info = extractor.get_track_info(track_id)
        if info:
            title = info.get('title')
            artist = info.get('artist')
    if title:
        duration = 0.0
        with LIBRARY_LOCK:
            if track_id in LIBRARY:
                duration = LIBRARY[track_id].get('duration', 0.0)

        res = LyricsEngine.fetch_synced_lyrics(title, artist or '', duration)
        if res and res.get('type') in ('lrc', 'plain') and res.get('content'):
            l_type = res['type']
            content = res['content']
            ext = '.lrc' if l_type == 'lrc' else '.txt'
            # Persist permanently to disk cache for offline playback
            try:
                target_cache = LYRICS_CACHE_DIR / f"{track_id}{ext}"
                with open(target_cache, 'w', encoding='utf-8') as f:
                    f.write(content)
                if slug_key:
                    with open(LYRICS_CACHE_DIR / f"slug_{slug_key}{ext}", 'w', encoding='utf-8') as f:
                        f.write(content)
                if local_path and os.path.exists(local_path):
                    base_no_ext = os.path.splitext(local_path)[0]
                    with open(base_no_ext + ext, 'w', encoding='utf-8') as f:
                        f.write(content)
                save_state(f'offline_lrc_{track_id}', {'type': l_type, 'content': content, 'provider': res.get('provider')})
            except Exception as ex:
                print(f"[Lyrics] Error caching {l_type} lyrics to disk ({res.get('provider')}): {ex}")

            return jsonify({
                'type': l_type,
                'content': content,
                'provider': res.get('provider'),
                'offline_cached': True
            })

    return jsonify({'type': 'none', 'content': '', 'offline_cached': False})

@app.route('/api/lyrics/search', methods=['GET', 'POST'])
def search_lyrics_candidates():
    """Search for synchronized lyrics across all providers (LRCLIB, NetEase, Kugou, Megalobiz)."""
    if request.method == 'POST':
        data = request.get_json(silent=True) or {}
        title = data.get('title', '')
        artist = data.get('artist', '')
        try:
            duration = float(data.get('duration', 0.0) or 0.0)
        except Exception:
            duration = 0.0
        query = data.get('query', '')
    else:
        title = request.args.get('title', '')
        artist = request.args.get('artist', '')
        try:
            duration = float(request.args.get('duration', 0.0) or 0.0)
        except Exception:
            duration = 0.0
        query = request.args.get('query', '')

    candidates = LyricsEngine.search_all_candidates(title, artist, duration, query)
    return jsonify({
        'status': 'ok',
        'candidates': candidates,
        'count': len(candidates)
    })

@app.route('/api/lyrics/<track_id>', methods=['POST'])
def save_offline_lyrics(track_id):
    """Save lyrics into permanent local offline storage for future offline playback."""
    data = request.get_json(silent=True) or {}
    content = (data.get('content') or '').strip()
    l_type = data.get('type', 'lrc')
    title = (data.get('title') or '').strip()
    artist = (data.get('artist') or '').strip()

    if not content:
        return jsonify({'status': 'error', 'message': 'No lyrics content provided'}), 400

    ext = '.lrc' if l_type == 'lrc' else '.txt'
    cache_path = LYRICS_CACHE_DIR / f"{track_id}{ext}"
    try:
        with open(cache_path, 'w', encoding='utf-8') as f:
            f.write(content)
        if title:
            clean_slug = re.sub(r'[^a-zA-Z0-9_\-]+', '_', f"{artist}_{title}".lower()).strip('_')
            if clean_slug:
                with open(LYRICS_CACHE_DIR / f"slug_{clean_slug}{ext}", 'w', encoding='utf-8') as f:
                    f.write(content)
    except Exception as e:
        print(f"[Lyrics] Error writing offline lyrics: {e}")

    # Also save companion .lrc beside local file if track has a local file
    local_path = None
    with LIBRARY_LOCK:
        track = LIBRARY.get(track_id)
        if track:
            local_path = track.get('path')

    if not local_path or not os.path.exists(local_path):
        found = downloader.find_downloaded_file(track_id, get_active_safe_folder())
        if found and os.path.exists(found):
            local_path = found

    if local_path and os.path.exists(local_path) and l_type == 'lrc':
        base_no_ext = os.path.splitext(local_path)[0]
        try:
            with open(base_no_ext + '.lrc', 'w', encoding='utf-8') as f:
                f.write(content)
        except Exception:
            pass

    return jsonify({'status': 'ok', 'track_id': track_id, 'offline_cached': True})

# ── Admin Lyrics Analyzer & Online Batch Fetcher ────────────────────────────
_lyrics_batch_lock = threading.Lock()
_lyrics_batch_status = {
    'running': False,
    'total': 0,
    'current': 0,
    'found': 0,
    'not_found': 0,
    'percent': 0.0
}

@app.route('/api/lyrics/analyze', methods=['GET'])
def analyze_lyrics():
    """Analyze all tracks in library to inspect synchronized lyrics coverage."""
    with LIBRARY_LOCK:
        tracks = list(LIBRARY.values())
    total = len(tracks)
    has_lrc = 0
    missing = []

    for t in tracks:
        tid = t.get('id')
        tpath = t.get('path', '')
        found = False
        if tpath and os.path.exists(tpath):
            lrc_cand = os.path.splitext(tpath)[0] + '.lrc'
            if os.path.exists(lrc_cand):
                found = True

        if not found:
            cache_lrc = LYRICS_CACHE_DIR / f"{tid}.lrc"
            if cache_lrc.exists():
                found = True

        if not found:
            try:
                with database_connection() as conn:
                    row = conn.execute("SELECT 1 FROM app_state WHERE key = ?", (f'offline_lrc_{tid}',)).fetchone()
                    if row:
                        found = True
            except Exception:
                pass

        if found:
            has_lrc += 1
        else:
            missing.append({
                'id': tid,
                'title': t.get('title', 'Unknown'),
                'artist': t.get('artist', 'Unknown')
            })

    return jsonify({
        'total': total,
        'has_lyrics': has_lrc,
        'missing_lyrics': len(missing),
        'percentage': round((has_lrc / total * 100), 1) if total else 0.0,
        'missing_sample': missing[:50]
    })

@app.route('/api/lyrics/batch-fetch', methods=['POST'])
def batch_fetch_lyrics():
    """Batch fetch online synchronized lyrics for all tracks lacking them."""
    if not g.get('is_admin'):
        return jsonify({'status': 'forbidden'}), 403

    global _lyrics_batch_status
    with _lyrics_batch_lock:
        if _lyrics_batch_status.get('running'):
            return jsonify({'status': 'busy', 'message': 'Batch fetch already active.'})
        _lyrics_batch_status = {
            'running': True,
            'total': 0,
            'current': 0,
            'found': 0,
            'not_found': 0,
            'percent': 0.0
        }

    from concurrent.futures import ThreadPoolExecutor

    def _worker():
        global _lyrics_batch_status
        with LIBRARY_LOCK:
            tracks = list(LIBRARY.values())

        to_fetch = []
        for t in tracks:
            tpath = t.get('path', '')
            has_lyrics = False
            if tpath and os.path.exists(tpath):
                if os.path.exists(os.path.splitext(tpath)[0] + '.lrc'):
                    has_lyrics = True
            if not has_lyrics and (LYRICS_CACHE_DIR / f"{t.get('id')}.lrc").exists():
                has_lyrics = True
            if not has_lyrics:
                to_fetch.append(t)

        total = len(to_fetch)
        with _lyrics_batch_lock:
            _lyrics_batch_status['total'] = total

        found_count = 0
        not_found_count = 0
        processed_count = 0
        progress_lock = threading.Lock()

        def fetch_single(t):
            nonlocal found_count, not_found_count, processed_count
            tid = t.get('id')
            title = t.get('title', '')
            artist = t.get('artist', '')
            tpath = t.get('path', '')
            duration = t.get('duration', 0.0)

            res = LyricsEngine.fetch_synced_lyrics(title, artist or '', duration)
            content = res.get('content')
            l_type = res.get('type')

            with progress_lock:
                processed_count += 1
                if content and l_type in ('lrc', 'plain'):
                    found_count += 1
                    ext = '.lrc' if l_type == 'lrc' else '.txt'
                    if tpath and os.path.exists(os.path.dirname(tpath)):
                        try:
                            with open(os.path.splitext(tpath)[0] + ext, 'w', encoding='utf-8') as f:
                                f.write(content)
                        except Exception:
                            pass
                    try:
                        with open(LYRICS_CACHE_DIR / f"{tid}{ext}", 'w', encoding='utf-8') as f:
                            f.write(content)
                    except Exception:
                        pass
                    save_state(f'offline_lrc_{tid}', {'type': l_type, 'content': content, 'provider': res.get('provider')})
                else:
                    not_found_count += 1

                pct = round((processed_count / total * 100), 1) if total else 100.0
                with _lyrics_batch_lock:
                    _lyrics_batch_status['current'] = processed_count
                    _lyrics_batch_status['found'] = found_count
                    _lyrics_batch_status['not_found'] = not_found_count
                    _lyrics_batch_status['percent'] = pct

        with ThreadPoolExecutor(max_workers=3) as executor:
            for t in to_fetch:
                if not _lyrics_batch_status.get('running'):
                    break
                executor.submit(fetch_single, t)
                time.sleep(0.05)

        with _lyrics_batch_lock:
            _lyrics_batch_status['running'] = False

    threading.Thread(target=_worker, daemon=True).start()
    return jsonify({'status': 'started'})

@app.route('/api/lyrics/batch-status', methods=['GET'])
def get_lyrics_batch_status():
    with _lyrics_batch_lock:
        return jsonify(_lyrics_batch_status)

# ── Online Search & Exploration Endpoints ──────────────────────────────────
@app.route('/api/online/search', methods=['GET'])
def api_online_search():
    """
    Search YouTube Music by keyword or extract from YouTube / Playlist URL.
    Query parameter: ?q=<search term or URL>&max=15
    """
    query = request.args.get('q', '').strip()
    if not query:
        return jsonify({'type': 'search', 'query': '', 'results': []})

    max_results = request.args.get('max', 15, type=int)
    results = extractor.search(query, max_results=max_results)
    return jsonify(results)

@app.route('/api/online/track/<video_id>', methods=['GET'])
def api_online_track(video_id):
    """Retrieve metadata for a single YouTube track."""
    info = extractor.get_track_info(video_id)
    if info:
        return jsonify(info)
    return jsonify({'error': 'Track not found'}), 404

# ── Online Downloads Endpoints (Safe Folder + Direct Browser Push) ──────────
@app.route('/api/download/file/<path:track_or_video_id>', methods=['GET'])
def download_file_direct(track_or_video_id):
    """
    Streams audio file directly as a browser attachment download.
    Supports both downloaded Safe Folder files and registered local tracks.
    """
    safe_dir = get_active_safe_folder()
    filepath = None
    title = None

    # 1. Search Safe Folder
    found = downloader.find_downloaded_file(track_or_video_id, safe_dir)
    if found and os.path.exists(found):
        filepath = found

    # 2. Search local library
    if not filepath:
        with LIBRARY_LOCK:
            tr = LIBRARY.get(track_or_video_id)
            if tr and tr.get('path') and os.path.exists(tr['path']):
                filepath = tr['path']
                title = tr.get('title')

    if not filepath or not os.path.exists(filepath):
        return jsonify({'status': 'error', 'message': 'Audio file not found on server'}), 404

    filename = os.path.basename(filepath)
    if title:
        safe_title = "".join(c for c in title if c.isalnum() or c in (' ', '_', '-', '.')).strip()
        if safe_title:
            ext = os.path.splitext(filepath)[1] or '.mp3'
            if not safe_title.endswith(ext):
                filename = f"{safe_title}{ext}"
            else:
                filename = safe_title

    return send_file(
        filepath,
        as_attachment=True,
        download_name=filename,
        mimetype='audio/mpeg'
    )

@app.route('/api/download/start/<video_id>', methods=['POST'])
def start_download_track(video_id):
    """
    Start downloading a YouTube track in background into the active safe folder.
    Auto-imports into local library on completion.
    """
    safe_dir = get_active_safe_folder()

    def on_complete(filepath, vid):
        auto_import_downloaded_track(filepath, vid)

    # Check if already completed
    existing = downloader.find_downloaded_file(video_id, safe_dir)
    if existing and os.path.exists(existing):
        auto_import_downloaded_track(existing, video_id)
        return jsonify({
            'status': 'completed',
            'video_id': video_id,
            'filepath': existing,
            'download_ready': True,
            'download_url': f"/api/download/file/{video_id}",
            'filename': os.path.basename(existing)
        })

    def run():
        downloader.download_track(
            video_id=video_id,
            download_dir=safe_dir,
            on_complete_callback=on_complete,
        )

    threading.Thread(target=run, daemon=True).start()
    return jsonify({'status': 'started', 'video_id': video_id})

@app.route('/api/download/status/<video_id>', methods=['GET'])
def get_download_status(video_id):
    """Check download status for a track, including direct browser file download URL if completed."""
    stat = dict(downloader.get_download_status(video_id))
    if stat.get('status') == 'completed':
        stat['download_ready'] = True
        stat['download_url'] = f"/api/download/file/{video_id}"
    return jsonify(stat)

@app.route('/api/download/playlist', methods=['POST'])
def start_download_playlist():
    """
    Download all tracks in a YouTube playlist concurrently into a safe subfolder.
    Auto-imports tracks into library on completion.
    """
    data = request.get_json(silent=True) or {}
    playlist_url = data.get('url', '').strip()
    if not playlist_url:
        return jsonify({'status': 'error', 'message': 'No playlist URL provided'}), 400

    safe_dir = get_active_safe_folder()
    pl_id = hashlib.md5(playlist_url.encode("utf-8")).hexdigest()[:12]

    def on_track_complete(filepath, vid):
        auto_import_downloaded_track(filepath, vid)

    def run():
        downloader.download_playlist(
            playlist_url=playlist_url,
            download_dir=safe_dir,
            on_track_complete=on_track_complete,
        )

    threading.Thread(target=run, daemon=True).start()
    return jsonify({
        'status': 'started',
        'playlist_id': pl_id,
        'playlist_url': playlist_url,
        'target_folder': safe_dir
    })

@app.route('/api/download/playlist/status/<path:playlist_id_or_url>', methods=['GET'])
def get_playlist_download_status(playlist_id_or_url):
    """Check download status of an active or recent playlist download."""
    return jsonify(downloader.get_playlist_status(playlist_id_or_url))

@app.route('/api/downloads', methods=['GET'])
def get_downloads():
    """List all audio files in the active Safe Folder downloads directory."""
    safe_dir = get_active_safe_folder()
    if not os.path.exists(safe_dir):
        return jsonify({'status': 'ok', 'downloads': [], 'folder': safe_dir, 'total_size': 0, 'total_size_fmt': '0 MB'})

    results = []
    total_bytes = 0

    # Auto-prune any missing files under safe_dir that are still indexed in LIBRARY
    with LIBRARY_LOCK:
        ghost_ids = [
            tid for tid, t in list(LIBRARY.items())
            if t.get('path') and t.get('path').startswith(safe_dir) and not os.path.exists(t.get('path'))
        ]
        for tid in ghost_ids:
            LIBRARY.pop(tid, None)
            art.ART_CACHE.pop(tid, None)
    if ghost_ids:
        def _async_prune_ghosts():
            try:
                with database_connection() as connection:
                    connection.executemany('DELETE FROM tracks WHERE id = ?', [(tid,) for tid in ghost_ids])
            except Exception as e:
                print(f"[Downloads] Error pruning dead safe-dir tracks: {e}")
        threading.Thread(target=_async_prune_ghosts, daemon=True).start()

    found_files = []
    try:
        for root, dirs, files in os.walk(safe_dir):
            for fname in files:
                ext = os.path.splitext(fname)[1].lower()
                if ext in scanner.SUPPORTED_EXTENSIONS:
                    found_files.append((root, fname))
    except Exception as e:
        return jsonify({'status': 'error', 'message': str(e)}), 500

    playlists_set = set()
    for root, fname in found_files:
        full_path = os.path.join(root, fname)
        rel_dir = os.path.relpath(root, safe_dir)
        is_playlist = (rel_dir != '.' and bool(rel_dir))
        playlist_folder = rel_dir.split(os.sep)[0] if is_playlist else None
        if playlist_folder:
            playlists_set.add(playlist_folder)

        try:
            stat = os.stat(full_path)
            size = stat.st_size
            total_bytes += size
            mtime = stat.st_mtime
        except OSError:
            size = 0
            mtime = 0

        # Look up track in LIBRARY by path
        track_obj = None
        with LIBRARY_LOCK:
            for tid, t in LIBRARY.items():
                if t.get('path') == full_path:
                    track_obj = dict(t)
                    break

        if not track_obj:
            # Auto scan this downloaded file
            track_obj = scanner.scan_single_file(full_path)
            if track_obj:
                if is_playlist and (not track_obj.get('album') or track_obj.get('album') in ('Unknown Album', 'Safe Folder')):
                    track_obj['album'] = playlist_folder
                with LIBRARY_LOCK:
                    LIBRARY[track_obj['id']] = track_obj
                try:
                    with database_connection() as connection:
                        connection.execute(
                            'INSERT OR REPLACE INTO tracks (id, payload) VALUES (?, ?)',
                            (track_obj['id'], json.dumps(track_obj, ensure_ascii=False))
                        )
                except Exception as ex:
                    print(f"[Downloads] Error saving track to DB: {ex}")

        if not track_obj:
            tid = hashlib.md5(full_path.encode('utf-8')).hexdigest()
            track_obj = {
                'id': tid,
                'title': os.path.splitext(fname)[0],
                'artist': 'AquaMusic Download',
                'album': playlist_folder or 'Safe Folder',
                'duration': 0,
                'duration_fmt': '0:00',
                'path': full_path,
            }

        track_obj['file_size'] = size
        track_obj['file_size_fmt'] = f"{size / (1024 * 1024):.1f} MB" if size >= 1024 * 1024 else f"{size / 1024:.0f} KB"
        track_obj['downloaded_at'] = mtime
        track_obj['is_playlist_track'] = is_playlist
        track_obj['playlist_folder'] = playlist_folder
        if is_playlist and (not track_obj.get('album') or track_obj.get('album') in ('Unknown Album', 'Safe Folder')):
            track_obj['album'] = playlist_folder

        results.append(track_obj)

    results.sort(key=lambda x: x.get('downloaded_at', 0), reverse=True)

    def format_size(bytes_val):
        if bytes_val >= 1024 * 1024 * 1024:
            return f"{bytes_val / (1024 * 1024 * 1024):.2f} GB"
        if bytes_val >= 1024 * 1024:
            return f"{bytes_val / (1024 * 1024):.1f} MB"
        return f"{bytes_val / 1024:.0f} KB"

    singles_count = len([t for t in results if not t.get('is_playlist_track')])

    return jsonify({
        'status': 'ok',
        'downloads': results,
        'folder': safe_dir,
        'total_size': total_bytes,
        'total_size_fmt': format_size(total_bytes),
        'playlists_count': len(playlists_set),
        'singles_count': singles_count
    })

@app.route('/api/download/<track_id>', methods=['DELETE'])
def delete_downloaded_track(track_id):
    """Delete a downloaded audio file from the Safe Folder and library database."""
    target_path = None
    with LIBRARY_LOCK:
        if track_id in LIBRARY:
            target_path = LIBRARY[track_id].get('path')

    safe_dir = get_active_safe_folder()
    if not target_path or not os.path.exists(target_path):
        found = downloader.find_downloaded_file(track_id, safe_dir)
        if found and os.path.exists(found):
            target_path = found

    if target_path and os.path.exists(target_path):
        try:
            os.remove(target_path)
            print(f"[Downloads] Deleted audio file: {target_path}")

            # Also delete companion .lrc file if present
            lrc_path = os.path.splitext(target_path)[0] + ".lrc"
            if os.path.exists(lrc_path):
                try:
                    os.remove(lrc_path)
                except OSError:
                    pass

            # If inside a subfolder, remove parent subfolder if it is now empty
            parent_dir = os.path.dirname(os.path.abspath(target_path))
            if parent_dir != os.path.abspath(safe_dir):
                try:
                    remaining_files = [f for f in os.listdir(parent_dir) if not f.startswith('.')]
                    if not remaining_files:
                        os.rmdir(parent_dir)
                except OSError:
                    pass
        except Exception as e:
            return jsonify({'status': 'error', 'message': f"Could not remove file: {e}"}), 500

    with LIBRARY_LOCK:
        LIBRARY.pop(track_id, None)
        art.ART_CACHE.pop(track_id, None)
    try:
        with database_connection() as connection:
            connection.execute('DELETE FROM tracks WHERE id = ?', (track_id,))
    except Exception as e:
        print(f"[Downloads] Error removing track from DB: {e}")

    return jsonify({'status': 'ok', 'deleted_id': track_id})

# ── File System & Desktop Integration Endpoints ─────────────────────────────
@app.route('/api/reveal-file', methods=['POST'])
def reveal_file():
    """Opens the directory containing the file in the OS file manager."""
    data = request.get_json(silent=True) or {}
    path = data.get('path', '')
    track_id = data.get('track_id', '')

    if not path and track_id:
        with LIBRARY_LOCK:
            if track_id in LIBRARY:
                path = LIBRARY[track_id].get('path')

    if not path or not os.path.exists(path):
        return jsonify({'status': 'error', 'message': 'File does not exist on disk'}), 404

    folder = os.path.dirname(os.path.abspath(path))
    try:
        if shutil.which('xdg-open'):
            subprocess.Popen(['xdg-open', folder])
        elif shutil.which('gio'):
            subprocess.Popen(['gio', 'open', folder])
        return jsonify({'status': 'ok', 'folder': folder})
    except Exception as e:
        return jsonify({'status': 'error', 'message': str(e)}), 500

# ── Single Track Metadata & Tag Editing ─────────────────────────────────────
@app.route('/api/track/<track_id>', methods=['GET'])
def get_track(track_id):
    with LIBRARY_LOCK:
        if track_id not in LIBRARY:
            return "Track not found", 404
        return jsonify(LIBRARY[track_id])

@app.route('/api/tag/<track_id>', methods=['POST'])
def edit_tags(track_id):
    with LIBRARY_LOCK:
        if track_id not in LIBRARY:
            return jsonify({'status': 'error', 'message': 'Track not found in library'}), 404
        track = LIBRARY[track_id]

    data = request.json or {}
    
    success, err_msg = tagger.update_track_tags(track['path'], data)
    if not success:
        return jsonify({'status': 'error', 'message': f"Tag write failed: {err_msg}"}), 500

    art_changed = False
    if 'art_base64' in data or data.get('remove_art'):
        art_ok, art_err = tagger.update_artwork(
            track['path'], 
            art_base64=data.get('art_base64'), 
            remove_art=data.get('remove_art', False)
        )
        if art_ok:
            art.ART_CACHE.pop(track_id, None)
            art_changed = True

    with LIBRARY_LOCK:
        for field in ['title', 'artist', 'album', 'album_artist', 'year', 'genre', 'track_number', 'disc_number', 'comment', 'composer', 'bpm']:
            if field in data:
                track[field] = data[field]
        if art_changed:
            track['has_art'] = not data.get('remove_art', False)

    upsert_track_to_db(track)
    return jsonify({'status': 'ok'})

@app.route('/api/playlist/export', methods=['GET'])
def export_playlist():
    ids_str = request.args.get('ids', '')
    if not ids_str:
        return "No track IDs provided", 400
        
    ids = ids_str.split(',')
    m3u_lines = ["#EXTM3U"]
    
    with LIBRARY_LOCK:
        for track_id in ids:
            if track_id in LIBRARY:
                track = LIBRARY[track_id]
                duration = int(track.get('duration', -1))
                artist = track.get('artist', 'Unknown Artist')
                title = track.get('title', 'Unknown Title')
                path = track.get('path', '')
                m3u_lines.append(f"#EXTINF:{duration},{artist} - {title}")
                m3u_lines.append(path)
            
    m3u_content = "\n".join(m3u_lines)
    return Response(
        m3u_content,
        mimetype="audio/x-mpegurl",
        headers={"Content-Disposition": "attachment; filename=aquamusic_playlist.m3u"}
    )

@app.route('/api/playlist/import-m3u', methods=['POST'])
def import_m3u_playlist():
    """Import an M3U file or content, register/scan local tracks, and return playlist."""
    data = request.get_json(silent=True) or {}
    content = data.get('content', '')
    name = data.get('name', 'Imported Playlist')
    filepath = data.get('filepath', '')

    if filepath and os.path.exists(filepath):
        try:
            with open(filepath, 'r', encoding='utf-8', errors='ignore') as f:
                content = f.read()
            if not data.get('name'):
                name = os.path.splitext(os.path.basename(filepath))[0]
        except Exception as e:
            return jsonify({'status': 'error', 'message': f"Failed reading file: {e}"}), 400

    if not content:
        return jsonify({'status': 'error', 'message': 'No M3U content provided'}), 400

    lines = [line.strip() for line in content.splitlines() if line.strip()]
    track_ids = []
    tracks_to_insert = []
    base_dir = os.path.dirname(filepath) if filepath else os.path.expanduser('~')

    for line in lines:
        if line.startswith('#'):
            continue
        p = line
        if not os.path.isabs(p):
            p = os.path.normpath(os.path.join(base_dir, p))
        if not os.path.exists(p):
            continue
        ext = os.path.splitext(p)[1].lower()
        if ext not in scanner.SUPPORTED_EXTENSIONS:
            continue

        existing_track = None
        with LIBRARY_LOCK:
            for tid, tr in LIBRARY.items():
                if tr.get('path') == p:
                    existing_track = tr
                    break

        if existing_track:
            track_ids.append(existing_track['id'])
        else:
            tr = scanner.scan_single_file(p)
            if tr:
                with LIBRARY_LOCK:
                    LIBRARY[tr['id']] = tr
                tracks_to_insert.append((tr['id'], json.dumps(tr, ensure_ascii=False)))
                track_ids.append(tr['id'])

    if tracks_to_insert:
        try:
            with database_connection() as connection:
                connection.executemany('INSERT OR REPLACE INTO tracks (id, payload) VALUES (?, ?)', tracks_to_insert)
        except Exception as ex:
            print(f"[M3U Import] Error saving tracks: {ex}")

    return jsonify({
        'status': 'ok',
        'name': name,
        'track_ids': track_ids,
        'count': len(track_ids)
    })

# ── Self-Explanatory Custom Error Handlers ─────────────────────────────────
@app.errorhandler(404)
def handle_404(e):
    if request.path.startswith('/api/'):
        return jsonify({'status': 'error', 'code': 404, 'message': 'Audio track, album, or API route not found.'}), 404
    return render_template('error.html',
        error_code=404,
        error_title="Page or Audio Not Found",
        error_message="The requested track, album, or page could not be located in your AquaMusic collection."
    ), 404

@app.errorhandler(500)
def handle_500(e):
    if request.path.startswith('/api/'):
        return jsonify({'status': 'error', 'code': 500, 'message': 'Internal audio server error. Please check server logs.'}), 500
    return render_template('error.html',
        error_code=500,
        error_title="Internal Server Error",
        error_message="AquaMusic encountered an internal processing error. The server is still running; try refreshing the page."
    ), 500

@app.errorhandler(502)
def handle_502(e):
    if request.path.startswith('/api/'):
        return jsonify({'status': 'error', 'code': 502, 'message': 'Bad Gateway: upstream streaming service unreachable.'}), 502
    return render_template('error.html',
        error_code=502,
        error_title="Bad Gateway / Proxy Error",
        error_message="AquaMusic could not reach the upstream audio provider or network gateway. Check your internet connection."
    ), 502

@app.errorhandler(403)
def handle_403(e):
    if request.path.startswith('/api/'):
        return jsonify({'status': 'error', 'code': 403, 'message': 'Forbidden: Administrative permissions required on host.'}), 403
    return render_template('error.html',
        error_code=403,
        error_title="Access Forbidden",
        error_message="This action or port requires administrative permissions on the Host machine."
    ), 403

@app.after_request
def add_server_timing_header(response):
    response.headers['Server-Timing'] = 'app;desc="AquaMusic";dur=1.0, db;dur=0.5'
    if request.path.startswith('/static/'):
        response.headers['Cache-Control'] = 'public, max-age=86400'
    return response


def disable_linux_display_sleep():
    """Inhibit X11/DPMS display sleep on Linux host if display is attached."""
    if sys.platform.startswith('linux'):
        try:
            if os.environ.get('DISPLAY') or os.environ.get('WAYLAND_DISPLAY'):
                subprocess.run(['xset', 's', 'off'], capture_output=True, timeout=1)
                subprocess.run(['xset', '-dpms'], capture_output=True, timeout=1)
                subprocess.run(['xset', 's', 'noblank'], capture_output=True, timeout=1)
                print('[Display] Linux X11/DPMS screen sleep disabled.')
        except Exception:
            pass

def serve_local(port=0, host='127.0.0.1'):
    """Run the private local HTTP server used by the desktop application."""
    global MAIN_SERVER_PORT
    disable_linux_display_sleep()
    try:
        _uuid = 'aquamusic-lockscreen@samson.mahakama'
        _uext = os.path.expanduser(f'~/.local/share/gnome-shell/extensions/{_uuid}')
        _sext = f'/usr/share/gnome-shell/extensions/{_uuid}'
        if os.path.exists(_sext) and not os.path.exists(_uext):
            os.makedirs(os.path.dirname(_uext), exist_ok=True)
            shutil.copytree(_sext, _uext, dirs_exist_ok=True)
        if shutil.which('gnome-extensions'):
            subprocess.run(['gnome-extensions', 'enable', _uuid], capture_output=True, timeout=2)
    except Exception:
        pass
    server = make_server(host, int(port), app, threaded=True)
    MAIN_SERVER_PORT = server.server_port

    # Auto-start Port 80 auxiliary server if network sharing is enabled
    try:
        cfg = load_share_config()
        if cfg.get('enabled'):
            start_share_server(cfg)
    except Exception as ex:
        print(f"[Sharing] Auto-start on boot error: {ex}")

    return server

if __name__ == '__main__':
    host = os.environ.get('AQUAMUSIC_HOST', '0.0.0.0')
    server = serve_local(os.environ.get('AQUAMUSIC_PORT', '5000'), host)
    port = server.server_port
    print(f'[Local] Serving AquaMusic at http://127.0.0.1:{port}')
    if host == '0.0.0.0':
        addresses = lan_addresses()
        if addresses:
            print('[LAN] Open one of these HTTP URLs on another device:')
            for address in addresses:
                print(f'      http://{address}:{port}')
    server.serve_forever()
