#!/usr/bin/env bash
set -euo pipefail

# Build a lightweight XAMPP-style Debian package (Architecture: all) for AquaMusic.
# Contains:
# - AquaMusic server and desktop Control Panel GUI (Tkinter)
# - Embedded GNOME Shell Lock Screen Liquid Glass Extension
# - Extension auto-activation helper & XDG autostart entry
# - Complete system dependency specifications for streaming & downloading
# - Clean, completely silent postinst (no terminal banners)

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"
BUILD_DIR="$ROOT_DIR/build"
CACHE_DIR="$ROOT_DIR/packaging/.cache"
VERSION="${AQUAMUSIC_VERSION:-1.0.3}"
ARCH="amd64"
PACKAGE_NAME="aquamusic_${VERSION}_${ARCH}"
STAGE_DIR="$BUILD_DIR/$PACKAGE_NAME"

require_file() {
  if [[ ! -f "$1" ]]; then
    echo "Missing required asset: $1" >&2
    exit 1
  fi
}

require_file "$ROOT_DIR/static/vendor/lucide.min.js"
require_file "$ROOT_DIR/static/fonts/inter-400.woff2"
require_file "$ROOT_DIR/static/images/default-art.svg"

mkdir -p "$CACHE_DIR"

echo "--> Preparing stage directory: $STAGE_DIR"
rm -rf "$STAGE_DIR"
mkdir -p "$STAGE_DIR/DEBIAN" \
         "$STAGE_DIR/opt/aquamusic" \
         "$STAGE_DIR/opt/aquamusic/bin" \
         "$STAGE_DIR/opt/aquamusic/vendor" \
         "$STAGE_DIR/usr/bin" \
         "$STAGE_DIR/etc/xdg/autostart" \
         "$STAGE_DIR/usr/share/applications" \
         "$STAGE_DIR/usr/share/pixmaps" \
         "$STAGE_DIR/usr/share/icons/hicolor/scalable/apps" \
         "$STAGE_DIR/usr/share/icons/hicolor/256x256/apps" \
         "$STAGE_DIR/usr/share/gnome-shell/extensions/aquamusic-lockscreen@samson.mahakama"

echo "--> Staging AquaMusic application files..."
cp "$ROOT_DIR/app.py" "$STAGE_DIR/opt/aquamusic/"
cp "$ROOT_DIR/control_panel.py" "$STAGE_DIR/opt/aquamusic/"
cp "$ROOT_DIR/art.py" "$STAGE_DIR/opt/aquamusic/"
cp "$ROOT_DIR/scanner.py" "$STAGE_DIR/opt/aquamusic/"
cp "$ROOT_DIR/tagger.py" "$STAGE_DIR/opt/aquamusic/"
cp "$ROOT_DIR/waveform.py" "$STAGE_DIR/opt/aquamusic/"
cp "$ROOT_DIR/requirements.txt" "$STAGE_DIR/opt/aquamusic/"
cp -r "$ROOT_DIR/core" "$STAGE_DIR/opt/aquamusic/"
cp -r "$ROOT_DIR/templates" "$STAGE_DIR/opt/aquamusic/"
cp -r "$ROOT_DIR/static" "$STAGE_DIR/opt/aquamusic/"
find "$STAGE_DIR/opt/aquamusic" -type d -name "__pycache__" -exec rm -rf {} +

echo "--> Bundling pure-Python dependencies into /opt/aquamusic/vendor..."
PIP_BIN=""
if [[ -x "/home/samson/myvenv/bin/pip" ]]; then
  PIP_BIN="/home/samson/myvenv/bin/pip"
elif command -v pip3 >/dev/null 2>&1; then
  PIP_BIN="$(command -v pip3)"
fi

WHEEL_CACHE="$CACHE_DIR/wheels"
mkdir -p "$WHEEL_CACHE"
PURE_PY_PKGS=(
  "Flask>=3.0.0"
  "Werkzeug>=3.0.0"
  "Jinja2>=3.1.2"
  "MarkupSafe>=2.1.1"
  "itsdangerous>=2.1.2"
  "click>=8.1.3"
  "blinker>=1.6.2"
  "mutagen>=1.48.0"
  "requests>=2.28.0"
  "urllib3>=2.0.0"
  "certifi>=2024.0.0"
  "charset-normalizer>=3.0.0"
  "idna>=3.4"
  "yt-dlp>=2026.11.23"
  "yt-dlp-ejs>=0.8.0"
)

