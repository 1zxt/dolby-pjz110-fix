#!/system/bin/sh
# 给杜比 App 的“通知显示音频信息”提供系统音频状态。平时睡着，App 来问才干活。
M=${0%/*}
. "$M/common.sh"
R="$M/.runtime"
mkdir -p "$R"
exec > "$R/audioinfo.log" 2>&1
[ "$(conf AUDIO_INFO)" != 0 ] || { echo 'OFF 设置为不提供'; exit 0; }
[ ! -e "$M/disable" ] && [ ! -e "$M/remove" ] || { echo 'SKIP 模块已停用'; exit 0; }
P=$(preinit_dir)
is_active && [ ! -e "$P/blocked" ] || { echo 'SKIP 本次开机没有启用模块'; exit 0; }
n=0
while [ "$n" -lt 10 ]; do
    n=$((n+1))
    echo "$(date +%T) 启动（第 $n 次）"
    "$M/audioinfo" "$M/quiet.dex"
    sleep 10
done
echo 'STOP 小程序反复退出'
