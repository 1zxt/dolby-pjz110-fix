# 从 PKR110 底包 BASE.zip 生成 PKR110 / NoMount 模块包。用法：python build.py
import hashlib, os, re, shutil, struct, sys, zipfile
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, 'patch'))
sys.dont_write_bytecode = True
import patch_libs
SRC = os.path.join(HERE, 'BASE.zip')          # 一加 Ace 5 Pro（PKR110）官方杜比底包
SRC_SHA = 'af1e8e1fede45f7fde46b6defd518eeb7fc0462110e6dacd93632af2c5d85099'
MOD = os.path.join(HERE, 'module')
DIST = os.path.join(HERE, 'dist')
STOCK = {  # 2026-12-09 从 PKR110_17.0.0.102(CN01) 读到的原文件校验值
    '/system_ext/etc/vintf/manifest.xml': '9e43a7c680edb0fb0da3fbe18ae72ccc77ecf7b189e319bb777fe339ba40d9ee',
    '/vendor/etc/vintf/manifest/android.hardware.drm-service.clearkey.xml': '287c7bb198db160e2f2f43f2ad8e252e45994232b9e49defeb7f435de00592e0',
    '/odm/etc/audio_effects_config.xml': '37af5eebd03e7880672285150e0e5a8d522a23b0db2c8b9648d74bc1f5fb15e3',
}
VINTF = [  # 合并好的清单（按 PKR110 原厂清单加杜比声明，原厂校验值与上面 STOCK 一致）
    ('vintf/system_ext.xml', 'vintf_system_ext.xml', '/system_ext/etc/vintf/manifest.xml', 'u:object_r:system_file:s0'),
    ('vintf/clearkey.xml', 'vintf_clearkey.xml', '/vendor/etc/vintf/manifest/android.hardware.drm-service.clearkey.xml', 'u:object_r:vendor_configs_file:s0'),
]
PLAYER = os.path.join(HERE, 'stock', 'liboplusmediaplayerservice.so')  # 手机原文件，只用来核对，不进包
PLAYER_SHA = '344fe6e027313a10af052f9861c7e1195756067548e17608028039bb2ba8bdda'  # PKR110 17.0.0.102
PLAYER_FIX = [  # 位置、原指令、跳到哪里：把“相等才跳”改成“一定跳”（strncmp 与 dolby 相等才跳）
    (0x1b39c, '00030034', 0x1b3fc),  # 创建解码器前的判断
    (0x1bd44, 'e0040034', 0x1bde0),  # 通知应用“不支持 AC3”前的判断
]
NUPLAYER = os.path.join(HERE, 'stock', 'libmediaplayerservice.so')  # 手机原文件，只用来核对，不进包
NUPLAYER_SHA = '87d30ae8ca03db0f11d710c961430a311c6f07d1255d1b57d862fe3feefc8b6b'  # PKR110 17.0.0.102
NUPLAYER_CODE = os.path.join(HERE, 'patch', 'out', 'nuplayer.bin')   # 由 patch/build_hook.sh 编译
NUPLAYER_CODE_SHA = '2bbda30e05a539e08c5a3184b1a2fb34867e599c921f5f65abeb16aa0d61abf5'
NUPLAYER_AT = 0x7c174      # 代码段里一段 3724 字节全零的空隙（函数之间的对齐填充）
NUPLAYER_CALL = (0xd6170, '68074939')   # ldrb w8, [x27, #0x241]：读“空间音频已打开”，改成调用上面那段
NUPLAYER_PROP = 0x17c4a8   # PKR110 原厂库 property_get_int32 的 PLT 槽（GOT 0x18a2b0）
HOOK = os.path.join(HERE, 'patch', 'out', 'hook.bin')  # 这两个由 patch/build_hook.sh 编译
HOOK_DMS = os.path.join(HERE, 'patch', 'out', 'hook_dms.bin')
AC4DEC = 'system/system_ext/lib64/dolbyaidl/libcodec2_soft_ac4dec_dolby.so'
AC4DEC_SHA = '356ed05e5352d1af9c134ccfa88d6c6b19e3a1a75a1ebb50535d4b2ba96f65dc'
# AC4 解码器里两个函数和 E-AC3 解码器同名，服务先加载 E-AC3，AC4 就调到了 E-AC3 的那个：
# E-AC3 的初始化按大得多的结构写，越界写坏旁边的参数表，解码服务随后崩溃。改成直接调自己的。
AC4DEC_FIX = [  # 位置、原指令（bl 到外部调用表）、改成直接 bl 到本库里的函数
    (0x2cf3cc, '89340094', 0x2d1470),  # initexecparams
    (0x2cf4f0, '50340094', 0x2d1400),  # displaybanner
]
# AC4 输出多声道 / 7.1.4（patch/hook_ac4.c），config.conf 的 AC4_MC 控制；属性 debug.mio.dolby.ac4mc 没设时和原来完全一样。
AC4_HOOK = os.path.join(HERE, 'patch', 'out', 'hook_ac4.bin')
AC4_HOOK_SHA = 'b4596d154b99027c561294fb2b24041cce22e704b3534abfe64f2cba67a92b38'
AC4_HOOK_AT = 0x2e25c0     # 代码段末尾空白处（与 hook_ac4.ld 一致），开头是 8 条跳转的入口表
AC4_QUERY_MEM = 0x2dc6c0   # dlb_ac4dec_v2_query_mem 的外部调用表
AC4_MC = [  # 位置、原指令、改成 b/bl 到入口表第几条
    (0x2d017c, '51310094', 'bl', 0),   # ac4dec_wrapper_query_memory：bl dlb_ac4dec_v2_query_mem
    (0x2d04e0, '78300094', 'bl', 4),   # ac4dec_wrapper_open：bl dlb_ac4dec_v2_query_mem
    (0x2d0af8, '237968b8', 'bl', 8),   # ac4dec_wrapper_decode：ldr w3, [x9, x8, lsl #2]（按环绕模式查输出方式）
    (0x2cf234, '40008052', 'b', 12),   # Ac4DynamicConfig 虚表 0x78：mov w0, #2
    (0x2d2514, '00013fd6', 'bl', 16),  # C2SoftAc4Dec::process 每解一帧前：blr x8（虚表 0x98 setPCMOutConfig）；播放中换声道
    (0x2d0dd8, '562e0094', 'bl', 20),  # ac4dec_wrapper_decode：bl dlb_ac4dec_v2_decode@plt（12 声道对象渲染）
    (0x2cfeec, 'b1310094', 'bl', 24),  # Ac4DecClient::ac4dec_process：bl processac4output@plt（12 声道直出与淡入）
    (0x2d4578, 'a003993c', 'bl', 28),  # C2SoftAc4Dec::IntfImpl：stur q0, [x29, #-0x70]（放宽声道上限到 12）
]
AC4_PC_CTX = (0x2d2508, '880240f9e00314aa084d40f9')   # 前面三条：ldr x8, [x20]；mov x0, x20；ldr x8, [x8, #0x98]
# 输出缓冲 64 KB：原来剩不到 8921 字节就停（双声道一帧），改成剩不到 53521 字节就停（12 声道 2230 个采样）
AC4_ROOM = (0x2d24f8, '095b8492', '09229a92')   # mov x9, #-0x22d9 -> mov x9, #-0xd111
# 原库的客户端只按 2 声道留了地方，多声道时会写坏内存（实测 8 声道时解码服务因“栈被破坏”崩溃）：
#   ac4dec_open 给“每个声道一个指针”的表只分配 16 字节（2 个），包装层会按声道数写满 -> 改成 128 字节（16 个，够 12 声道）；
#   processac4output 在栈上也只留 2 个指针的位置 -> 栈帧加大 0x40，指针表挪到新加的地方。双声道时只是多占一点内存。
AC4_CLIENT_FIX = [  # 位置、原指令、新指令
    (0x2cf548, '01028052', '01108052'),   # mov w1, #0x10 -> #0x80（calloc 的大小）
    (0x2cf684, 'ff8301d1', 'ff8302d1'),   # sub sp, sp, #0x60 -> #0xa0
    (0x2cfa08, 'ff830191', 'ff830291'),   # add sp, sp, #0x60 -> #0xa0
    (0x2cf728, 'ed230091', 'ed830191'),   # add x13, sp, #0x8 -> #0x60
    (0x2cf72c, 'ffff00a9', 'ff7f06a9'),   # stp xzr, xzr, [sp, #0x8] -> [sp, #0x60]
    (0x2cf738, 'ea230091', 'ea830191'),   # add x10, sp, #0x8 -> #0x60
    (0x2cf7b4, 'ec230091', 'ec830191'),   # add x12, sp, #0x8 -> #0x60
]
# 外层每解完一帧都会问核心“这路输入节目是哪一种”（dlb_ac4dec_v2_get_input_presentation_channel_config）：
#   0 = 对象内容（A-JOC），8 = IMS，10 = 带全景声内容的 IMS，其它 = 普通声道。
# 原来只把它记成“是不是 IMS/对象”（是 1、不是 0，初值 1），变了才打一行 "channel_config(0x%x) in dlb_ac4dec_v2_decode"，
# 所以 IMS 和 A-JOC 一开始不打、互相切换也不打。改成记“种类 + 2”（2 / 10 / 12，普通声道仍是 0）：
# 每个解码器的第一帧、以及中途换了种类，都会打这一行，后台小程序据此认 AC4 IMS / A-JOC（不用读文件头）。
# 这个值后面只按“零 / 非零”用（决定要不要关 IEQ），含义不变；多出来的只是 IMS/对象内容在第 2 帧把同样的设置再设一遍
# （普通声道内容原来就是这样），tests/ac4core 在真机上逐样本比对过，解码结果一字节不差。
AC4_KIND_LOG = (0x2d0e30, '35008052', '75080011')   # mov w21, #1 -> add w21, w3, #2
PATCHED = {  # 打完补丁后应有的校验值，见 patch/patch_libs.py
    patch_libs.AIDL: '4ea073f978f64c61e6cc0fad5ae16111c1eb905812cd291599a5c4a177dca5e9',    # 换设备时转告杜比音效核心
    patch_libs.DMSHAL: '53b86a55f9a43dd7fdf0cdf4441db5746d7e7102a2bba1e1b97f74fe8b320e04',  # 解码器问设备时，答案从 HIDL 管理服务取；空间音频在处理双声道时不加环绕
    AC4DEC: '2b22e8c322b8c7994571e97ab1b842e4e8555d47ab79bc6b77742ebd6ddee072',  # AC4 调自己的初始化函数；支持 5.1 及 7.1.4（12 声道对象渲染）；AC4_IMS 开关；仅对 IMS 生效的实时 Q28 Biquad 调音（debug.mio.dolby.ac4tune=1..3）；每个解码器第一帧和换种类时打出核心报告的节目类型（见 AC4_KIND_LOG）
}
# NoMount 给新建的目录不会更新上级目录的链接数，检测软件能据此看出 /system_ext/lib64 和 /vendor/etc 被改过。
# 所以不再新建目录：解码器的库直接放进 /system_ext/lib64（PKR110 上没有同名文件），
# /vendor/etc/dolby 不再放，改读 /odm/etc/dolby 里同一份配置（原系统就有这个目录）。
# 杜比 App 同理：不再新建 LunarisDolby 目录，APK 直接放进 /system_ext/priv-app。
# 用 build_app.py 生成的版本（加了“通知显示音频信息”），签名是 app/sign 里的。
APP = os.path.join(HERE, 'app', 'out')
APK_OLD, APK_NEW = 'system/system_ext/priv-app/LunarisDolby/LunarisDolby.apk', 'system/system_ext/priv-app/LunarisDolby.apk'
HELPER = ('audioinfo', 'atmosprobe', 'quiet.dex')
LIBDIR_OLD, LIBDIR_NEW = 'system/system_ext/lib64/dolbyaidl/', 'system/system_ext/lib64/'
VENDOR_DAX, ODM_DAX = 'system/vendor/etc/dolby/dax-default.xml', 'system/odm/etc/dolby/dax-default.xml'
RUNPATH_OLD, RUNPATH_NEW = b'$ORIGIN/../../lib64/dolbyaidl', b'$ORIGIN/../../lib64'
DAX_OLD, DAX_NEW = b'/vendor/etc/dolby', b'/odm/etc////dolby'  # 长度相同；多个斜杠等于一个
TEXT_FIX = {  # 包内原路径：(改哪种, 应有几处, 改完的校验值)
    'system/system_ext/bin/hw/dolbycodecservice': ('runpath', 1, 'f0751347b8a7c6dcf7d17ea7bfc2b4e1759b9c1c02ac47dd9ee0dda32d264343'),
    'system/system_ext/bin/hw/vendor.dolby.dms.service': ('runpath', 1, '1f8d6f4f90c820327a87a906c4d2b86448a05a5daa9a14be404c502f901df931'),
    'system/system_ext/lib64/dolbyaidl/libdlbdsservice_dolby.so': ('dax', 3, 'd3df0fa32836b6ef17b3cf9c819a32cb42ac7a2510cb3b0edfa046b681a3a707'),
    'system/vendor/lib64/libdlbdsservice.so': ('dax', 1, '20c76ccedaf27a1e5a3b44d9f031c32158999742aef09ffd4ee09abe238b0e69'),
}
DROP = ('system/vendor/lib64/dolbyaidl/', 'system/vendor/etc/audio/', VENDOR_DAX)
CODECS = 'system/vendor/etc/media_codecs_c2_audio.xml'
CODECS_C2_STOCK_SHA = 'e972ce7a64b30419379b40cc8940d0f8ae159f2b5da4cb755da3b18e33196652'
CODECS_C2_OURS_SHA = '7e922d5fa908e77d464b39d40d93914e099da08a87ecdc6e398b334717175166'
# 1.6.1：不新增 /vendor/etc 文件名，把杜比声明合并进原厂已有的 vendor_audio 清单。
# PKR110 当前清单经 root 只读核验，与此基线逐字节相同；保留 c2 清单中的 QTI 原厂 codec，
# 只从 c2 清单移出两条 Dolby 声明，避免它们同时出现在两个被 include 的文件中。
CODECS_VENDOR = 'system/vendor/etc/media_codecs_vendor_audio.xml'
CODECS_VENDOR_STOCK_SHA = '7243761f12b860cd9edc37295f3f3452d159e11249baab8525e59f65f5e392dc'
CODECS_VENDOR_OURS_SHA = 'dbadadf74ffced7c630c06751ac6e100fb5c417767d62a03d6c00643997cade8'
CODECS_VENDOR_STOCK = '''<?xml version="1.0" encoding="utf-8" ?>
<!-- Copyright (C) 2015-2021 The Linux Foundation. All rights reserved.
     Not a contribution.
     Copyright (C) 2012 The Android Open Source Project

     Licensed under the Apache License, Version 2.0 (the "License");
     you may not use this file except in compliance with the License.
     You may obtain a copy of the License at

          http://www.apache.org/licenses/LICENSE-2.0

     Unless required by applicable law or agreed to in writing, software
     distributed under the License is distributed on an "AS IS" BASIS,
     WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
     See the License for the specific language governing permissions and
     limitations under the License.
-->
<Included>
    <Decoders>
        <MediaCodec name="OMX.google.opus.decoder" type="audio/opus" update="true" rank="100"/>
        <!-- SimpleOMXComponet based software decoder-->
    </Decoders>
</Included>
'''
sha = lambda b: hashlib.sha256(b).hexdigest()

