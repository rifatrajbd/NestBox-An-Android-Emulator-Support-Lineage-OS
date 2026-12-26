#!/bin/bash
# Builds the GPU server (Wayondroid's vine_kumquat over rutabaga_gfx) with scripts/gpu_server.patch
# and stages it as app/src/main/jniLibs/arm64-v8a/libvine_kumquat.so.
#
# Usage: scripts/build_gpu_server.sh <wayondroid-source-dir> <ndk-dir>
#   Run scripts/fetch_engines.py first: the server links with its libgfxstream_backend.so.
#   Needs git, and Rust with the aarch64-linux-android target.
set -euo pipefail

SRC="$(cd "$1" && pwd)"
NDK="$2"
HERE="$(cd "$(dirname "$0")" && pwd)"
JNI="$HERE/../app/src/main/jniLibs/arm64-v8a"
WORK="$(dirname "$HERE")/build/gpu-server"
BIN="$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin"
[ -d "$BIN" ] || BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
EXE=""; [ -f "$BIN/clang.exe" ] && EXE=".exe"

mkdir -p "$WORK/deps" "$WORK/gpu" "$WORK/gfx"
if [ ! -f "$WORK/.patched" ]; then
  R="$WORK/deps/rutabaga_gfx"
  rev="$(awk '$1 == "rutabaga_gfx" { print $3 }' "$SRC/deps/deps.list")"
  [ -d "$R/.git" ] || git clone -q https://github.com/magma-gpu/rutabaga_gfx.git "$R"
  git -C "$R" -c core.autocrlf=false checkout -qf "$rev"
  for p in "$SRC"/deps/rutabaga-patches/rutabaga_gfx/*.patch; do git -C "$R" apply "$p"; done
  cp -r "$SRC/gpu/kumquat" "$WORK/gpu/"
  (cd "$WORK" && patch -p1 --forward < "$HERE/gpu_server.patch")
  touch "$WORK/.patched"
fi
cp "$JNI/libgfxstream_backend.so" "$JNI/libc++_shared.so" "$WORK/gfx/"

native() { if command -v cygpath >/dev/null; then cygpath -m "$1"; else echo "$1"; fi; }
T=--target=aarch64-linux-android28
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$BIN/clang$EXE" CC_aarch64_linux_android="$BIN/clang$EXE"
export CXX_aarch64_linux_android="$BIN/clang++$EXE" AR_aarch64_linux_android="$BIN/llvm-ar$EXE"
export CFLAGS_aarch64_linux_android="$T" GFXSTREAM_PATH="$(native "$WORK/gfx")"
# --remap-path-prefix: this computer's folders stay out of the library
cargo_home="${CARGO_HOME:-$HOME/.cargo}"
flags=(-C "link-arg=$T" -C 'link-arg=-Wl,-rpath,$ORIGIN' -C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,--export-dynamic-symbol=pthread_sigmask --cfg gfxstream_unstable)
for d in "$cargo_home" "$WORK"; do
  if command -v cygpath >/dev/null; then flags+=("--remap-path-prefix=$(cygpath -w "$d")=src" "--remap-path-prefix=$(cygpath -m "$d")=src")
  else flags+=("--remap-path-prefix=$d=src"); fi
done
CARGO_ENCODED_RUSTFLAGS="$(IFS=$'\x1f'; echo "${flags[*]}")"
export CARGO_ENCODED_RUSTFLAGS
cd "$WORK/gpu/kumquat"
cargo build --release --target aarch64-linux-android
"$BIN/llvm-strip" -o "$JNI/libvine_kumquat.so" target/aarch64-linux-android/release/vine_kumquat
echo "staged $(stat -c %s "$JNI/libvine_kumquat.so") bytes at jniLibs/arm64-v8a/libvine_kumquat.so"

# What the renderer loads as the phone's Vulkan driver
"$BIN/clang$EXE" $T -O2 -Wall -Wextra -Werror -shared -fPIC -fvisibility=hidden -Wl,-soname,libnb_vk.so -Wl,-z,max-page-size=16384 \
  -Wl,--build-id=none "$HERE/nb_vk.c" -o "$JNI/libnb_vk.so" -Wl,--no-as-needed -lvulkan
"$BIN/llvm-strip" "$JNI/libnb_vk.so"
echo "staged $(stat -c %s "$JNI/libnb_vk.so") bytes at jniLibs/arm64-v8a/libnb_vk.so"