if [[ -n "$PIP_BIN" ]]; then
  if ! "$PIP_BIN" install --quiet --no-compile --upgrade --target "$STAGE_DIR/opt/aquamusic/vendor" "${PURE_PY_PKGS[@]}"; then
    echo "[!] Online pip install failed; falling back to local packaging/wheels..." >&2
    "$PIP_BIN" install --quiet --no-compile --no-index --find-links "$ROOT_DIR/packaging/wheels" --target "$STAGE_DIR/opt/aquamusic/vendor" Flask mutagen requests yt-dlp
  fi
fi
find "$STAGE_DIR/opt/aquamusic/vendor" -type d -name "__pycache__" -exec rm -rf {} +

echo "--> Bundling portable deno, node, and static ffmpeg/ffprobe into /opt/aquamusic/bin..."
DENO_SRC=""
for cand in "/home/samson/.deno/bin/deno" "$(readlink -f "$(command -v deno 2>/dev/null || true)" 2>/dev/null || true)"; do
  if [[ -n "$cand" && -f "$cand" ]]; then
    DENO_SRC="$cand"
    break
  fi
done
if [[ -z "$DENO_SRC" ]]; then
  echo "Error: portable deno binary not found" >&2
  exit 1
fi
install -m 0755 "$DENO_SRC" "$STAGE_DIR/opt/aquamusic/bin/deno"

NODE_SRC=""
for cand in "/home/samson/.nvm/versions/node/v20.20.2/bin/node" "$(ls -1 /home/samson/.nvm/versions/node/*/bin/node 2>/dev/null | tail -n 1)"; do
  if [[ -n "$cand" && -f "$cand" ]]; then
    NODE_SRC="$cand"
    break
  fi
done
if [[ -z "$NODE_SRC" ]]; then
  echo "Error: portable node binary not found" >&2
  exit 1
fi
install -m 0755 "$NODE_SRC" "$STAGE_DIR/opt/aquamusic/bin/node"

FFMPEG_CACHE="$CACHE_DIR/ffmpeg-linux"
FFMPEG_ZIP="$CACHE_DIR/ffmpeg-linux.zip"
if [[ ! -x "$FFMPEG_CACHE/ffmpeg" || ! -x "$FFMPEG_CACHE/ffprobe" ]]; then
  echo "--> Fetching static ffmpeg + ffprobe (linux amd64) into cache..."
  mkdir -p "$FFMPEG_CACHE"
  curl -fsSL "https://github.com/zackees/ffmpeg_bins/raw/main/v8.0/linux.zip" -o "$FFMPEG_ZIP"
  python3 - "$FFMPEG_ZIP" "$CACHE_DIR" << 'PYEOF'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1], "r") as zf:
    zf.extractall(sys.argv[2])
PYEOF
  mv -f "$CACHE_DIR/linux/ffmpeg" "$FFMPEG_CACHE/ffmpeg"
  mv -f "$CACHE_DIR/linux/ffprobe" "$FFMPEG_CACHE/ffprobe"
  rm -rf "$CACHE_DIR/linux" "$FFMPEG_ZIP"
  chmod 0755 "$FFMPEG_CACHE/ffmpeg" "$FFMPEG_CACHE/ffprobe"
fi
install -m 0755 "$FFMPEG_CACHE/ffmpeg" "$STAGE_DIR/opt/aquamusic/bin/ffmpeg"
install -m 0755 "$FFMPEG_CACHE/ffprobe" "$STAGE_DIR/opt/aquamusic/bin/ffprobe"

