# PKR110 适配包离线自检：不连手机，全部用构建产物 + 本机原厂文件核对。
# 用法：python3 verify_port.py [dist/*.zip]
import glob, hashlib, os, re, struct, sys, zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, 'patch'))
sys.dont_write_bytecode = True
import patch_libs

sha = lambda b: hashlib.sha256(b).hexdigest()
fails = []
def check(name, ok, detail=''):
    print(('通过 ' if ok else '失败 ') + name + ('' if ok else '  ' + str(detail)))
    if not ok:
        fails.append(name)

zpath = sys.argv[1] if len(sys.argv) > 1 else max(glob.glob(os.path.join(HERE, 'dist', '*.zip')), key=os.path.getmtime)
z = zipfile.ZipFile(zpath)
names = set(z.namelist())
print('检查', os.path.basename(zpath), os.path.getsize(zpath), '字节')

prop = dict(l.split('=', 1) for l in z.read('module.prop').decode().splitlines() if '=' in l)
check('模块 id 是 pkr110', prop['id'] == 'dolby_pkr110_fix', prop['id'])
check('模块名带 PKR110', 'PKR110' in prop['name'], prop['name'])
check('描述带 PKR110', 'PKR110' in prop['description'], prop['description'])
check('模块版本为 1.6.1 / versionCode 137', prop.get('version') == '1.6.1' and prop.get('versionCode') == '137', (prop.get('version'), prop.get('versionCode')))

# ---- 文件清单 ----
rows = [l.split('\t') for l in z.read('files.tsv').decode().splitlines()]
check('files.tsv 非空', len(rows) >= 50, len(rows))
bad = [r[0] for r in rows if r[0] not in names]
check('files.tsv 里的文件都在包里', not bad, bad[:3])
bad = [r for r in rows if r[1] != '/' + r[0][len('system/'):]]
check('files.tsv 目标路径正确', not bad, bad[:2])
bad = [r[0] for r in rows if len(z.read(r[0])) != int(r[2])]
check('files.tsv 记录的大小一致', not bad, bad[:3])
check('没有残留 dolbyaidl 目录', not any(n.startswith('system/system_ext/lib64/dolbyaidl/') or n.startswith('system/vendor/lib64/dolbyaidl/') for n in names))
check('APK 放标准 priv-app 路径', 'system/system_ext/priv-app/LunarisDolby.apk' in names
      and not any('/priv-app/LunarisDolby/' in n for n in names))
check('没有 /vendor/etc/dolby 与 vendor 音效配置', not any(n.startswith('system/vendor/etc/dolby/') or n.startswith('system/vendor/etc/audio/') for n in names))

# ---- 清单替换 ----
v = [l.split('\t') for l in z.read('early/vintf.tsv').decode().splitlines()]
check('vintf.tsv 两行', len(v) == 2, len(v))
want_stock = {
    '/system_ext/etc/vintf/manifest.xml': '9e43a7c680edb0fb0da3fbe18ae72ccc77ecf7b189e319bb777fe339ba40d9ee',
    '/vendor/etc/vintf/manifest/android.hardware.drm-service.clearkey.xml': '287c7bb198db160e2f2f43f2ad8e252e45994232b9e49defeb7f435de00592e0',
}
for source, target, stock, ours, label in v:
    check('清单原厂值 ' + os.path.basename(target), stock == want_stock[target], stock)
    data = z.read('early/' + source)
    check('清单内容与记录一致 ' + os.path.basename(target), sha(data) == ours)
    if 'clearkey' in target:
        check('清单带杜比声明 ' + os.path.basename(target), b'vendor.dolby' in data and b'default9' in data)
    else:
        check('清单按杜比需要放宽 hidl 版本 ' + os.path.basename(target), b'max-level' not in data)
    check('清单标签正确 ' + os.path.basename(target), label in ('u:object_r:system_file:s0', 'u:object_r:vendor_configs_file:s0'))

# ---- stock.conf ----
conf = dict(l.split('=', 1) for l in z.read('stock.conf').decode().splitlines() if '=' in l and not l.startswith('EFFECTS_OLD'))
check('音效配置原厂值', conf['EFFECTS_STOCK'] == '37af5eebd03e7880672285150e0e5a8d522a23b0db2c8b9648d74bc1f5fb15e3', conf.get('EFFECTS_STOCK'))
check('音效配置本模块值', conf['EFFECTS_OURS'] == sha(z.read('system/odm/etc/audio_effects_config.xml')))
check('音效配置含杜比与游戏杜比',
      b'dolby_dap_lab' in z.read('system/odm/etc/audio_effects_config.xml') and
      b'dolby_gamedap' in z.read('system/odm/etc/audio_effects_config.xml'))
