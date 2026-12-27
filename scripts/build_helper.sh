#!/bin/bash
# Builds Wayondroid's rootless helper (GPL-3.0) for arm64 with NestBox's patch and stages it as
# app/src/main/jniLibs/arm64-v8a/libvine_helper.so. Same CMake settings as Wayondroid's debug build.
#
# Usage: scripts/build_helper.sh <wayondroid-a45f80b-source> <android-sdk-dir>
#   needs the SDK's cmake;3.22.1 and ndk;28.2.13676358 packages
#   patch: scripts/patch_helper.py (Android 10 GSIs, overlay hooks, shared folder)
#          scripts/patch_helper_apex.py and patch_helper_q.py (other system images)
#          scripts/patch_helper_video.py (video buffers with the GPU)
#          scripts/patch_helper_exec.py (guest commands don't hold up touches)
#          scripts/patch_helper_storage.py (images can go once unpacked)
#          scripts/patch_helper_names.py (NestBox's name for the guest's platform)
#          scripts/patch_helper_net.py (a machine's own MAC and IP address)
#          scripts/patch_helper_settings.py (About phone without the ROM's rows)
#          scripts/patch_helper_software.py (software rendering that starts and draws right)
#          scripts/patch_helper_join.py (commands run inside the machine's session)
#          scripts/patch_helper_priority.py (binderd runs ahead of the machine's apps)
#          scripts/patch_helper_vk.py (fewer round trips to the GPU server)
#          scripts/patch_wl_sync.py (the display server wakes a client stuck at start)
#          scripts/patch_wl_stats.py (it logs how smoothly frames move)
#   also builds scripts/nbsu.c (the guest su) as jniLibs/arm64-v8a/libnbsu.so
set -euo pipefail

SRC="$1/app/src/main/cpp"
SDK="$2"
HERE="$(cd "$(dirname "$0")" && pwd)"
NDK="$SDK/ndk/28.2.13676358"
OUT="$HERE/../build/helper"
JNI="$HERE/../app/src/main/jniLibs/arm64-v8a"
CMAKE="$SDK/cmake/3.22.1/bin/cmake"
[ -x "$CMAKE" ] || CMAKE="$SDK/cmake/3.22.1/bin/cmake.exe"
NINJA="$SDK/cmake/3.22.1/bin/ninja"
[ -x "$NINJA" ] || NINJA="$SDK/cmake/3.22.1/bin/ninja.exe"
BIN="$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin"
[ -d "$BIN" ] || BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
PY="$(command -v python3 || command -v python)"

