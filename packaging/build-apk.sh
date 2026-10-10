#!/bin/bash
set -e

PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_DIR="$PROJECT_ROOT/android"
SDK_DIR="$PROJECT_ROOT/android-sdk"
RELEASE_DIR="$PROJECT_ROOT/release"
BUILD_DIR="$ANDROID_DIR/bin"
GEN_DIR="$ANDROID_DIR/gen"
KEYSTORE="$PROJECT_ROOT/packaging/aquamusic-release.keystore"

echo "=== [1/7] Initializing Build Environment ==="
mkdir -p "$BUILD_DIR/classes" "$BUILD_DIR/dex" "$GEN_DIR" "$RELEASE_DIR"

# Extract android.jar and d8 if not extracted
if [ ! -f "$SDK_DIR/android-34/android.jar" ]; then
    echo "Extracting android-34/android.jar..."
    mkdir -p "$SDK_DIR/android-34"
    unzip -q -o "$SDK_DIR/platform-34.zip" "android-34/android.jar" -d "$SDK_DIR"
fi

if [ ! -f "$SDK_DIR/build-tools/34.0.0/d8" ]; then
    echo "Extracting build-tools 34.0.0..."
    mkdir -p "$SDK_DIR/build-tools"
    unzip -q -o "$SDK_DIR/build-tools-34.zip" -d "$SDK_DIR/build-tools"
    # Rename android-14 or directory to 34.0.0 if needed
    if [ -d "$SDK_DIR/build-tools/android-14" ] && [ ! -d "$SDK_DIR/build-tools/34.0.0" ]; then
        mv "$SDK_DIR/build-tools/android-14" "$SDK_DIR/build-tools/34.0.0"
    fi
fi

ANDROID_JAR="$SDK_DIR/android-34/android.jar"
D8="$SDK_DIR/build-tools/34.0.0/d8"
AAPT="/usr/bin/aapt"
ZIPALIGN="/usr/bin/zipalign"
APKSIGNER="/usr/bin/apksigner"

echo "Using Android JAR: $ANDROID_JAR"
echo "Using D8 Compiler: $D8"

echo "=== [1b/7] Synchronizing Web Assets & Icons ==="
mkdir -p "$ANDROID_DIR/assets/web"
rsync -a --delete "$PROJECT_ROOT/static/" "$ANDROID_DIR/assets/web/static/"
cp "$PROJECT_ROOT/templates/index.html" "$ANDROID_DIR/assets/web/index.html"

# Render official app launcher icons from favicon.svg across all Android densities
mkdir -p "$ANDROID_DIR/res/mipmap-mdpi" \
         "$ANDROID_DIR/res/mipmap-hdpi" \
         "$ANDROID_DIR/res/mipmap-xhdpi" \
         "$ANDROID_DIR/res/mipmap-xxhdpi" \
         "$ANDROID_DIR/res/mipmap-xxxhdpi" \
         "$ANDROID_DIR/res/mipmap-anydpi-v26"

convert -background "#12111A" -density 384 "$PROJECT_ROOT/static/images/favicon.svg" -resize 48x48 "$ANDROID_DIR/res/mipmap-mdpi/ic_launcher.png"
convert -background "#12111A" -density 384 "$PROJECT_ROOT/static/images/favicon.svg" -resize 72x72 "$ANDROID_DIR/res/mipmap-hdpi/ic_launcher.png"
convert -background "#12111A" -density 384 "$PROJECT_ROOT/static/images/favicon.svg" -resize 96x96 "$ANDROID_DIR/res/mipmap-xhdpi/ic_launcher.png"
convert -background "#12111A" -density 384 "$PROJECT_ROOT/static/images/favicon.svg" -resize 144x144 "$ANDROID_DIR/res/mipmap-xxhdpi/ic_launcher.png"
convert -background "#12111A" -density 384 "$PROJECT_ROOT/static/images/favicon.svg" -resize 192x192 "$ANDROID_DIR/res/mipmap-xxxhdpi/ic_launcher.png"

cp "$ANDROID_DIR/res/mipmap-mdpi/ic_launcher.png" "$ANDROID_DIR/res/mipmap-mdpi/ic_launcher_round.png"
cp "$ANDROID_DIR/res/mipmap-hdpi/ic_launcher.png" "$ANDROID_DIR/res/mipmap-hdpi/ic_launcher_round.png"
cp "$ANDROID_DIR/res/mipmap-xhdpi/ic_launcher.png" "$ANDROID_DIR/res/mipmap-xhdpi/ic_launcher_round.png"
cp "$ANDROID_DIR/res/mipmap-xxhdpi/ic_launcher.png" "$ANDROID_DIR/res/mipmap-xxhdpi/ic_launcher_round.png"
cp "$ANDROID_DIR/res/mipmap-xxxhdpi/ic_launcher.png" "$ANDROID_DIR/res/mipmap-xxxhdpi/ic_launcher_round.png"