check('播放器原厂值', conf['PLAYER_STOCK'] == '344fe6e027313a10af052f9861c7e1195756067548e17608028039bb2ba8bdda')
check('媒体服务原厂值', conf['NUPLAYER_STOCK'] == '87d30ae8ca03db0f11d710c961430a311c6f07d1255d1b57d862fe3feefc8b6b')

# ---- 1.6.1 Dolby decoder manifest move ----
CODECS_C2 = 'system/vendor/etc/media_codecs_c2_audio.xml'
CODECS_VENDOR = 'system/vendor/etc/media_codecs_vendor_audio.xml'
check('两份 audio codec 清单均登记并存在',
      CODECS_C2 in names and CODECS_VENDOR in names and
      any(r[0] == CODECS_C2 for r in rows) and any(r[0] == CODECS_VENDOR for r in rows))
codec_manifest_names = {n for n in names if n.startswith('system/vendor/etc/media_codecs_') and n.endswith('.xml')}
check('codec 清单仅替换原有 c2_audio 和 vendor_audio 文件',
      codec_manifest_names == {CODECS_C2, CODECS_VENDOR}, sorted(codec_manifest_names))
with zipfile.ZipFile(os.path.join(HERE, 'BASE.zip')) as base:
    c2_stock = base.read(CODECS_C2).decode()
vendor_stock = open(os.path.join(HERE, 'tests', 'fixtures', 'media_codecs_vendor_audio.xml'), encoding='utf-8').read()
codec_blocks = re.findall(r'[ \t]*<MediaCodec name="c2\.dolby\..*?</MediaCodec>\n', c2_stock, re.S)
check('底包恰有完整 E-AC3 / AC4 两个 Dolby blocks',
      len(codec_blocks) == 2 and all(('c2.dolby.eac3.decoder' in b or 'c2.dolby.ac4.decoder' in b) for b in codec_blocks))
expected_c2 = re.sub(r'[ \t]*<MediaCodec name="c2\.dolby\..*?</MediaCodec>\n', '', c2_stock, flags=re.S)
expected_vendor = vendor_stock.replace('    </Decoders>\n', ''.join(codec_blocks) + '    </Decoders>\n')
c2_out = z.read(CODECS_C2).decode() if CODECS_C2 in names else ''
vendor_out = z.read(CODECS_VENDOR).decode() if CODECS_VENDOR in names else ''
check('c2 清单只移除 Dolby blocks，剩余 XML 与原厂逐字节一致', c2_out == expected_c2)
check('c2 清单仍保留 QTI decoders 与 encoder 声明',
      c2_out.count('<MediaCodec name="c2.qti.') == c2_stock.count('<MediaCodec name="c2.qti.') and
      '<Encoders>' in c2_out and c2_out.count('<MediaCodec name="c2.qti.') > 0)
check('vendor_audio 保留原厂条目且加入两条完整 Dolby blocks',
      vendor_out == expected_vendor and all(b in vendor_out for b in codec_blocks))
check('两个输出清单内 Dolby decoder 各出现一次',
      c2_out.count('name="c2.dolby.eac3.decoder"') == 0 and
      c2_out.count('name="c2.dolby.ac4.decoder"') == 0 and
      vendor_out.count('name="c2.dolby.eac3.decoder"') == 1 and
      vendor_out.count('name="c2.dolby.ac4.decoder"') == 1)
check('stock.conf codec 基线和输出 SHA-256 正确',
      conf.get('CODECS_C2_STOCK') == 'e972ce7a64b30419379b40cc8940d0f8ae159f2b5da4cb755da3b18e33196652' and
      conf.get('CODECS_C2_OURS') == sha(expected_c2.encode()) and
      conf.get('CODECS_VENDOR_STOCK') == sha(vendor_stock.encode()) and
      conf.get('CODECS_VENDOR_OURS') == sha(expected_vendor.encode()))

# ---- 播放器补丁表（用本机原厂库逐条核对） ----
def apply_rows(lib, table, text_base):
    t = [l.split('\t') for l in table.decode().splitlines()]
    out = bytearray(lib)
    for offset, old, new, _oct in t:
        at = int(offset, 16)
        old = bytes.fromhex(old); new = bytes.fromhex(new)
        check('原字节对得上 %x' % at, bytes(lib[at:at + 4]) == old, lib[at:at + 4].hex())
        out[at:at + 4] = new
    return bytes(out), t

