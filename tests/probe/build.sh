#!/bin/bash
# 编译手机上用的解码测试小工具 -> tests/probe/out/decprobe.dex（不放进模块）
set -e
cd "$(dirname "$0")"
SDK=/f/sdk/android
JAR=$SDK/platforms/android-37.0/android.jar
D8=$SDK/build-tools/36.1.0/d8.bat
rm -rf out && mkdir -p out/cls
javac -encoding UTF-8 --release 11 -classpath "$JAR" -d out/cls DecProbe.java 2>&1 | grep -v '^warning\|^注' || true
[ -f out/cls/DecProbe.class ]
cmd.exe //c "$(cygpath -w "$D8")" --release --min-api 30 --lib "$(cygpath -w "$JAR")" --output "$(cygpath -w out)" $(cd out/cls && ls *.class | sed 's|^|out/cls/|')
mv out/classes.dex out/decprobe.dex
rm -rf out/cls
sha256sum out/decprobe.dex