grep -q nb_apply_overlay "$SRC/rootless/rootless_prep.cpp" || "$PY" -I "$HERE/patch_helper.py" "$SRC/rootless"
grep -q nb_packed_apex "$SRC/rootless/rootless_prep.cpp" || "$PY" -I "$HERE/patch_helper_apex.py" "$SRC/rootless"
grep -q nb_yuv "$SRC/rootless/gralloc_gpu.c" || "$PY" -I "$HERE/patch_helper_video.py" "$SRC"
grep -q nb_plain "$SRC/rootless/gralloc_gpu.c" || "$PY" -I "$HERE/patch_helper_swyuv.py" "$SRC"
grep -q nb_exec_async "$SRC/helper/rootless_server.cpp" || "$PY" -I "$HERE/patch_helper_exec.py" "$SRC"
grep -q nestbox.unpacked "$SRC/rootless/rootless_prep.cpp" || "$PY" -I "$HERE/patch_helper_storage.py" "$SRC"
grep -q nb_link_hals "$SRC/rootless/rootless_prep.cpp" || "$PY" -I "$HERE/patch_helper_names.py" "$SRC"
grep -q nestbox.net "$SRC/rootless/rootless_prep.cpp" || "$PY" -I "$HERE/patch_helper_net.py" "$SRC"
grep -q nb_settings.h "$SRC/rootless/rootless_prep.cpp" || "$PY" -I "$HERE/patch_helper_settings.py" "$SRC"
grep -q nb_q_ "$SRC/rootless/rootless_prep.cpp" || "$PY" -I "$HERE/patch_helper_q.py" "$SRC"
grep -q nb_copy "$SRC/utils/vine_utils.cpp" || "$PY" -I "$HERE/patch_helper_copy.py" "$SRC"
grep -q nb_join "$SRC/rootless/rootless_instance.cpp" || "$PY" -I "$HERE/patch_helper_join.py" "$SRC"
grep -q nb_priority "$SRC/rootless/rootless_instance.cpp" || "$PY" -I "$HERE/patch_helper_priority.py" "$SRC"
grep -q nb_vk_guest "$SRC/rootless/rootless_prep.cpp" || "$PY" -I "$HERE/patch_helper_vk.py" "$SRC"
grep -q nb_llvm_cpu "$SRC/rootless/rootless_prep.cpp" || "$PY" -I "$HERE/patch_helper_software.py" "$SRC"
grep -q nb_nudge "$SRC/display/wayland/wl_server.cpp" || "$PY" -I "$HERE/patch_wl_sync.py" "$SRC"
grep -q nb_stats "$SRC/display/wayland/wl_server.cpp" || "$PY" -I "$HERE/patch_wl_stats.py" "$SRC"
"$CMAKE" -S "$SRC" -B "$OUT" -G Ninja -DCMAKE_MAKE_PROGRAM="$NINJA" \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Debug "-DCMAKE_CXX_FLAGS=-std=c++17 -Wall -Wextra -Wpedantic" >/dev/null
"$CMAKE" --build "$OUT" --target vine_helper vine_gralloc vine_hal_service vine_wl
"$BIN/llvm-strip" -o "$JNI/libvine_helper.so" "$OUT/libvine_helper.so"
echo "staged $(stat -c %s "$JNI/libvine_helper.so") bytes at jniLibs/arm64-v8a/libvine_helper.so"
"$BIN/llvm-strip" -o "$JNI/libvine_gralloc.so" "$OUT/libvine_gralloc.so"
echo "staged $(stat -c %s "$JNI/libvine_gralloc.so") bytes at jniLibs/arm64-v8a/libvine_gralloc.so"
"$BIN/llvm-strip" -o "$JNI/libvine_hal_service.so" "$(find "$OUT" -name '*vine_hal_service*' -type f ! -name '*.o*' ! -name '*.d' | head -1)"
echo "staged $(stat -c %s "$JNI/libvine_hal_service.so") bytes at jniLibs/arm64-v8a/libvine_hal_service.so"
"$BIN/llvm-strip" -o "$JNI/libvine_wl.so" "$(find "$OUT" -name '*vine_wl*' -type f ! -name '*.o*' ! -name '*.d' | head -1)"
echo "staged $(stat -c %s "$JNI/libvine_wl.so") bytes at jniLibs/arm64-v8a/libvine_wl.so"
"$BIN/clang" --target=aarch64-linux-android29 -O2 -fPIE -pie -Wall -o "$OUT/nbsu" "$HERE/nbsu.c"
"$BIN/llvm-strip" -o "$JNI/libnbsu.so" "$OUT/nbsu"
echo "staged $(stat -c %s "$JNI/libnbsu.so") bytes at jniLibs/arm64-v8a/libnbsu.so"
"$BIN/clang++" --target=aarch64-linux-android29 -std=c++17 -O2 -fPIC -shared -fvisibility=hidden -fno-exceptions -fno-rtti \
  -Wall -Wextra -Werror -static-libstdc++ -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 -Wl,-soname,vulkan.gfxstream.so \
  -o "$OUT/libnb_vk_guest.so" "$HERE/nb_vk_guest.cpp"
"$BIN/llvm-strip" -o "$JNI/libnb_vk_guest.so" "$OUT/libnb_vk_guest.so"
echo "staged $(stat -c %s "$JNI/libnb_vk_guest.so") bytes at jniLibs/arm64-v8a/libnb_vk_guest.so"
[ ! -f "$HERE/helper_local.sh" ] || . "$HERE/helper_local.sh"
# Separate add-on programs, where present (not part of the public source)
for c in "$HERE"/nb_*_shim.c; do
  [ -f "$c" ] || continue
  n="lib$(basename "$c" .c).so"
  "$BIN/clang" --target=aarch64-linux-android29 -O2 -fPIC -shared -Wall -Wextra -Werror \
    -Wl,-z,max-page-size=16384 -o "$OUT/$n" "$c" -ldl
  "$BIN/llvm-strip" -o "$JNI/$n" "$OUT/$n"
  echo "staged $(stat -c %s "$JNI/$n") bytes at jniLibs/arm64-v8a/$n"
done