P = open(os.path.join(HERE, 'stock', 'liboplusmediaplayerservice.so'), 'rb').read()
check('本机播放器库校验值', sha(P) == conf['PLAYER_STOCK'])
newP, tP = apply_rows(P, z.read('player.tsv'), 0xe000)
check('播放器补丁 2 处', len(tP) == 2, len(tP))
for offset, old, new, _ in tP:
    at = int(offset, 16)
    w = struct.unpack_from('<I', bytes.fromhex(new), 0)[0]
    check('改成无条件跳转 %s' % offset, w >> 26 == 0b000101, hex(w))
    tgt = at + (((w & 0x3ffffff) << 2) if w & 0x2000000 == 0 else ((w & 0x3ffffff) - (1 << 26)) << 2)
    check('跳转目标合理 %s' % offset, 0xe000 <= tgt < len(P), hex(tgt))

N = open(os.path.join(HERE, 'stock', 'libmediaplayerservice.so'), 'rb').read()
check('本机媒体服务库校验值', sha(N) == conf['NUPLAYER_STOCK'])
newN, tN = apply_rows(N, z.read('nuplayer.tsv'), 0x7b000)
check('媒体服务补丁条数', len(tN) == 18, len(tN))
CODE = z.read('audioinfo') if False else open(os.path.join(HERE, 'patch', 'out', 'nuplayer.bin'), 'rb').read()
at0 = 0x7c174
check('补丁代码写进去了', newN[at0:at0 + len(CODE)] == CODE)
check('补丁代码之前是空白', N[at0:at0 + len(CODE)] == bytes(len(CODE)))
call = newN[0xd6170:0xd6174]
w = struct.unpack('<I', call)[0]
check('调用点改成 bl', w >> 26 == 0b100101, call.hex())
tgt = 0xd6170 + (((w & 0x3ffffff) << 2) if not (w & 0x2000000) else ((w & 0x3ffffff) - (1 << 26)) << 2)
check('bl 跳到补丁代码', tgt == at0, hex(tgt))
# 补丁里必须读 debug.mio.dolby.spat，并保留原标志
check('补丁读属性', b'debug.mio.dolby.spat' in CODE)
check('补丁保留原空间音频标志', bytes.fromhex('69074939') in CODE)
w = struct.unpack_from('<I', CODE, 0x10)[0]
tgt = at0 + 0x10 + (((w & 0x3ffffff) << 2) if not (w & 0x2000000) else ((w & 0x3ffffff) - (1 << 26)) << 2)
check('补丁调用原厂 property_get_int32 的 PLT', tgt == 0x17c4a8, hex(tgt))

# ---- 杜比库 ----
for src, want in [
    ('system/system_ext/lib64/libcodec2_soft_ac4dec_dolby.so', '2b22e8c322b8c7994571e97ab1b842e4e8555d47ab79bc6b77742ebd6ddee072'),
    ('system/vendor/lib64/soundfx/libswdapaidl.so', '4ea073f978f64c61e6cc0fad5ae16111c1eb905812cd291599a5c4a177dca5e9'),
    ('system/vendor/lib64/soundfx/libswgdpaidl.so', '95fd566caf9fdb8280d1d611e180d7cf50367d2a4a4cc5260642064b2f6611f5'),
    ('system/system_ext/lib64/libdmshal_dolby.so', '53b86a55f9a43dd7fdf0cdf4441db5746d7e7102a2bba1e1b97f74fe8b320e04'),
]:
    check('补丁后校验值 ' + src.rsplit('/', 1)[1], src in names and sha(z.read(src)) == want)
for src, want in [
    ('system/system_ext/bin/hw/dolbycodecservice', 'f0751347b8a7c6dcf7d17ea7bfc2b4e1759b9c1c02ac47dd9ee0dda32d264343'),
    ('system/system_ext/bin/hw/vendor.dolby.dms.service', '1f8d6f4f90c820327a87a906c4d2b86448a05a5daa9a14be404c502f901df931'),
    ('system/system_ext/lib64/libdlbdsservice_dolby.so', 'd3df0fa32836b6ef17b3cf9c819a32cb42ac7a2510cb3b0edfa046b681a3a707'),
]:
    check('改路径后校验值 ' + src.rsplit('/', 1)[1], src in names and sha(z.read(src)) == want)
check('杜比配置放 /odm/etc/dolby', 'system/odm/etc/dolby/dax-default.xml' in names)
check('游戏音效库已放', 'system/vendor/lib64/soundfx/libswgdp.so' in names
      and 'system/vendor/lib64/libspatializerparamstorage.so' in names)

