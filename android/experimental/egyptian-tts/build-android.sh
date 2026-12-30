#!/usr/bin/env bash
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
work="$(mkdir -p "$1" && cd "$1" && pwd)"
libs="$2"
sdk="$3"
assets="$4"
pin=75530533603eacd70e2402625d17bda7fe15d1f3
src="$work/audio.cpp"
if [[ ! -d "$src/.git" ]]; then
  git clone --no-checkout https://github.com/0xShug0/audio.cpp.git "$src"
fi
git -C "$src" checkout --detach "$pin"
test "$(git -C "$src" rev-parse HEAD)" = "$pin"
git -C "$src" submodule update --init --recursive
cmake -S "$here" -B "$work/build" -G Ninja \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_TOOLCHAIN_FILE="$sdk/ndk/27.3.13750724/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 -DANDROID_STL=c++_static \
  -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON -DAUDIOCPP_SOURCE="$src"
cmake --build "$work/build" --target kader_egyptian_tts --parallel "${EGYPTIAN_BUILD_JOBS:-3}"
lib="$work/build/libkader_egyptian_tts.so"
file "$lib" | grep -E 'ARM aarch64|ARM64'
readelf -lW "$lib" | awk '/LOAD/{if ($NF != "0x4000" && $NF != "0x10000" && $NF != "0x200000") exit 1; n++} END{if (!n) exit 1}'
# No non-system shared runtime may be missing from the APK.
readelf -dW "$lib" | awk '/NEEDED/{gsub(/.*\[|\].*/, "", $0); if ($0 !~ /^(libc|libm|libdl|liblog|libandroid|libatomic)\.so$/) {print "Unexpected dependency: " $0; exit 1}}'
for m in open speak cancel close; do
  nm -D "$lib" | grep "Java_com_ahcrazy_video2_data_dubbing_EgyptianNative_$m"
done
mkdir -p "$libs/arm64-v8a" "$assets/licenses/egyptian-tts"
cp "$lib" "$libs/arm64-v8a/"
cp "$src/LICENSE" "$assets/licenses/egyptian-tts/LICENSE"
# Include upstream/submodule notices using original paths to avoid collisions.
while IFS= read -r -d '' notice; do
  rel="${notice#"$src/"}"
  dest="$assets/licenses/egyptian-tts/upstream/$rel"
  mkdir -p "$(dirname "$dest")"
  cp "$notice" "$dest"
done < <(find "$src" -type f \( -iname 'LICENSE*' -o -iname 'COPYING*' -o -iname 'NOTICE*' \) -not -path '*/.git/*' -print0)
printf '%s\n' "audio.cpp $pin; model families F5 TTS and OmniVoice. Weights not distributed with the APK." > "$assets/licenses/egyptian-tts/README.txt"
