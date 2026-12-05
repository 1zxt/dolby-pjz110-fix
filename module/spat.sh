#!/system/bin/sh
# 盯着手机自带的空间音频，把现状写进一个标记，给解码器和系统播放器看：
#   0 没开   1 耳机空间音频开着，但没在处理   2 耳机正在处理   3 扬声器正在处理
# 只看音频服务里空间音频自己的日志，不看别的应用，平时在等消息，几乎不耗电。
M=${0%/*}
. "$M/common.sh"
R="$M/.runtime"
PROP=debug.mio.dolby.spat
TAG=OplusSpatEffect_AIDL
mkdir -p "$R"
exec > "$R/spat.log" 2>&1
lines=0
put() {
    cur=$1
    [ "$(getprop $PROP)" != "$1" ] || return 0
    setprop $PROP "$1"
    lines=$((lines+1))
    [ "$lines" -gt 300 ] || echo "$(date +%T) $1"
}
cur=0
[ "$(conf FIX_SPAT)" != 0 ] || { put 0; echo 'OFF 设置为不处理'; exit 0; }
[ ! -e "$M/disable" ] && [ ! -e "$M/remove" ] || { put 0; echo 'SKIP 模块已停用'; exit 0; }
P=$(preinit_dir)
is_active && [ ! -e "$P/blocked" ] || { put 0; echo 'SKIP 本次开机没有启用模块'; exit 0; }

state() { # 由 open（效果在不在）、dev（设备）、busy（在不在处理）得出
    if [ "$open" != 1 ]; then want=0
    elif [ "$busy" = 1 ]; then
        if [ "$dev" = 0x2 ]; then want=3; else want=2; fi
    elif [ "$dev" = 0x2 ]; then want=0
    else want=1; fi
}
sync_now() { # 刚启动：直接问系统现状
    open=0
    busy=0
    dev=$("$BB" timeout 10 dumpsys media.audio_flinger 2>/dev/null | sed -n '/type 7 (SPATIALIZER)/,$s/^ *Output devices: \(0x[0-9a-f]*\).*/\1/p' | head -n 1)
    pol=$("$BB" timeout 10 dumpsys media.audio_policy 2>/dev/null | sed -n '/^ *Spatializer:/,/EffectHandle/p')
    case "$pol" in
        *'mLevel: NONE'*|'') ;;
        *) [ -z "$dev" ] || open=1 ;;
    esac
    case "$pol" in
        *'Num Active Tracks: 0'*|'') ;;
        *'Num Active Tracks: '*) busy=$open ;;
    esac
    state
    put "$want"
}
follow() {
    hold=
    while :; do
        # 换歌、暂停时会短暂停一下，等 3 秒再算“没在处理”，免得解码器来回切
        if [ -n "$hold" ]; then read -r -t 3 l; else read -r l; fi
        rc=$?
        if [ "$rc" != 0 ]; then
            [ -n "$hold" ] && [ "$rc" -gt 128 ] || return
            hold=
            put 1
            continue
        fi
        case "$l" in
            *'mCurrentDevice 0x'*) dev=0x${l##*mCurrentDevice 0x}; dev=${dev%%,*}; open=1 ;;
            *'setSpatializationLevel: NONE'*) open=1; busy=0 ;;
            *'setSpatializationLevel: '*) open=1; busy=1 ;;
            'release()') open=0; busy=0 ;;
            *) continue ;;
        esac
        state
        if [ "$want$cur" = 12 ]; then hold=1; else hold=; put "$want"; fi
    done
}
n=0
while [ "$n" -lt 30 ]; do
    n=$((n+1))
    pid=$(getprop init.svc_debug_pid.vendor.audio-hal-aidl)
    case "$pid" in ''|*[!0-9]*) put 0; sleep 10; continue ;; esac
    from="$(date '+%m-%d %H:%M:%S').000"
    sync_now
    logcat -b main --pid="$pid" -T "$from" -v raw -s "$TAG:D" -e 'mCurrentDevice 0x|setSpatializationLevel: |^release\(\)$' | follow
    put 0
    sleep 10
done
put 0
echo 'STOP 日志一直读不到'
