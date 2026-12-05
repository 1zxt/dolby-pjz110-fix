#!/bin/bash
# 编译手机上用的 AC4 核心测试程序 -> tests/ac4core/out/ac4core（不放进模块）
# 用法：bash build.sh [解码库.so …]   给了库就顺便生成同名 .ldr 装载表（库本身不复制、不改）
set -e
cd "$(dirname "$0")"
if [ -n "$NDK_BIN" ]; then
  NDK="$NDK_BIN"
elif [ -n "$ANDROID_NDK_HOME" ]; then
  NDK=$(echo "$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/*/bin | awk '{print $1}')
else
  NDK=/f/sdk/android/ndk/29.0.14206865/toolchains/llvm/prebuilt/windows-x86_64/bin
fi
EXE=; [ -x "$NDK/clang.exe" ] && EXE=.exe
mkdir -p out
"$NDK/clang$EXE" --target=aarch64-linux-android30 -O2 -Wall -Wno-unused-result -o out/ac4core ac4core.c -ldl -lm
sha256sum out/ac4core
for L in "$@"; do
  python3 -I mkldr.py "$L" "out/$(basename "${L%.so}").ldr" --check "$NDK/llvm-readelf$EXE"
done
