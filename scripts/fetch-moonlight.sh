#!/usr/bin/env bash
# fetch-moonlight.sh — puts the game streaming core in place (not kept in this repository): moonlight-common-c and the
# prebuilt Opus/OpenSSL static libraries, from moonlight-android at a pinned commit (GPL-3.0, like this app).
set -euo pipefail
REPO=https://github.com/moonlight-stream/moonlight-android.git
COMMIT=b48494cb96bff23d8886c4775cc4f39a1075495d
here=$(cd "$(dirname "$0")/.." && pwd)
dst=$here/wear/app/src/main/jni/moonlight-core
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
git -C "$tmp" init -q src
git -C "$tmp/src" remote add origin "$REPO"
git -C "$tmp/src" fetch -q --depth 1 origin "$COMMIT"
git -C "$tmp/src" checkout -q FETCH_HEAD
git -C "$tmp/src" submodule update -q --init --recursive --depth 1 app/src/main/jni/moonlight-core/moonlight-common-c
src=$tmp/src/app/src/main/jni/moonlight-core
rm -rf "$dst/moonlight-common-c"; cp -r "$src/moonlight-common-c" "$dst/"
find "$dst/moonlight-common-c" -name .git -prune -exec rm -rf {} +
for lib in opus openssl; do
  for d in include armeabi-v7a arm64-v8a x86_64; do rm -rf "$dst/$lib/$d"; cp -r "$src/$lib/$d" "$dst/$lib/"; done
done
echo "moonlight core in place ($COMMIT)"
