#!/usr/bin/env bash
# Build the Android (ARM64) version: the patched SDK, the recompiled game as
# libmain.so, and the APK around them.
#
# usage: scripts/build-android.sh [debug|release]
#
# Run scripts/setup-linux.sh first: it fetches and patches the SDK and
# recompiles the game (build/generated), which this script reuses. Then run
# scripts/install-android-sdk.sh once for the Android SDK and NDK.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
BUILD="$ROOT/build"
ANDROID="$BUILD/android"
NDK="${ANDROID_NDK_ROOT:-$ANDROID/android-ndk-r27c}"
SDK_SRC="$BUILD/rexglue-sdk"
SDK_INSTALL="$BUILD/sdk010-android-install"
JNI="$ANDROID/jniLibs/arm64-v8a"
GRADLE_VERSION="8.9"
# libadrenotools (BSD 2-Clause) loads user-supplied Vulkan drivers such as Mesa
# Turnip without root.
ADRENOTOOLS="$BUILD/libadrenotools"
ADRENOTOOLS_REPO="https://github.com/bylaws/libadrenotools.git"
ADRENOTOOLS_COMMIT="8fae8ce254dfc1344527e05301e43f37dea2df80"
# Frame generation: GameNative's Android port of lsfg-vk 1.0.x (MIT), pinned
# to v1.0.6-android. Later lsfg-vk versions are not MIT; do not move past 1.0.x.
LSFG="$BUILD/lsfg-vk-android"
LSFG_REPO="https://github.com/GameNative/lsfg-vk-android.git"
LSFG_COMMIT="437208aad4296629bc5ebd98570f932c612a69fa"
VARIANT="${1:-debug}"
# Profile-guided optimization of the game code: FNC_PGO=generate for a
# recording build, or FNC_PGO=use FNC_PGO_PROFILE=<merged .profdata>.
JOBS="${JOBS:-$(nproc)}"

step() { printf '\n==> %s\n' "$*"; }

[ -f "$NDK/build/cmake/android.toolchain.cmake" ] ||
    { echo "Android NDK not found in $NDK; run scripts/install-android-sdk.sh" >&2; exit 1; }
[ -f "$BUILD/generated/sources.cmake" ] ||
    { echo "Recompiled game code not found; run scripts/setup-linux.sh first" >&2; exit 1; }
if git -C "$SDK_SRC" apply --check "$ROOT/patches/rexglue-sdk-android.patch" 2>/dev/null; then
    step "Applying patches/rexglue-sdk-android.patch"
    git -C "$SDK_SRC" apply "$ROOT/patches/rexglue-sdk-android.patch"
fi
if git -C "$SDK_SRC" apply --check "$ROOT/patches/rexglue-sdk-audio-pacing.patch" 2>/dev/null; then
    step "Applying patches/rexglue-sdk-audio-pacing.patch"
    git -C "$SDK_SRC" apply "$ROOT/patches/rexglue-sdk-audio-pacing.patch"
fi
if git -C "$SDK_SRC" apply --check "$ROOT/patches/rexglue-sdk-touch-pad.patch" 2>/dev/null; then
    step "Applying patches/rexglue-sdk-touch-pad.patch"
    git -C "$SDK_SRC" apply "$ROOT/patches/rexglue-sdk-touch-pad.patch"
fi
if git -C "$SDK_SRC" apply --check "$ROOT/patches/rexglue-sdk-optional-vertex-stores.patch" 2>/dev/null; then
    step "Applying patches/rexglue-sdk-optional-vertex-stores.patch"
    git -C "$SDK_SRC" apply "$ROOT/patches/rexglue-sdk-optional-vertex-stores.patch"
fi
if git -C "$SDK_SRC" apply --check "$ROOT/patches/rexglue-sdk-frame-generation.patch" 2>/dev/null; then
    step "Applying patches/rexglue-sdk-frame-generation.patch"
    git -C "$SDK_SRC" apply "$ROOT/patches/rexglue-sdk-frame-generation.patch"
fi
if git -C "$SDK_SRC" apply --check "$ROOT/patches/rexglue-sdk-android-idle-waits.patch" 2>/dev/null; then
    step "Applying patches/rexglue-sdk-android-idle-waits.patch"
    git -C "$SDK_SRC" apply "$ROOT/patches/rexglue-sdk-android-idle-waits.patch"
fi
if git -C "$SDK_SRC" apply --check "$ROOT/patches/rexglue-sdk-early-submission.patch" 2>/dev/null; then
    step "Applying patches/rexglue-sdk-early-submission.patch"
    git -C "$SDK_SRC" apply "$ROOT/patches/rexglue-sdk-early-submission.patch"
fi
if git -C "$SDK_SRC" apply --check "$ROOT/patches/rexglue-sdk-vulkan-message-limit.patch" 2>/dev/null; then
    step "Applying patches/rexglue-sdk-vulkan-message-limit.patch"
    git -C "$SDK_SRC" apply "$ROOT/patches/rexglue-sdk-vulkan-message-limit.patch"