# 游戏杜比（GameDAP，官方路线，见 module/atmosgame.sh 档位 3）：
# 一加 11 这类官方杜比机上，游戏的 5.1.2 由 AudioFlinger 交给杜比的“游戏音效”（DAP_game）渲染成双声道。
# 需要三个原厂文件（不在原压缩包里，放在 stock/gamedap/，不进 git）：
GAMEDAP = os.path.join(HERE, 'stock', 'gamedap')
GAMEDAP_IN = {  # 文件名：(校验值, 包内位置或 None, 标签)
    # 杜比游戏音效核心，来自 hardware_dolby_OP13/proprietary/vendor/lib64/soundfx/libswgamedap.so
    'libswgamedap.so': ('fc13739ce7a61e811d64e7f3c600456605e42e3cebfab64d5a4ab8679cb34302', 'system/vendor/lib64/soundfx/libswgdp.so', 'u:object_r:vendor_file:s0'),
    # 上面那个库要用的参数库，同一来源（vendor/lib64/）；本机 /vendor/lib64 没有同名文件
    'libspatializerparamstorage.so': ('6b839d1793930fed6da6a36c163be1f0e1b24322105af7ae73526c508c4d9b88', 'system/vendor/lib64/libspatializerparamstorage.so', 'u:object_r:vendor_file:s0'),
    # 一加 11（PHB110）/system_ext/lib64/libgameextimpl.so：判断支不支持、在 AudioFlinger 里建游戏音效。
    # 只在档位 3 由 atmosgame.sh 挂上，所以放在 atmosgame/ 里
    'libgameextimpl.so': ('31a368f979d6b36df3241ada2acb27f74bf3a8926910250a948eb34db175754c', 'atmosgame/libgameextimpl.so', None),
}
# 游戏音效的 AIDL 外壳：拿原压缩包里杜比音效的外壳（libswdapaidl.so，没打过补丁的）改出一份
GDP_AIDL = 'system/vendor/lib64/soundfx/libswgdpaidl.so'
EFFECTS = 'system/odm/etc/audio_effects_config.xml'
# 以前各版本放进去的音效配置（装着旧版时系统读到的就是它），从旧版直接更新时也要认
EFFECTS_OLD = [
    'ea3a9a77edf3601a02fe5ee1643f27924ed856f565ae95468ce3695a6d02e783',  # 1.0.0 测试版 – 1.4.0：还没登记游戏音效
]
GDP_STR = [  # 位置、原字节、新字节（长度相同）
    (0xdcdf, b'/vendor/lib64/soundfx/libswdap.so\0', b'/vendor/lib64/soundfx/libswgdp.so\0'),   # 加载的核心库
    (0x116b0, b'9d4921da-8225-4f29-aefa-39537a04bcaa\0', b'3783c334-d3a0-4d13-874f-0032e5fb80e2\0'),   # 实现 uuid（DAP_game）
    (0x54cf2, b'libswdapaidl.so\0', b'libswgdpaidl.so\0'),   # 自己的库名
]
GDP_HOOK = os.path.join(HERE, 'patch', 'out', 'hook_gdp.bin')   # 8 进 2 出，由 patch/build_hook.sh 编译
GDP_HOOK_SHA = 'ccfcbb7848ced19e6131f7602d69c4af31f5794e6e017d788ce84ada13aae796'
GDP_AT = 0x45240        # 代码段末尾空白处（与 hook_gdp.ld 一致）
GDP_CALLS = [  # 位置、原指令、跳到补丁里哪里（相对 GDP_AT）、是否 bl
    (0x1b5ec, 0xd10183ff, 0x000, False),   # DolbyDapEffect::effectProcessImpl 开头：整个换掉
    (0x196fc, 0x52800089, 0x1d4, True),    # DolbyDapContext::applyConfig：mov w9,#4 前填好输入、输出声道
    (0x2d8d4, 0xd342fc08, 0x208, True),    # EffectImpl::process：lsr x8,x0,#2（输出能写多少）按声道比换算
]
GDP_SHA = '95fd566caf9fdb8280d1d611e180d7cf50367d2a4a4cc5260642064b2f6611f5'
GDP_EFFECTS = [  # 加进音效配置：(插在哪一行后面的前缀, 新行)
    ('        <library name="dolby_dap_lab" ', '        <library name="dolby_gamedap" path="libswgdpaidl.so" />\n'),
    ('        <effect name="dap" ', '        <effect name="gamedap" library="dolby_gamedap" uuid="3783c334-d3a0-4d13-874f-0032e5fb80e2" type="12ea851f-0e12-4bde-a5e5-71f5651e9f96" />\n'),
]

