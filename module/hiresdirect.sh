#!/system/bin/sh
# 88.2 kHz 直通：播放器申请直通（DIRECT，例如椒盐音乐的 Direct PCM）时，88.2 kHz 的歌也让它直通。
# 系统里有两道按 96 kHz 分界的判断，88.2k 两道都过不去，要一起改：
# 1. 音频策略的 OPLUS 扩展（/system_ext/lib64/libaudiopolicyextimpl.so，handlePcmDirectOutputEffects）：
#    高通平台、audio.deep_buffer.media=true（本机就是）时，把低于 96 kHz 的直通和硬件解码（offload）请求
#    改成 deep buffer，经过系统混音转成 48 kHz，好让手机自带的音乐音效作用上（只放过 donot-force-deepbuffer 名单里的应用）。
#    判断是“采样率 >> 8 大于 374”（0x4c9a4：cmp w8,#0x176），改成“大于 343”（#0x157）。
# 2. 音频策略本体（/system/lib64/libaudiopolicymanagerdefault.so，AudioPolicyManager::openDirectOutput）：
#    安卓原本只要有“不能 offload 的音效”开着就不给直通，OPLUS 给 96 kHz 起开了个口子。手机自带音效在混音输出上，
#    上一首还在混音上收尾时它就开着，所以从 44.1k 切到 88.2k 那一首会留在混音上。
#    判断是“采样率 >> 8 不小于 375”（0x4f310：cmp w8,#0x177），改成“不小于 344”（#0x158）。
# 两处改完门槛都是 88064：88.2k 和 96k 一样，44.1k / 48k 照旧走混音。各只改 4 个字节。
# 3. 同一个播放器切歌、前后两首采样率不同（例如 88.2k 和 96k 交替）时，新歌要的直通口还被上一首占着
#    （直通口只有 1 路，DSP 也只有一路的处理图）。安卓的做法是关掉这个口上旧的那一路、让给新请求
#    （direct_track_reprioritization，本机已打开），但 OPLUS 在 openDirectOutput 里把 direct_pcm_out
#    排除了，直接拒绝，新歌只能整首走混音。也在音频策略本体里改：
#    0x4f2b0：b.ne -> b，direct_pcm_out 也走让位；
#    0x4f538：原来只打详细日志的地方，换成“这一路的会话号（+0x1ec）和新请求的相同才让，否则照旧拒绝”，
#    所以只会让给同一个播放器的下一首，别的应用照原样退回混音，不会互相抢。
# 直通的声音不经过杜比音效和手机自带的音效（96k 本来就是这样）。
# 拿手机上的原厂文件各改好一份，再用 NoMount 的路径规则让系统读到它们；规则只在内存里，重启就没了。
# audioserver 在 post-fs-data 之后才启动，所以开机时在那里设好。两个库要么都挂上，要么都不挂。
# 用法：hiresdirect.sh        按设置设一次（开机时由 post-fs-data.sh 调用）
#       hiresdirect.sh status 输出 "hiresdirect <设置> <现在>"
M=${0%/*}
. "$M/common.sh"
NM="$NM_DIR/bin/nm"
EXT=/system_ext/lib64/libaudiopolicyextimpl.so
EXT_STOCK=a7fb4dbdbb173668d2962ddc2b9223441e164aeafd0a89dc670c17d61f15c2d0   # PJZ110 17.0.2.300 原厂
EXT_OUT=b1297128187a15cd361a3e5b859d4b0e6cede362b99f3d844facc2c8e38c1352     # 改完
APM=/system/lib64/libaudiopolicymanagerdefault.so
APM_STOCK=dd5f4c206c9a4f128485ea2178214791b9fe5ad73d4620e9bd725a80a54023f8   # PJZ110 17.0.2.300 原厂
APM_OUT=1f7cbca8f48dc7ea6a6e505517938256af7edf1344c8cabbf76e3483a715f33f     # 改完
LABEL=u:object_r:system_lib_file:s0
sha() { set -- $(sha256sum "$1" 2>/dev/null); echo "$1"; }
del() { for f in "$EXT" "$APM"; do timeout 3 "$NM" rule del "$f" >/dev/null 2>&1; done; }
# 改几个字节：put 文件 十进制偏移 字节数 字节（\八进制）；代码段文件偏移与地址相同
put() { printf "$4" | "$BB" dd of="$1" bs=1 seek="$2" count="$3" conv=notrunc 2>/dev/null; }
# 0x4c9a4：1f d9 05 71 -> 1f 5d 05 71
make_ext() { cp "$EXT" "$1" && put "$1" 313764 4 '\037\135\005\161'; }
# 0x4f310：1f dd 05 71 -> 1f 61 05 71；0x4f2b0：41 0b 00 54 -> 5a 00 00 14（b 0x4f418）；
# 0x4f538：ldr w8,[x23,#0x1ec]; ldr w9,[sp,#0x44]; cmp w9,w8; b.ne 0x4f444; b 0x4f590
make_apm() {
    cp "$APM" "$1" &&
    put "$1" 324368 4 '\037\141\005\161' &&
    put "$1" 324272 4 '\132\000\000\024' &&
    put "$1" 324920 20 '\350\356\101\271\351\107\100\271\077\001\010\153\001\370\377\124\022\000\000\024'
}

v=$(sed -n 's/^DIRECT_88K=\([01]\).*/\1/p' "$M/config.conf" 2>/dev/null | tail -n 1)
[ -n "$v" ] || v=1
if [ "$1" = status ]; then
    [ "$(sha "$EXT")" = "$EXT_OUT" ] && [ "$(sha "$APM")" = "$APM_OUT" ] && now=1 || now=0
    echo "hiresdirect $v $now"
    exit 0
fi
fail() { del; echo "DIRECT_88K $v fail $*"; exit 1; }   # 只记在开机日志里；原厂文件不同（如系统更新）属预期

# 改好一份并挂上：fix 原文件 原厂校验值 改完校验值 名字 生成方法
fix() {
    out="$M/hiresdirect/${1##*/}"
    if [ "$(sha "$out")" != "$3" ]; then
        [ "$(sha "$1")" = "$2" ] || fail "系统$4和适配的版本不同"
        mkdir -p "${out%/*}" && rm -f "$out.tmp" || fail "准备$4出错"
        "$5" "$out.tmp" || { rm -f "$out.tmp"; fail "生成$4出错"; }
        [ "$(sha "$out.tmp")" = "$3" ] && mv -f "$out.tmp" "$out" || { rm -f "$out.tmp"; fail "改完的$4校验不对"; }
    fi
    chown 0:0 "$out" && chmod 644 "$out" && chcon "$LABEL" "$out" || fail "设置$4的文件标签出错"
    timeout 3 "$NM" rule add "$1" "$out" >/dev/null 2>&1 || fail "$4的规则没挂上"
    [ "$(sha "$1")" = "$3" ] && [ "$(stat -c %C "$1")" = "$LABEL" ] || fail "$4的规则挂上后读到的不对"
}

# 先撤掉旧规则，下面才能读到真正的原厂文件
del
[ "$v" != 0 ] || { echo 'DIRECT_88K 0 ok'; exit 0; }
fix "$EXT" "$EXT_STOCK" "$EXT_OUT" '音频策略扩展库' make_ext
fix "$APM" "$APM_STOCK" "$APM_OUT" '音频策略库' make_apm
echo 'DIRECT_88K 1 ok'
