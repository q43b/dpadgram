#!/usr/bin/env bash
# Builds libtgflipanim.so: Direct mode's animated stickers (docs/direct-mode-plan.md), what the server's
# Animated stickers module does on the PC, done on the phone. Copied into libs/ (git-ignored).
# Run inside WSL (Debian) from this folder:  bash build.sh
# Needs TDLib's build to have run once (../tdlib/build.sh): it uses the NDK that one downloaded.
# Also needs: sudo apt install git cmake make
# Libraries, all linked in statically:
#   rlottie  draws Lottie stickers (TGS), the same library the server's module uses
#   libvpx   decodes video stickers (WebM, VP9), keeping their transparency (a second VP9 stream)
#   libwebp  writes the animated WebP the app plays
# One CPU type per run: ABI=armeabi-v7a (default, the Kyocera) or ABI=arm64-v8a (every recent phone; its
# libraries are kept apart in ~/tgflip-anim-arm64). Android 7.0 (API 24) and up, like TDLib.
set -e
ABI="${ABI:-armeabi-v7a}"
RLOTTIE_COMMIT=ea06d2f29ba01b8d06c00a838d107f5e484ae59b  # Samsung/rlottie master, 2026-11
LIBVPX_TAG=v1.15.0
LIBWEBP_TAG=v1.5.0
API=24
HERE="$(cd "$(dirname "$0")" && pwd)"
NDK="$(ls -d ~/td/example/android/SDK/ndk/* | head -1)"
[ -d "$NDK" ] || { echo "No NDK: run ../tdlib/build.sh first"; exit 1; }
TOOLS="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
if [ "$ABI" = arm64-v8a ]; then
  TRIPLE=aarch64-linux-android; WORK=~/tgflip-anim-arm64; VPX_TARGET=arm64-linux-gcc; VPX_FLAGS=(); VPX_AS="$TOOLS/llvm-as"
else
  TRIPLE=armv7a-linux-androideabi; WORK=~/tgflip-anim; VPX_TARGET=armv7-linux-gcc; VPX_FLAGS=(--disable-runtime-cpu-detect --extra-cflags="-mfloat-abi=softfp -mfpu=neon"); VPX_AS="$VPX_AS"
fi
CC="$TOOLS/$TRIPLE$API-clang"
CXX="$TOOLS/$TRIPLE$API-clang++"
OUT="$WORK/out"
mkdir -p "$WORK" "$OUT/lib" "$OUT/include"
JOBS="$(nproc)"
CMAKE_ANDROID=(-DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" -DANDROID_ABI=$ABI
  -DANDROID_PLATFORM=android-$API -DANDROID_STL=c++_static -DCMAKE_BUILD_TYPE=Release
  -DBUILD_SHARED_LIBS=OFF -DCMAKE_INSTALL_PREFIX="$OUT" -DCMAKE_POSITION_INDEPENDENT_CODE=ON)

fetch() {  # folder, url, commit or tag
  [ -d "$WORK/$1" ] || git clone -q "$2" "$WORK/$1"
  git -C "$WORK/$1" fetch -q --tags origin
  git -C "$WORK/$1" checkout -q "$3"
}

fetch rlottie https://github.com/Samsung/rlottie.git "$RLOTTIE_COMMIT"
fetch libwebp https://github.com/webmproject/libwebp.git "$LIBWEBP_TAG"
fetch libvpx https://github.com/webmproject/libvpx.git "$LIBVPX_TAG"

# rlottie: no image plugin (stickers have no images), no threads of its own. Built without NEON: its
# two NEON helpers are GNU-style assembly the NDK's clang can't assemble, and the plain C ones do the
# same. Only the library is built (its examples don't link for Android), then copied by hand.
if [ ! -f "$OUT/lib/librlottie.a" ]; then
  rm -rf "$WORK/build-rlottie"
  cmake -S "$WORK/rlottie" -B "$WORK/build-rlottie" "${CMAKE_ANDROID[@]}" -DANDROID_ARM_NEON=FALSE \
    -DLOTTIE_MODULE=OFF -DLOTTIE_THREAD=OFF -DLOTTIE_CACHE=OFF -DLOTTIE_TEST=OFF
  cmake --build "$WORK/build-rlottie" --target rlottie -j"$JOBS"
  cp "$WORK/build-rlottie/librlottie.a" "$OUT/lib/"
  cp "$WORK/rlottie/inc/"*.h "$OUT/include/"
fi

# libwebp: the libraries only (libwebp, libsharpyuv, libwebpmux for the animation encoder)
if [ ! -f "$OUT/lib/libwebpmux.a" ]; then
  cmake -S "$WORK/libwebp" -B "$WORK/build-libwebp" "${CMAKE_ANDROID[@]}" \
    -DWEBP_BUILD_ANIM_UTILS=OFF -DWEBP_BUILD_CWEBP=OFF -DWEBP_BUILD_DWEBP=OFF -DWEBP_BUILD_GIF2WEBP=OFF \
    -DWEBP_BUILD_IMG2WEBP=OFF -DWEBP_BUILD_VWEBP=OFF -DWEBP_BUILD_WEBPINFO=OFF -DWEBP_BUILD_WEBPMUX=OFF \
    -DWEBP_BUILD_EXTRAS=OFF -DWEBP_ENABLE_SIMD=ON
  cmake --build "$WORK/build-libwebp" -j"$JOBS"
  cmake --install "$WORK/build-libwebp"
fi

# libvpx: the VP9 decoder only. Its "generic linux" target with the NDK's compiler (the android
# targets want an old NDK layout) and its GNU assembler (gone after NDK 23); NEON on, as on every
# ARMv7 Android phone.
if [ ! -f "$OUT/lib/libvpx.a" ]; then
  rm -rf "$WORK/build-libvpx" && mkdir -p "$WORK/build-libvpx" && cd "$WORK/build-libvpx"
  CC="$CC" CXX="$CXX" AR="$TOOLS/llvm-ar" AS="$VPX_AS" LD="$CC" STRIP="$TOOLS/llvm-strip" NM="$TOOLS/llvm-nm" \
  CROSS="" "$WORK/libvpx/configure" --target=$VPX_TARGET --prefix="$OUT" \
    --disable-examples --disable-tools --disable-docs --disable-unit-tests --disable-vp8 \
    --disable-vp9-encoder --enable-vp9-decoder --enable-pic --enable-static --disable-shared \
    --enable-neon "${VPX_FLAGS[@]}"
  make -j"$JOBS"
  make install
  cd "$HERE"
fi

# Our part: the converter and its Java door (StickerAnimator.animate)
mkdir -p "$HERE/libs/$ABI"
"$CXX" -std=c++17 -O2 -fPIC -shared -Wall -fvisibility=hidden -static-libstdc++ \
  -I"$OUT/include" "$HERE/src/tgflip_anim.cpp" -o "$HERE/libs/$ABI/libtgflipanim.so" \
  -L"$OUT/lib" -lrlottie -lwebpmux -lwebp -lsharpyuv -lvpx -lz -llog -Wl,--gc-sections -Wl,--exclude-libs,ALL
"$TOOLS/llvm-strip" --strip-unneeded "$HERE/libs/$ABI/libtgflipanim.so"
ls -la "$HERE/libs/$ABI"
