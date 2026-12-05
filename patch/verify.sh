#!/bin/bash
# 逐项对比打补丁前后的两个库（只在电脑上）
cd "$(dirname "$0")"
B=/f/sdk/android/ndk/29.0.14206865/toolchains/llvm/prebuilt/windows-x86_64/bin
SRC=../一加13官方c17103杜比全景+解码器_KSU_1.zip
T=$(mktemp -d)
check() {  # 包内路径 补好的库 代码文件 代码位置
  unzip -p "$SRC" "$1" > "$T/orig.so"
  echo "######## $2"
  echo "## 重定位差异（应只有虚表那一格）"; diff <($B/llvm-readelf.exe -rW "$T/orig.so" | sort) <($B/llvm-readelf.exe -rW out/$2 | sort) | cut -c1-120
  echo "## 段表差异"; diff <($B/llvm-readelf.exe -lW "$T/orig.so") <($B/llvm-readelf.exe -lW out/$2) | grep -E '^[<>]'
  echo "## 节表差异"; diff <($B/llvm-readelf.exe -SW "$T/orig.so") <($B/llvm-readelf.exe -SW out/$2) | grep -E '^[<>]'
  echo "## 动态表差异"; diff <($B/llvm-readelf.exe -dW "$T/orig.so") <($B/llvm-readelf.exe -dW out/$2) | grep -E '^[<>]'
  $B/llvm-readelf.exe -aW out/$2 > /dev/null && echo "整体能正常读取"
  cmp <(dd if=out/$2 bs=1 skip=$(($4)) count=$(stat -c %s out/$3) 2>/dev/null) out/$3 && echo "库里的代码和编译结果一致"
  echo "## 改动的字节落在哪些范围（按 4096 字节一块）"; cmp -l "$T/orig.so" out/$2 | awk '{o=int(($1-1)/4096); n[o]++} END{for(k in n) printf "0x%x000 起：%d 字节\n",k,n[k]}' | sort
}
check system/vendor/lib64/soundfx/libswdapaidl.so libswdapaidl.so hook.bin 0x45240
check system/system_ext/lib64/dolbyaidl/libdmshal_dolby.so  # 原模块里的路径 libdmshal_dolby.so hook_dms.bin 0xf280
rm -rf "$T"