def gamedap_aidl(lib):
    assert sha(lib) == patch_libs.AIDL_SHA
    b = bytearray(lib)
    for at, old, new in GDP_STR:
        assert len(old) == len(new) and b[at:at + len(old)] == old, hex(at)
        b[at:at + len(new)] = new
    hook = open(GDP_HOOK, 'rb').read()
    assert sha(hook) == GDP_HOOK_SHA, '补丁代码和审过的版本不同'
    patch_libs.put_code(b, GDP_AT, hook)
    for at, old, to, link in GDP_CALLS:
        assert struct.unpack_from('<I', b, at)[0] == old, hex(at)
        struct.pack_into('<I', b, at, (0x94000000 if link else 0x14000000) | (((GDP_AT + to - at) >> 2) & 0x3ffffff))
    b = bytes(b)
    assert sha(b) == GDP_SHA and len(b) == len(lib), sha(b)
    return b

def gamedap_effects(xml):
    lines = xml.splitlines(True)
    for prefix, new in reversed(GDP_EFFECTS):
        at = [i for i, l in enumerate(lines) if l.startswith(prefix)]
        assert len(at) == 1, prefix
        lines.insert(at[0] + 1, new)
    return ''.join(lines)

def split_codecs(xml):
    """移除 c2 清单中的 Dolby 项但保留 PKR 的其余 decoders/encoders。"""
    blocks = re.findall(r'[ \t]*<MediaCodec name="c2\.dolby\..*?</MediaCodec>\n', xml, re.S)
    assert len(blocks) == 2, blocks
    assert sha(CODECS_VENDOR_STOCK.encode()) == CODECS_VENDOR_STOCK_SHA
    end = '    </Decoders>\n'
    assert CODECS_VENDOR_STOCK.count(end) == 1
    c2 = re.sub(r'[ \t]*<MediaCodec name="c2\.dolby\..*?</MediaCodec>\n', '', xml, flags=re.S)
    assert 'c2.dolby.' not in c2
    vendor = CODECS_VENDOR_STOCK.replace(end, ''.join(blocks) + end)
    return c2, vendor