# ---- App ----
want = dict(reversed(l.split()) for l in open(os.path.join(HERE, 'app', 'out', 'sha256.txt')).read().splitlines())
for f, dst in [('LunarisDolby.apk', 'system/system_ext/priv-app/LunarisDolby.apk'),
               ('audioinfo', 'audioinfo'), ('atmosprobe', 'atmosprobe'), ('quiet.dex', 'quiet.dex')]:
    check('App 文件 ' + f, dst in names and sha(z.read(dst)) == want[f], sha(z.read(dst)) if dst in names else 'missing')

# ---- 脚本 ----
bad = []
for n in names:
    if n.endswith(('.sh', '.rc', '.prop', '.conf', '.tsv', '.txt', '.rule')):
        b = z.read(n)
        if b'\r' in b:
            bad.append(n)
check('文本文件没有 CRLF', not bad, bad[:3])
check('initrc 指向新模块目录', b'dolby_pkr110_fix' in z.read('initrc/dolby.rc')
      and b'dolby_pjz110_fix' not in z.read('initrc/dolby.rc'))
check('common.sh 用新 id', b'ID=dolby_pkr110_fix' in z.read('common.sh'))
check('customize.sh 只认 PKR110', b'= PKR110' in z.read('customize.sh') and b'PJZ110 ] || abort' not in z.read('customize.sh'))
cfg = z.read('config.conf')
check('游戏杜比默认 3（官方路线）', b'\nATMOS_GAME=3' in cfg)
check('AC4 默认开', b'\nAC4_MC=1' in cfg)
check('HRIR 默认 D2', b'\nHRIR=2' in cfg)

# ---- 游戏杜比（atmosgame.sh）----
AG = z.read('atmosgame.sh').decode()
def val(name):
    import re
    m = re.search(r'^%s=([0-9a-f]{64})\s' % name, AG, re.M)
    return m.group(1) if m else None
AF = open('/system/lib64/libaudioflinger.so', 'rb').read()
LW = open('/system/lib64/libwilhelm.so', 'rb').read()
# 手机上已经装着本模块时，这两个路径读到的是模块挂上去的改好的副本（NoMount 路径规则），原厂值比不了
installed = (sha(LW) == val('OUT_SHA3') and sha(AF) == val('AF_OUT'))
if installed:
    print('提示：手机正在运行本模块（libwilhelm/libaudioflinger 已是模块的副本），原厂值相关的几项改为跳过')
else:
    check('游戏：libwilhelm 原厂值', val('STOCK_SHA') == sha(LW), val('STOCK_SHA'))
    check('游戏：libaudioflinger 原厂值', val('AF_STOCK') == sha(AF), val('AF_STOCK'))
check('游戏：一加 11 扩展库', 'atmosgame/libgameextimpl.so' in names and
      sha(z.read('atmosgame/libgameextimpl.so')) == val('GX_SHA'))
print('游戏音效库', 'system/vendor/lib64/soundfx/libswgdp.so' in names,
      '参数库', 'system/vendor/lib64/libspatializerparamstorage.so' in names)
# 三处 NOP：位置来自脚本里的十进制
import re
offs = [int(x) for x in re.findall(r'"(\d+):\$NOP"', AG)]
check('游戏：三处判断', len(offs) == 3, offs)
if installed:
    print('跳过 游戏：原指令是 b.ne / 改完校验值（读到的是已改好的副本）')
else:
    b = bytearray(AF)
    for o in offs:
        check('游戏：原指令是 b.ne %d' % o, b[o:o+4][3] == 0x54, b[o:o+4].hex())
        b[o:o+4] = bytes.fromhex('1f2003d5')
    check('游戏：AudioFlinger 改完校验值', sha(bytes(b)) == val('AF_OUT'))
# libwilhelm 三档
def lw_patch(off, data):
    x = bytearray(LW); x[off:off+len(data)] = data; return sha(bytes(x))
if installed:
    print('跳过 游戏：档 1 / 档 2 校验值（读到的是已改好的副本）')
else:
    x1 = bytearray(LW)
    x1[124008:124016] = bytes.fromhex('20008052c0035fd6')
    x1[127164:127168] = bytes.fromhex('08008052')
    check('游戏：档 1 校验值', sha(bytes(x1)) == val('OUT_SHA1'))
if not installed:
    check('游戏：档 2 校验值', lw_patch(124008, bytes.fromhex('20008052c0035fd6')) == val('OUT_SHA2'))
if not installed:
    check('游戏：档 3 校验值', lw_patch(136704, bytes.fromhex('10000014')) == val('OUT_SHA3'))

print()
print('失败 %d 项' % len(fails), fails if fails else '')
sys.exit(1 if fails else 0)