# Stage embedded GNOME Shell Lock Screen Extension
echo "--> Staging GNOME Shell Lock Screen Extension..."
EXT_STAGE="$STAGE_DIR/usr/share/gnome-shell/extensions/aquamusic-lockscreen@samson.mahakama"
cp "$ROOT_DIR/extension/aquamusic-lockscreen@samson.mahakama/metadata.json" "$EXT_STAGE/"
cp "$ROOT_DIR/extension/aquamusic-lockscreen@samson.mahakama/extension.js" "$EXT_STAGE/"
cp "$ROOT_DIR/extension/aquamusic-lockscreen@samson.mahakama/stylesheet.css" "$EXT_STAGE/"
chmod 0644 "$EXT_STAGE"/*

# Copy icons
if [[ -f "$ROOT_DIR/packaging/aquamusic.ico" ]]; then
  cp "$ROOT_DIR/packaging/aquamusic.ico" "$STAGE_DIR/opt/aquamusic/"
fi
if [[ -f "$ROOT_DIR/packaging/aquamusic.png" ]]; then
  cp "$ROOT_DIR/packaging/aquamusic.png" "$STAGE_DIR/opt/aquamusic/"
  install -m 0644 "$ROOT_DIR/packaging/aquamusic.png" "$STAGE_DIR/usr/share/pixmaps/aquamusic.png"
  install -m 0644 "$ROOT_DIR/packaging/aquamusic.png" "$STAGE_DIR/usr/share/icons/hicolor/256x256/apps/aquamusic.png"
fi

# Create executable launcher script in /usr/bin to launch Control Panel with bundled runtime
cat << 'EOF' > "$STAGE_DIR/usr/bin/aquamusic"
#!/usr/bin/env bash
export PATH="/opt/aquamusic/bin:$PATH"
export PYTHONPATH="/opt/aquamusic/vendor${PYTHONPATH:+:$PYTHONPATH}"
exec python3 /opt/aquamusic/control_panel.py "$@"
EOF
chmod 0755 "$STAGE_DIR/usr/bin/aquamusic"

# Install Port 80 network sharing proxy helper
install -m 0755 "$ROOT_DIR/packaging/aquamusic-share-port80" "$STAGE_DIR/usr/bin/aquamusic-share-port80"

# Install Lock Screen extension auto-activator and XDG autostart entry
install -m 0755 "$ROOT_DIR/packaging/aquamusic-setup-lockscreen" "$STAGE_DIR/usr/bin/aquamusic-setup-lockscreen"
install -m 0644 "$ROOT_DIR/packaging/aquamusic-lockscreen-enable.desktop" "$STAGE_DIR/etc/xdg/autostart/aquamusic-lockscreen-enable.desktop"

# Desktop integration
install -m 0644 "$ROOT_DIR/packaging/aquamusic.desktop" "$STAGE_DIR/usr/share/applications/aquamusic.desktop"
install -m 0644 "$ROOT_DIR/packaging/aquamusic.svg" "$STAGE_DIR/usr/share/icons/hicolor/scalable/apps/aquamusic.svg"

# Debian control file
sed -e "s/@VERSION@/$VERSION/" -e "s/@ARCH@/$ARCH/" \
  "$ROOT_DIR/packaging/control.in" > "$STAGE_DIR/DEBIAN/control"

# Pre-remove hook: cleanly disable extension before removal
cat << 'EOF' > "$STAGE_DIR/DEBIAN/prerm"
#!/usr/bin/env bash
set -e

UUID="aquamusic-lockscreen@samson.mahakama"

if [ "$1" = "remove" ] || [ "$1" = "upgrade" ] || [ "$1" = "deconfigure" ]; then
    if command -v gnome-extensions >/dev/null 2>&1; then
        for uid_dir in /run/user/*; do
            if [ -d "$uid_dir" ]; then
                uid=$(basename "$uid_dir")
                user_name=$(id -nu "$uid" 2>/dev/null || true)
                if [ -n "$user_name" ] && [ -S "$uid_dir/bus" ]; then
                    su - "$user_name" -c "DBUS_SESSION_BUS_ADDRESS=unix:path=$uid_dir/bus gnome-extensions disable $UUID" 2>/dev/null || true
                fi
            fi
        done
    fi
fi

exit 0
EOF
chmod 0755 "$STAGE_DIR/DEBIAN/prerm"

# Post-install hook: silent, fast, and robust (no noisy banners)
cat << 'EOF' > "$STAGE_DIR/DEBIAN/postinst"
#!/usr/bin/env bash
set -e

# 1. Update system desktop & icon databases silently
if command -v update-desktop-database >/dev/null 2>&1; then
    update-desktop-database -q /usr/share/applications || true
fi

if command -v gtk-update-icon-cache >/dev/null 2>&1; then
    gtk-update-icon-cache -q -t -f /usr/share/icons/hicolor || true
fi

# 2. Grant capability to bind Port 80 for network sharing without requiring root
if command -v setcap >/dev/null 2>&1 && command -v python3 >/dev/null 2>&1; then
    PY_BIN="$(readlink -f "$(which python3)" 2>/dev/null || true)"
    if [ -n "$PY_BIN" ] && [ -f "$PY_BIN" ]; then
        setcap 'cap_net_bind_service=+ep' "$PY_BIN" 2>/dev/null || true
    fi
fi

# 3. Deploy GNOME Lock Screen Extension to every user's personal extensions folder
UUID="aquamusic-lockscreen@samson.mahakama"
SRC_EXT="/usr/share/gnome-shell/extensions/$UUID"

if [ -d "$SRC_EXT" ]; then
    for user_home in /home/*; do
        if [ -d "$user_home" ] && [ ! -L "$user_home" ]; then
            target_user=$(stat -c '%U' "$user_home" 2>/dev/null || true)
            target_group=$(stat -c '%G' "$user_home" 2>/dev/null || true)
            if [ -n "$target_user" ] && [ "$target_user" != "root" ]; then
                dest_ext="$user_home/.local/share/gnome-shell/extensions/$UUID"
                mkdir -p "$dest_ext"
                cp -a "$SRC_EXT"/* "$dest_ext/" 2>/dev/null || true
                chown -R "$target_user:$target_group" "$user_home/.local/share/gnome-shell" 2>/dev/null || true
            fi
        fi
    done
fi

# 4. Immediate runtime activation for currently active graphical sessions
for uid_dir in /run/user/*; do
    if [ -d "$uid_dir" ]; then
        uid=$(basename "$uid_dir")
        user_name=$(id -nu "$uid" 2>/dev/null || true)
        if [ -n "$user_name" ] && [ -S "$uid_dir/bus" ]; then
            if command -v gnome-extensions >/dev/null 2>&1; then
                su - "$user_name" -c "DBUS_SESSION_BUS_ADDRESS=unix:path=$uid_dir/bus gnome-extensions enable $UUID" 2>/dev/null || true
            fi
            if command -v gsettings >/dev/null 2>&1 && command -v python3 >/dev/null 2>&1; then
                su - "$user_name" -c "DBUS_SESSION_BUS_ADDRESS=unix:path=$uid_dir/bus python3 -c \"import ast,subprocess; cur=subprocess.check_output(['gsettings','get','org.gnome.shell','enabled-extensions'],text=True).strip(); cur='[]' if cur.startswith('@as ') else cur; exts=list(ast.literal_eval(cur)); exts.append('$UUID') if '$UUID' not in exts else None; subprocess.run(['gsettings','set','org.gnome.shell','enabled-extensions',repr(exts)],check=False)\"" 2>/dev/null || true
            fi
        fi
    fi
done

exit 0
EOF
chmod 0755 "$STAGE_DIR/DEBIAN/postinst"

# Post-remove hook: cleanup
cat << 'EOF' > "$STAGE_DIR/DEBIAN/postrm"
#!/usr/bin/env bash
set -e

if [ "$1" = "remove" ] || [ "$1" = "purge" ]; then
    if command -v update-desktop-database >/dev/null 2>&1; then
        update-desktop-database -q /usr/share/applications || true
    fi
    if command -v gtk-update-icon-cache >/dev/null 2>&1; then
        gtk-update-icon-cache -q -t -f /usr/share/icons/hicolor || true
    fi
fi

exit 0
EOF
chmod 0755 "$STAGE_DIR/DEBIAN/postrm"

echo "--> Building Debian package with dpkg-deb..."
dpkg-deb --build -Zzstd -z3 --root-owner-group "$STAGE_DIR" "$BUILD_DIR/${PACKAGE_NAME}.deb"

mkdir -p "$ROOT_DIR/release"
rm -f "$ROOT_DIR/release"/aquamusic_*.deb 2>/dev/null || true
cp -a "$BUILD_DIR/${PACKAGE_NAME}.deb" "$ROOT_DIR/release/"

echo "--> Built successfully: $ROOT_DIR/release/${PACKAGE_NAME}.deb"
ls -lh "$ROOT_DIR/release"/aquamusic_*.deb