convert -background "#12111A" -density 384 "$PROJECT_ROOT/static/images/favicon.svg" -resize 512x512 "$ANDROID_DIR/res/drawable/ic_launcher.png"
convert -background none -density 384 "$PROJECT_ROOT/static/images/favicon.svg" -resize 512x512 "$ANDROID_DIR/res/drawable/ic_favicon.png"

echo "Web assets and favicon icons synchronized from favicon.svg."

echo "=== [1c/7] Archiving Source Codes to release/aquamusic.zip ==="
mkdir -p "$RELEASE_DIR"
(cd "$PROJECT_ROOT" && zip -q -r "$RELEASE_DIR/aquamusic.zip" \
    android app.py control_panel.py core packaging static templates \
    -x "android/bin/*" "android/gen/*" "android-sdk/*" "tmp/*" ".git/*" "venv/*" "myvenv/*" "*.pyc" "__pycache__/*")
echo "Source archive updated at $RELEASE_DIR/aquamusic.zip ($(ls -lh "$RELEASE_DIR/aquamusic.zip" | awk '{print $5}'))."

echo "=== [2/7] Generating R.java via AAPT ==="
$AAPT package -f -m \
    -J "$GEN_DIR" \
    -M "$ANDROID_DIR/AndroidManifest.xml" \
    -S "$ANDROID_DIR/res" \
    -I "$ANDROID_JAR"

echo "=== [3/7] Compiling Java Sources ==="
rm -rf "$BUILD_DIR/classes"/*
find "$GEN_DIR" "$ANDROID_DIR/src" -name "*.java" > "$BUILD_DIR/sources.txt"

javac -source 11 -target 11 -XDstringConcat=inline \
    -cp "$ANDROID_JAR" \
    -d "$BUILD_DIR/classes" \
    @"$BUILD_DIR/sources.txt"

echo "Java compilation successful ($(find "$BUILD_DIR/classes" -name "*.class" | wc -l) classes generated)."

echo "=== [4/7] Compiling Classes to DEX via D8 ==="
rm -rf "$BUILD_DIR/dex"/*
$D8 --release --min-api 24 \
    --lib "$ANDROID_JAR" \
    --output "$BUILD_DIR/dex" \
    $(find "$BUILD_DIR/classes" -name "*.class")

echo "DEX compilation complete ($(ls -lh "$BUILD_DIR/dex/classes.dex" | awk '{print $5}'))."

echo "=== [5/7] Packaging Unaligned APK ==="
rm -f "$BUILD_DIR/aquamusic.unaligned.apk" "$BUILD_DIR/aquamusic.aligned.apk"

$AAPT package -f \
    -M "$ANDROID_DIR/AndroidManifest.xml" \
    -S "$ANDROID_DIR/res" \
    -A "$ANDROID_DIR/assets" \
    -I "$ANDROID_JAR" \
    -F "$BUILD_DIR/aquamusic.unaligned.apk"

# Add classes.dex into the APK root
(cd "$BUILD_DIR/dex" && $AAPT add "$BUILD_DIR/aquamusic.unaligned.apk" classes.dex)

# Add native shared libraries (static ffmpeg binaries for arm and arm64) into the APK
if [ -d "$ANDROID_DIR/lib" ]; then
    echo "Adding native libraries to APK..."
    (cd "$ANDROID_DIR" && $AAPT add "$BUILD_DIR/aquamusic.unaligned.apk" lib/*/*)
fi

echo "=== [6/7] Aligning APK with zipalign (4-byte boundary) ==="
$ZIPALIGN -f -p 4 "$BUILD_DIR/aquamusic.unaligned.apk" "$BUILD_DIR/aquamusic.aligned.apk"

echo "=== [7/7] Signing APK with apksigner ==="
if [ ! -f "$KEYSTORE" ]; then
    echo "Generating release keystore..."
    keytool -genkeypair -v \
        -keystore "$KEYSTORE" \
        -alias aquamusic \
        -keyalg RSA \
        -keysize 2048 \
        -validity 10000 \
        -storepass aquamusic123 \
        -keypass aquamusic123 \
        -dname "CN=AquaMusic, OU=Audio, O=AquaMusic, L=Nairobi, ST=Nairobi, C=KE"
fi

$APKSIGNER sign \
    --v1-signing-enabled true \
    --v2-signing-enabled true \
    --v3-signing-enabled true \
    --ks "$KEYSTORE" \
    --ks-key-alias aquamusic \
    --ks-pass pass:aquamusic123 \
    --key-pass pass:aquamusic123 \
    --out "$RELEASE_DIR/aquamusic.apk" \
    "$BUILD_DIR/aquamusic.aligned.apk"

echo "=== Verification ==="
$ZIPALIGN -c -v 4 "$RELEASE_DIR/aquamusic.apk" | tail -n 1
$APKSIGNER verify --verbose "$RELEASE_DIR/aquamusic.apk"
echo ""
echo "=== Final APK Metadata ==="
$AAPT dump badging "$RELEASE_DIR/aquamusic.apk" | grep -E "package:|application-label:|launchable-activity:"

echo ""
echo "SUCCESS: AquaMusic APK built and signed successfully at:"
ls -lh "$RELEASE_DIR/aquamusic.apk"