fi

if [ ! -f "$ADRENOTOOLS/CMakeLists.txt" ]; then
    step "Fetching libadrenotools"
    git clone "$ADRENOTOOLS_REPO" "$ADRENOTOOLS"
    git -C "$ADRENOTOOLS" -c advice.detachedHead=false checkout --force "$ADRENOTOOLS_COMMIT"
    git -C "$ADRENOTOOLS" submodule update --init --recursive
fi

if [ ! -f "$LSFG/framegen/CMakeLists.txt" ]; then
    step "Fetching lsfg-vk-android"
    git clone "$LSFG_REPO" "$LSFG"
    git -C "$LSFG" -c advice.detachedHead=false checkout --force "$LSFG_COMMIT"
    git -C "$LSFG" submodule update --init --recursive
fi

toolchain=(-G Ninja -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake"
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-33 -DANDROID_STL=c++_shared
    -DCMAKE_BUILD_TYPE=Release)

step "Building the SDK for Android"
cmake -S "$SDK_SRC" -B "$BUILD/sdk010-android-arm64" "${toolchain[@]}" \
    -DCMAKE_INSTALL_PREFIX="$SDK_INSTALL" -DREXGLUE_ADRENOTOOLS_DIR="$ADRENOTOOLS" \
    -DREXGLUE_ENABLE_FSR1=ON \
    > "$BUILD/sdk010-android-configure.log"
cmake --build "$BUILD/sdk010-android-arm64" -j "$JOBS"
cmake --install "$BUILD/sdk010-android-arm64" > "$BUILD/sdk010-android-install.log"

step "Building the game library"
cmake -S "$ROOT/project" -B "$BUILD/game-android-arm64" "${toolchain[@]}" \
    -DCMAKE_PREFIX_PATH="$SDK_INSTALL" -DCMAKE_FIND_ROOT_PATH="$SDK_INSTALL" \
    -DFNC_GENERATED_DIR="$BUILD/generated" -DFNC_ENABLE_FSR1=ON \
    -DFNC_LSFG_DIR="$LSFG" \
    -DFNC_PGO="${FNC_PGO:-}" -DFNC_PGO_PROFILE="${FNC_PGO_PROFILE:-}" \
    > "$BUILD/game-android-configure.log"
cmake --build "$BUILD/game-android-arm64" -j "$JOBS"

step "Collecting the native libraries"
mkdir -p "$JNI"
cp "$BUILD/game-android-arm64/libmain.so" "$JNI/"
cp "$SDK_INSTALL/lib/librexruntime.so" "$SDK_INSTALL/lib/librexgpu-xenos.so" "$JNI/"
# libadrenotools' hook libraries, loaded from the app's library folder when a
# custom driver is in use.
for hook in libhook_impl.so libmain_hook.so libfile_redirect_hook.so libgsl_alloc_hook.so; do
    cp "$(find "$BUILD/sdk010-android-arm64" "$SDK_SRC/out/linux-arm64" -name "$hook" -print -quit)" "$JNI/"
done
cp "$NDK/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so" "$JNI/"

if [ ! -x "$ANDROID/gradle-$GRADLE_VERSION/bin/gradle" ]; then
    step "Fetching Gradle $GRADLE_VERSION"
    curl -sS -L -o "$ANDROID/gradle.zip" \
        "https://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip"
    unzip -q -o "$ANDROID/gradle.zip" -d "$ANDROID"
fi

if [ ! -f "$ANDROID/debug.keystore" ]; then
    step "Creating a debug signing key"
    keytool -genkeypair -keystore "$ANDROID/debug.keystore" -storepass android -keypass android \
        -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=FNC Reborn debug, O=FNC Reborn" > /dev/null 2>&1
fi

step "Packaging the APK ($VARIANT)"
export ANDROID_HOME="$ANDROID/sdk"
# Keep Gradle's and the Android plugin's files with the rest of the build,
# whatever HOME is.
export GRADLE_USER_HOME="$ANDROID/gradle-home"
export ANDROID_USER_HOME="$ANDROID/android-home"
task="assembleDebug"
[ "$VARIANT" = release ] && task="assembleRelease"
(cd "$ROOT/android" && "$ANDROID/gradle-$GRADLE_VERSION/bin/gradle" --no-daemon -q \
    --project-cache-dir "$ANDROID/gradle-project-cache" "$task") > "$BUILD/gradle.log" 2>&1 ||
    { tail -30 "$BUILD/gradle.log" >&2; exit 1; }
mkdir -p "$ROOT/dist"
# A release without a signing key is named app-release-unsigned.apk.
cp "$(find "$ROOT/android/app/build/outputs/apk/$VARIANT" -name '*.apk' -print -quit)" \
    "$ROOT/dist/FNCReborn-android-$VARIANT.apk"
echo "Done: $ROOT/dist/FNCReborn-android-$VARIANT.apk"
