#!/usr/bin/env bash
# Builds the voice part of calls (docs/calls-plan.md, step 2) and copies it here (libs/, java/; both
# git-ignored): libtgflipcalls.so = Telegram's tgcalls (LGPL-3.0) + its WebRTC (BSD) + our JNI glue
# (src/, ours), and WebRTC's Java side (org.webrtc, org.jni_zero; BSD) that the library calls into.
# Run inside WSL (Debian) from this folder, after TDLib's build.sh (it uses that SDK):  bash build.sh
# The sources come from Telegram Android (~/tga: a sparse, shallow checkout of its native folder and the
# submodules a call needs). Only their tgcalls and WebRTC go into the library: Telegram's own glue
# (voip/*.cpp, GPL) is left out (CMakeLists.txt). Their prebuilt codec and BoringSSL archives
# (prebuild/lib) are linked as they are. Needs NDK 27.2 (their version; WebRTC M159 is C++20).
# The first run downloads ~700 MB and takes a while; later runs only rebuild what changed.
# One CPU type per run: ABI=armeabi-v7a (default) or ABI=arm64-v8a (build folder ~/tgflip-calls-arm64).
set -e
ABI="${ABI:-armeabi-v7a}"
[ "$ABI" = arm64-v8a ] && SUFFIX=-arm64 || SUFFIX=
TGA_COMMIT=ac44f6f261e74c46f0775e87860fd06669e61b09  # Telegram Android, 2026-12-03
NDK_VERSION=27.2.12479018
HERE="$(cd "$(dirname "$0")" && pwd)"
SDK=~/td/example/android/SDK
NDK=$SDK/ndk/$NDK_VERSION

if [ ! -d ~/tga ]; then
  git clone -q --filter=blob:none --no-checkout https://github.com/TelegramMessenger/Telegram-Android.git ~/tga
fi
cd ~/tga
git sparse-checkout init --no-cone
printf '/TMessagesProj/jni/\n/TMessagesProj_Modules/webrtc/\n/.gitmodules\n' > .git/info/sparse-checkout
git fetch -q --depth 1 origin "$TGA_COMMIT" || true
git checkout -q "$TGA_COMMIT"
for p in tgcalls voip/webrtc third_party/absl third_party/libyuv third_party/xiph/opus third_party/boringssl \
         third_party/libsrtp third_party/sframe third_party/libvpx third_party/dav1d third_party/ffmpeg td \
         third_party/openh264; do
  git submodule update --init --depth 1 -q "TMessagesProj/jni/$p" 2>/dev/null
done

if [ ! -d "$NDK" ]; then
  yes | "$(ls -d $SDK/cmdline-tools/*/bin/sdkmanager | head -1)" --sdk_root=$SDK "ndk;$NDK_VERSION" > /dev/null
fi

# CMake's source folder: Telegram's native folder as it is (links), with our CMakeLists.txt and glue
# next to it, so the paths in their source lists (voip/..., third_party/...) work unchanged
SRC=~/tgflip-calls$SUFFIX/src
rm -rf "$SRC"
mkdir -p "$SRC"
for e in ~/tga/TMessagesProj/jni/*; do
  case "$(basename "$e")" in CMakeLists.txt) ;; *) ln -s "$e" "$SRC/" ;; esac
done
cp "$HERE/CMakeLists.txt" "$SRC/CMakeLists.txt"
ln -s "$HERE/src" "$SRC/tgflip"

cmake -S "$SRC" -B ~/tgflip-calls$SUFFIX/build -G "Unix Makefiles" \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=$ABI -DANDROID_PLATFORM=android-24 -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Release > ~/tgflip-calls$SUFFIX/cmake.log
# Gently: 4 compilers at the lowest priority, so the PC stays usable (JOBS=16 bash build.sh for speed)
nice -n 19 cmake --build ~/tgflip-calls$SUFFIX/build --target tgflipcalls -j"${JOBS:-4}" 2>&1 | grep -E "error|Error|warning: unused" | head -50 || true
test -f ~/tgflip-calls$SUFFIX/build/libtgflipcalls.so

mkdir -p "$HERE/libs/$ABI"
"$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" -o "$HERE/libs/$ABI/libtgflipcalls.so" ~/tgflip-calls$SUFFIX/build/libtgflipcalls.so
rm -rf "$HERE/java"
mkdir -p "$HERE/java"
cp -r ~/tga/TMessagesProj_Modules/webrtc/src/main/java/org "$HERE/java/"
find "$HERE/java" -name '*.md' -delete
cp ~/tga/TMessagesProj/jni/voip/webrtc/LICENSE "$HERE/java/WEBRTC-LICENSE.txt"
cp ~/tga/TMessagesProj/jni/tgcalls/LICENSE "$HERE/java/TGCALLS-LICENSE.txt"
echo "tgcalls from Telegram Android $TGA_COMMIT copied into $HERE"
ls -la "$HERE/libs/$ABI"