def player_rows():
    lib = open(PLAYER, 'rb').read()
    assert sha(lib) == PLAYER_SHA, '系统播放器原文件不对'
    t = ''
    for at, old, to in PLAYER_FIX:
        old = bytes.fromhex(old)
        assert lib[at:at + 4] == old, hex(at)
        word = int.from_bytes(old, 'little')  # 必须是 cbz w0，并且跳到同一个地方
        assert word & 0xff00001f == 0x34000000 and at + ((word >> 5) & 0x7ffff) * 4 == to, hex(at)
        new = (0x14000000 | (to - at) // 4).to_bytes(4, 'little')
        t += '%x\t%s\t%s\t%s\n' % (at, old.hex(), new.hex(), ''.join('\\%03o' % b for b in new))
    return t.encode()

def nuplayer_rows():
    lib = open(NUPLAYER, 'rb').read()
    assert sha(lib) == NUPLAYER_SHA, '系统播放器原文件不对'
    code = open(NUPLAYER_CODE, 'rb').read()
    assert sha(code) == NUPLAYER_CODE_SHA and len(code) % 4 == 0, '补丁代码和审过的版本不同'
    w = struct.unpack_from('<I', code, 0x10)[0]
    tgt = NUPLAYER_AT + 0x10 + (((w & 0x3ffffff) << 2) if not (w & 0x2000000) else ((w & 0x3ffffff) - (1 << 26)) << 2)
    assert w >> 26 == 0x25 and tgt == NUPLAYER_PROP, '补丁没有调用 PKR110 的 property_get_int32'
    rx = [p for p in patch_libs.phdrs(lib) if p['type'] == 1 and p['flags'] & 1][0]
    # 补丁放在 .text 里函数之间的全零空隙：整段都在可执行段内，且必须是 0
    assert rx['off'] == rx['va'] == 0x7b000, hex(rx['va'])
    assert rx['va'] <= NUPLAYER_AT and NUPLAYER_AT + len(code) <= rx['va'] + rx['fsz'], hex(NUPLAYER_AT)
    assert lib[NUPLAYER_AT:NUPLAYER_AT + len(code)] == bytes(len(code)), '补丁位置不是空的'
    assert not (NUPLAYER_AT <= NUPLAYER_CALL[0] < NUPLAYER_AT + len(code)), '补丁位置盖住了调用点'
    rows = [(NUPLAYER_AT + i, bytes(4), code[i:i + 4]) for i in range(0, len(code), 4)]
    at, old = NUPLAYER_CALL      # 最后才改调用的地方，没写完也不会用到
    call = (0x94000000 | (((NUPLAYER_AT - at) // 4) & 0x3ffffff)).to_bytes(4, 'little')
    rows.append((at, bytes.fromhex(old), call))
    for at, old, new in rows:
        assert lib[at:at + 4] == old, hex(at)
    return ''.join('%x\t%s\t%s\t%s\n' % (a, o.hex(), n.hex(), ''.join('\\%03o' % b for b in n)) for a, o, n in rows if n != o).encode()

def runpath_at(lib):
    ph = patch_libs.phdrs(lib)
    off = lambda va: next(p['off'] + va - p['va'] for p in ph if p['type'] == 1 and p['va'] <= va < p['va'] + p['fsz'])
    d = next(p for p in ph if p['type'] == 2)
    tags = {}
    for i in range(0, d['fsz'], 16):
        tag, val = struct.unpack_from('<qQ', lib, d['off'] + i)
        tags.setdefault(tag, val)
    return off(tags[5]) + tags[29]  # DT_STRTAB + DT_RUNPATH

def fix_text(name, lib):
    kind, count, want = TEXT_FIX[name]
    old, new = (RUNPATH_OLD + b'\0', RUNPATH_NEW + b'\0' * (len(RUNPATH_OLD) - len(RUNPATH_NEW) + 1)) if kind == 'runpath' else (DAX_OLD, DAX_NEW)
    assert len(old) == len(new) and lib.count(old) == count, (name, lib.count(old))
    if kind == 'runpath':
        assert lib.index(old) == runpath_at(lib), name  # 改的正是运行时找库的目录
    new_lib = lib.replace(old, new)
    assert len(new_lib) == len(lib)
    assert sha(new_lib) == want, name
    return new_lib

def fix_ac4dec(lib):
    assert sha(lib) == AC4DEC_SHA, AC4DEC
    b = bytearray(lib)
    rx = [p for p in patch_libs.phdrs(lib) if p['type'] == 1 and p['flags'] & 1][0]
    off = lambda va: va - rx['va'] + rx['off']
    assert all(rx['va'] <= v < rx['va'] + rx['fsz'] for at, _, to in AC4DEC_FIX for v in (at, to))
    for at, old, to in AC4DEC_FIX:
        o = off(at)
        assert b[o:o + 4] == bytes.fromhex(old), hex(at)
        word = int.from_bytes(b[o:o + 4], 'little')
        assert word >> 26 == 0x25, hex(at)  # 原来是 bl
        assert b[off(to):off(to) + 4] == bytes.fromhex('5f2403d5'), hex(to)  # 目标是函数开头（bti c）
        b[o:o + 4] = (0x94000000 | ((to - at) // 4) & 0x3ffffff).to_bytes(4, 'little')
    hook = open(AC4_HOOK, 'rb').read()
    assert sha(hook) == AC4_HOOK_SHA, '补丁代码和审过的版本不同'
    at, old = AC4_PC_CTX
    assert b[off(at):off(at) + len(old) // 2] == bytes.fromhex(old), '0x2d2514 前面不是调虚表 0x98'
    for at, old, kind, slot in AC4_MC:
        o = off(at)
        assert b[o:o + 4] == bytes.fromhex(old), hex(at)
        word = int.from_bytes(b[o:o + 4], 'little')
        if kind == 'bl':
            assert word >> 26 == 0x25 and at + ((word & 0x3ffffff) << 2) == AC4_QUERY_MEM or at in (0x2d0af8, 0x2d2514, 0x2d0dd8, 0x2cfeec, 0x2d4578), hex(at)
        to = AC4_HOOK_AT + slot
        b[o:o + 4] = ((0x94000000 if kind == 'bl' else 0x14000000) | ((to - at) // 4) & 0x3ffffff).to_bytes(4, 'little')
    for at, old, new in [AC4_ROOM, AC4_KIND_LOG] + AC4_CLIENT_FIX:
        assert b[off(at):off(at) + 4] == bytes.fromhex(old), hex(at)
        b[off(at):off(at) + 4] = bytes.fromhex(new)
    patch_libs.put_code(b, AC4_HOOK_AT, hook)
    return bytes(b)

def patched(name, lib):
    if name == AC4DEC:
        new = fix_ac4dec(lib)
    elif name == patch_libs.AIDL:
        assert sha(lib) == patch_libs.AIDL_SHA, name
        hook = open(HOOK, 'rb').read()
        assert sha(hook) == patch_libs.HOOK_SHA, '补丁代码和审过的版本不同'
        new = patch_libs.patch_aidl(lib, hook)[0]
    else:
        assert sha(lib) == patch_libs.DMSHAL_SHA, name
        hook = open(HOOK_DMS, 'rb').read()
        assert sha(hook) == patch_libs.HOOK_DMS_SHA, '补丁代码和审过的版本不同'
        new = patch_libs.patch_dmshal(lib, hook)[0]
    assert sha(new) == PATCHED[name] and len(new) == len(lib), (name, sha(new))
    return new

def main():
    raw = open(SRC, 'rb').read()
    assert sha(raw) == SRC_SHA, '原压缩包已变化'
    z = zipfile.ZipFile(SRC)
    out = {}
    for root, _, files in os.walk(MOD):
        for f in files:
            p = os.path.join(root, f)
            b = open(p, 'rb').read()
            assert b'\r' not in b or p.endswith('.hrir'), 'CRLF: ' + p   # .hrir 是二进制数据
            out[os.path.relpath(p, MOD).replace(os.sep, '/')] = b
    for f in ('install-app.sh', 'sepolicy.rule'):
        out[f] = z.read(f)
    want = dict(reversed(l.split()) for l in open(os.path.join(APP, 'sha256.txt')))
    app = {f: open(os.path.join(APP, f), 'rb').read() for f in ('LunarisDolby.apk',) + HELPER}
    assert all(sha(b) == want[f] for f, b in app.items()), 'app/out 和 build_app.py 生成的不同'
    for f in HELPER: out[f] = app[f]
    old, new = b'/system/system_ext/priv-app/LunarisDolby/LunarisDolby.apk', b'/system/system_ext/priv-app/LunarisDolby.apk'
    assert out['install-app.sh'].count(old) == 1
    out['install-app.sh'] = out['install-app.sh'].replace(old, new)
    # 本地编译的 APK 签名和系统里已装的旧版不同：把 pm 的失败原因说清楚，并告诉用户怎么处理
    old_pm = b'"$BB" timeout -s TERM -k 1 35 pm install -r --user 0 "$T/base.apk" || exit 1'
    new_pm = (
        b'out=$("$BB" timeout -s TERM -k 1 35 pm install -r --user 0 "$T/base.apk" 2>&1); rc=$?\n'
        b'echo "$out"\n'
        b'if [ "$rc" != 0 ]; then\n'
        b'    case "$out" in\n'
        b"        *INCOMPATIBLE*|*signature*|*\xe7\xad\xbe\xe5\x90\x8d*)\n"
        b"            echo '\xe6\x97\xa7\xe7\x89\x88\xe6\x9d\x9c\xe6\xaf\x94 App \xe4\xb8\x8e\xe6\x9c\xac\xe6\xa8\xa1\xe5\x9d\x97\xe9\x87\x8c\xe7\x9a\x84 APK \xe7\xad\xbe\xe5\x90\x8d\xe4\xb8\x8d\xe5\x90\x8c\xef\xbc\x8c\xe6\x97\xa0\xe6\xb3\x95\xe8\xa6\x86\xe7\x9b\x96\xe5\xae\x89\xe8\xa3\x85\xe3\x80\x82'\n"
        b"            echo '\xe8\xaf\xb7\xe5\x88\xb0\xe2\x80\x9c\xe8\xae\xbe\xe7\xbd\xae \xe2\x86\x92 \xe5\xba\x94\xe7\x94\xa8 \xe2\x86\x92 \xe6\x9d\x9c\xe6\xaf\x94\xe5\x85\xa8\xe6\x99\xaf\xe5\xa3\xb0\xe2\x80\x9d\xe5\x8d\xb8\xe8\xbd\xbd\xe6\x97\xa7\xe7\x89\x88\xef\xbc\x8c\xe7\x84\xb6\xe5\x90\x8e\xe9\x87\x8d\xe5\x90\xaf\xe6\x89\x8b\xe6\x9c\xba\xe8\xae\xa9\xe6\xa8\xa1\xe5\x9d\x97\xe9\x87\x8d\xe6\x96\xb0\xe5\xae\x89\xe8\xa3\x85\xe3\x80\x82' ;;\n"
        b'    esac\n'
        b'    exit 1\n'
        b'fi'
    )
    assert out['install-app.sh'].count(old_pm) == 1
    out['install-app.sh'] = out['install-app.sh'].replace(old_pm, new_pm)
    labels = {}
    for l in z.read('labels.tsv').decode().splitlines():
        s, mode, label = l.split('\t'); labels[s] = (mode, label)
    rows = []
    done = set()
    for l in z.read('mounts.tsv').decode().splitlines():
        s, target, h = l.split('\t')
        b = z.read(s)
        assert sha(b) == h, s
        if s.startswith(DROP): continue
        # PKR110：底包里的这份配置就是本机原厂文件 + 两个杜比解码器条目（其余逐字节相同），
        # 直接整份放上去，不裁掉 c2.qti.*，免得 ALAC / APE / DSD 这些原厂解码器从列表里消失。
        # （上游 PJZ110 构建会裁成只剩杜比两项；本树保留 PKR 原厂完整清单，不采用裁剪。）
        if s == EFFECTS: b = gamedap_effects(b.decode()).encode(); done.add(s)
        if s in PATCHED: b = patched(s, b); done.add(s)
        if s in TEXT_FIX: b = fix_text(s, b); done.add(s)
        mode, label = labels[s]
        if s == CODECS:
            assert sha(b) == CODECS_C2_STOCK_SHA, 'PKR110 c2 codec baseline changed'
            c2, vendor = split_codecs(b.decode())
            assert sha(c2.encode()) == CODECS_C2_OURS_SHA, sha(c2.encode())
            assert sha(vendor.encode()) == CODECS_VENDOR_OURS_SHA, sha(vendor.encode())
            # 与 PJZ110 上游相同：Dolby entries 移入原厂已有的 vendor_audio 文件；
            # PKR110 特例是不能丢掉 c2 文件里的 QTI 原厂解码器和编码器。
            out[CODECS] = c2.encode()
            rows.append((CODECS, target, len(c2.encode()), mode, label))
            out[CODECS_VENDOR] = vendor.encode()
            rows.append((CODECS_VENDOR, '/' + CODECS_VENDOR[len('system/'):], len(vendor.encode()), mode, label))
            done.add(CODECS)
            continue
        if s.startswith(LIBDIR_OLD):
            assert target == '/' + s[len('system/'):] and '/' not in s[len(LIBDIR_OLD):]
            s = LIBDIR_NEW + s[len(LIBDIR_OLD):]; target = '/' + s[len('system/'):]
            assert s not in out, s
        if s == APK_OLD:
            s, target, b = APK_NEW, '/' + APK_NEW[len('system/'):], app['LunarisDolby.apk']; done.add(APK_OLD)
        out[s] = b
        rows.append((s, target, len(b), mode, label))
    assert done == set(PATCHED) | set(TEXT_FIX) | {APK_OLD, EFFECTS, CODECS}, done
    for f, (h, s, label) in GAMEDAP_IN.items():   # 游戏杜比
        b = open(os.path.join(GAMEDAP, f), 'rb').read()
        assert sha(b) == h, f
        assert s not in out, s
        out[s] = b
        if label: rows.append((s, '/' + s[len('system/'):], len(b), '0644', label))
    b = gamedap_aidl(z.read(patch_libs.AIDL))
    assert GDP_AIDL not in out
    out[GDP_AIDL] = b
    rows.append((GDP_AIDL, '/' + GDP_AIDL[len('system/'):], len(b), '0644', 'u:object_r:vendor_file:s0'))
    assert sha(z.read(VENDOR_DAX)) == sha(out[ODM_DAX]), '两份杜比配置不同，不能只留 odm 那份'
    assert not any(t.startswith(('/system_ext/lib64/dolbyaidl', '/vendor/etc/dolby', '/system_ext/priv-app/LunarisDolby/')) for _, t, *_ in rows)
    out['files.tsv'] = ''.join(f'{s}\t{t}\t{n}\t{l}\n' for s, t, n, m, l in rows).encode()
    out['labels.tsv'] = ''.join(f'{s}\t{m}\t{l}\n' for s, t, n, m, l in rows).encode()
    v = ''
    for name, src, target, label in VINTF:
        b = open(os.path.join(HERE, src), 'rb').read(); out['early/' + name] = b
        v += f'{name}\t{target}\t{STOCK[target]}\t{sha(b)}\t{label}\n'
    out['early/vintf.tsv'] = v.encode()
    out['stock.conf'] = f"EFFECTS_STOCK={STOCK['/odm/etc/audio_effects_config.xml']}\nEFFECTS_OURS={sha(out['system/odm/etc/audio_effects_config.xml'])}\n".encode()
    assert sha(out[EFFECTS]) not in EFFECTS_OLD
    out['stock.conf'] += f'EFFECTS_OLD="{" ".join(EFFECTS_OLD)}"\n'.encode()
    out['stock.conf'] += f'PLAYER_STOCK={PLAYER_SHA}\n'.encode()
    out['stock.conf'] += f'NUPLAYER_STOCK={NUPLAYER_SHA}\n'.encode()
    out['stock.conf'] += (
        f'CODECS_C2_STOCK={CODECS_C2_STOCK_SHA}\nCODECS_C2_OURS={CODECS_C2_OURS_SHA}\n'
        f'CODECS_VENDOR_STOCK={CODECS_VENDOR_STOCK_SHA}\nCODECS_VENDOR_OURS={CODECS_VENDOR_OURS_SHA}\n'
    ).encode()
    out['player.tsv'] = player_rows()
    out['nuplayer.tsv'] = nuplayer_rows()
    prop = dict(l.split('=', 1) for l in out['module.prop'].decode().splitlines())
    os.makedirs(DIST, exist_ok=True)
    dst = os.path.join(DIST, f"{prop['id']}-{prop['version']}.zip")
    with zipfile.ZipFile(dst, 'w', zipfile.ZIP_DEFLATED, compresslevel=9) as w:
        for name in sorted(out):
            i = zipfile.ZipInfo(name, (2026, 12, 2, 0, 0, 0))
            i.create_system = 3
            i.external_attr = (0o100755 if name.endswith('.sh') or '/bin/hw/' in name or name in ('audioinfo', 'atmosprobe') else 0o100644) << 16
            i.compress_type = zipfile.ZIP_DEFLATED
            w.writestr(i, out[name])
    print(dst); print('文件', len(rows), '条，压缩包', os.path.getsize(dst), '字节，sha256', sha(open(dst, 'rb').read()))
main()
