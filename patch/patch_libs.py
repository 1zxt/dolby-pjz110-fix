# 在电脑上给两个库打补丁，不碰手机。用法：python patch_libs.py
# 1) libswdapaidl.so：换设备时把设备转告杜比音效核心（见 hook.c）
# 2) libdmshal_dolby.so：解码器问“现在用什么设备”时，答案改从杜比音效用的管理服务（HIDL）取；
#    手机自带的空间音频在处理双声道声音时，让解码器不再加环绕（见 hook_dms.c）
#    test5 试过让解码器整个改连 HIDL 服务：它给不出 AC4 启动要的 16 字节，AC4 会静音，不要再那样做
import hashlib, os, struct, sys, zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(HERE, '..', '一加13官方c17103杜比全景+解码器_KSU_1.zip')
OUT = os.path.join(HERE, 'out')
AIDL = 'system/vendor/lib64/soundfx/libswdapaidl.so'
DMSHAL = 'system/system_ext/lib64/dolbyaidl/libdmshal_dolby.so'
AIDL_SHA = 'd2c8a42ba788ab8dbda50ca2ae2dbe34c86a9f2822090c460be4ec9a2bd6760b'
DMSHAL_SHA = '9eabbcd4283147ebf4b7658ac2df9a1cce54de88fda730d6936e1fcf22ff28bd'
HOOK_SHA = '09efd371806be4379e4c779ae31123db04553df53bcad3542cadb1263310d883'
HOOK_DMS_SHA = '36f70796709557ee881254a177a4dc21df8e16004733d397cad665ce740433f9'
sha = lambda b: hashlib.sha256(b).hexdigest()

# ---------- ELF 小工具 ----------
def phdrs(b):
    phoff, = struct.unpack_from('<Q', b, 0x20)
    phentsize, phnum = struct.unpack_from('<HH', b, 0x36)
    out = []
    for i in range(phnum):
        o = phoff + i * phentsize
        p_type, p_flags, p_off, p_va, p_pa, p_fsz, p_msz, p_al = struct.unpack_from('<IIQQQQQQ', b, o)
        out.append(dict(at=o, type=p_type, flags=p_flags, off=p_off, va=p_va, fsz=p_fsz, msz=p_msz, al=p_al))
    return out

def set_seg_size(b, ph, size):
    struct.pack_into('<QQ', b, ph['at'] + 0x20, size, size)

def dynamic(b):
    d = [p for p in phdrs(b) if p['type'] == 2][0]
    ent = []
    for o in range(d['off'], d['off'] + d['fsz'], 16):
        tag, val = struct.unpack_from('<qQ', b, o)
        ent.append((o, tag, val))
        if tag == 0: break
    return ent

def sections(b):
    shoff, = struct.unpack_from('<Q', b, 0x28)
    shentsize, shnum, shstrndx = struct.unpack_from('<HHH', b, 0x3a)
    sh = []
    for i in range(shnum):
        o = shoff + i * shentsize
        name, typ, flags, addr, off, size = struct.unpack_from('<IIQQQQ', b, o)
        sh.append(dict(at=o, name=name, type=typ, addr=addr, off=off, size=size))
    strtab = sh[shstrndx]
    for s in sh:
        e = b.index(b'\0', strtab['off'] + s['name'])
        s['n'] = b[strtab['off'] + s['name']:e].decode()
    return sh

def va2off(b, va):
    for p in phdrs(b):
        if p['type'] == 1 and p['va'] <= va < p['va'] + p['fsz']:
            return va - p['va'] + p['off']
    raise ValueError(hex(va))

# ---------- Android 压缩重定位表（APS2） ----------
def sleb_dec(b, pos):
    r = sh = 0
    while True:
        c = b[pos]; pos += 1
        r |= (c & 0x7f) << sh; sh += 7
        if not c & 0x80:
            if c & 0x40: r -= 1 << sh
            return r, pos

def sleb_enc(v):
    out = bytearray()
    while True:
        c = v & 0x7f; v >>= 7
        if (v == 0 and not c & 0x40) or (v == -1 and c & 0x40):
            out.append(c); return bytes(out)
        out.append(c | 0x80)

BY_INFO, BY_DELTA, BY_ADDEND, HAS_ADDEND = 1, 2, 4, 8

def aps2_dec(b):
    assert b[:4] == b'APS2'
    pos = 4
    n, pos = sleb_dec(b, pos)
    off, pos = sleb_dec(b, pos)
    info = addend = 0
    out = []
    while len(out) < n:
        gsize, pos = sleb_dec(b, pos)
        flags, pos = sleb_dec(b, pos)
        if flags & BY_DELTA: gdelta, pos = sleb_dec(b, pos)
        if flags & BY_INFO: info, pos = sleb_dec(b, pos)
        if flags & HAS_ADDEND:
            if flags & BY_ADDEND:
                d, pos = sleb_dec(b, pos); addend += d
        else:
            assert not flags & BY_ADDEND
            addend = 0
        for _ in range(gsize):
            if flags & BY_DELTA: off += gdelta
            else:
                d, pos = sleb_dec(b, pos); off += d
            if not flags & BY_INFO: info, pos = sleb_dec(b, pos)
            if flags & HAS_ADDEND and not flags & BY_ADDEND:
                d, pos = sleb_dec(b, pos); addend += d
            out.append((off, info & 0xffffffffffffffff, addend))
    return out, pos

def aps2_enc(rel):
    out = bytearray(b'APS2') + sleb_enc(len(rel)) + sleb_enc(0)
    prev_off = prev_add = 0
    i = 0
    while i < len(rel):
        off, info, add = rel[i]
        if add != 0:   # 单独一组：带加数
            out += sleb_enc(1) + sleb_enc(BY_INFO | BY_DELTA | BY_ADDEND | HAS_ADDEND)
            out += sleb_enc(off - prev_off) + sleb_enc(info) + sleb_enc(add - prev_add)
            prev_off, prev_add = off, add
            i += 1
            continue
        # 连续、加数为 0、位置间隔相同的一组
        delta = off - prev_off
        j = i + 1
        while j < len(rel) and rel[j][2] == 0 and rel[j][0] - rel[j - 1][0] == delta:
            j += 1
        if j - i == 1:
            delta = None
        same_info = all(r[1] == info for r in rel[i:j])
        flags = (BY_DELTA if delta is not None else 0) | (BY_INFO if same_info else 0)
        out += sleb_enc(j - i) + sleb_enc(flags)
        if delta is not None: out += sleb_enc(delta)
        if same_info: out += sleb_enc(info)
        for k in range(i, j):
            if delta is None: out += sleb_enc(rel[k][0] - prev_off)
            if not same_info: out += sleb_enc(rel[k][1])
            prev_off = rel[k][0]
        prev_add = 0
        i = j
    return bytes(out)

# ---------- 补丁 1：杜比音效外壳 ----------
R_AARCH64_RELATIVE = 0x403
SLOT = 0x48030            # DolbyDapContext 虚表里 setOutputDevice 那一格
OLD_TARGET = 0x1f3a0      # 原来指向 EffectContext::setOutputDevice
HOOK_AT = 0x45240         # 代码段末尾空白处（与 hook.ld 一致）
VTABLE_POINT = 0x48018

def swap_slot(b, slot, old_target, new_target):
    """把虚表里的一格（原来指向 old_target）改成指向 new_target"""
    dyn = {t: (o, v) for o, t, v in dynamic(b)}
    rela_va, rela_sz = dyn[0x60000011][1], dyn[0x60000012][1]
    rela_off = va2off(b, rela_va)
    rel, used = aps2_dec(bytes(b[rela_off:rela_off + rela_sz]))
    assert used <= rela_sz, (used, rela_sz)
    hit = [k for k, r in enumerate(rel) if r[0] == slot]
    assert len(hit) == 1, hit
    k = hit[0]
    off, info, add = rel[k]
    assert info & 0xffffffff == 0x101 and add == 0, (hex(info), add)   # R_AARCH64_ABS64 sym+0
    symtab = dyn[6][1]; sym = info >> 32
    st_value, = struct.unpack_from('<Q', b, va2off(b, symtab) + sym * 24 + 8)
    assert st_value == old_target, hex(st_value)
    rel[k] = (off, R_AARCH64_RELATIVE, new_target)
    new = aps2_enc(rel)
    chk, _ = aps2_dec(new)
    assert chk == rel
    if len(new) <= rela_sz:
        b[rela_off:rela_off + rela_sz] = new + bytes(rela_sz - len(new))
        new_va, where = rela_va, '原位置'
    else:   # 放到第一个只读段末尾的空白里
        segs = phdrs(b)
        ro = [p for p in segs if p['type'] == 1][0]
        assert ro['off'] == 0 and ro['va'] == 0
        new_va = (ro['fsz'] + 7) & ~7
        nxt = min(p['va'] for p in segs if p['type'] == 1 and p['va'] > ro['va'])
        assert new_va + len(new) <= nxt and not any(b[new_va:new_va + len(new)])
        b[new_va:new_va + len(new)] = new
        set_seg_size(b, ro, new_va + len(new))
        struct.pack_into('<Q', b, dyn[0x60000011][0] + 8, new_va)
        where = '只读段空白 0x%x' % new_va
    struct.pack_into('<Q', b, dyn[0x60000012][0] + 8, len(new))
    for s in sections(b):
        if s['n'] == '.rela.dyn':
            struct.pack_into('<QQQ', b, s['at'] + 0x10, new_va, new_va, len(new))
    return dict(relocs=len(rel), old_size=rela_sz, new_size=len(new), where=where)

def put_code(b, at, code):
    """把代码放进可执行段末尾的空白"""
    segs = phdrs(b)
    rx = [p for p in segs if p['type'] == 1 and p['flags'] & 1][0]
    end = rx['va'] + rx['fsz']
    assert rx['off'] == rx['va'] and end <= at
    nxt = min(p['va'] for p in segs if p['type'] == 1 and p['va'] > rx['va'])
    assert at + len(code) <= nxt
    assert not any(b[end:at + len(code)]), '空白处不是全 0'
    b[at:at + len(code)] = code
    set_seg_size(b, rx, at + len(code) - rx['va'])

def patch_aidl(src, hook):
    b = bytearray(src)
    # 虚表那一格确实属于 DolbyDapContext：前一格是它的析构函数
    assert struct.unpack_from('<Q', b, va2off(b, VTABLE_POINT) - 8)[0] == 0   # typeinfo 槽（由重定位填）
    info = swap_slot(b, SLOT, OLD_TARGET, HOOK_AT)
    put_code(b, HOOK_AT, hook)
    return bytes(b), info

# ---------- 补丁 2：解码器问设备时，答案从 HIDL 管理服务取 ----------
DMS_SLOT = 0x10060        # DmsHalAidl 虚表里 getIntParams 那一格
DMS_OLD = 0x9250          # 原来指向 DmsHalAidl::getIntParams
DMS_HOOK_AT = 0xf280      # 代码段末尾空白处（与 hook_dms.ld 一致）
DMS_BSS, DMS_BSS_OLD, DMS_BSS_NEW = 0x14000, 0xb0, 0xc0   # 变量区末尾加 16 字节：g_hidl、g_skip

def patch_dmshal(src, hook):
    b = bytearray(src)
    info = swap_slot(b, DMS_SLOT, DMS_OLD, DMS_HOOK_AT)
    put_code(b, DMS_HOOK_AT, hook)
    seg = [p for p in phdrs(b) if p['type'] == 1 and p['va'] == DMS_BSS]
    assert len(seg) == 1 and seg[0]['fsz'] == 0 and seg[0]['msz'] == DMS_BSS_OLD
    struct.pack_into('<Q', b, seg[0]['at'] + 0x28, DMS_BSS_NEW)
    bss = [s for s in sections(b) if s['n'] == '.bss']
    assert len(bss) == 1 and bss[0]['addr'] == DMS_BSS and bss[0]['size'] == DMS_BSS_OLD
    struct.pack_into('<Q', b, bss[0]['at'] + 0x20, DMS_BSS_NEW)
    return bytes(b), info

def main():
    z = zipfile.ZipFile(SRC)
    a, d = z.read(AIDL), z.read(DMSHAL)
    print('原 libswdapaidl.so', sha(a)); print('原 libdmshal_dolby.so', sha(d))
    if AIDL_SHA: assert sha(a) == AIDL_SHA
    if DMSHAL_SHA: assert sha(d) == DMSHAL_SHA
    hook = open(os.path.join(OUT, 'hook.bin'), 'rb').read()
    assert sha(hook) == HOOK_SHA, '代码和审过的版本不同：' + sha(hook)
    pa, info = patch_aidl(a, hook)
    dms = open(os.path.join(OUT, 'hook_dms.bin'), 'rb').read()
    assert sha(dms) == HOOK_DMS_SHA, '代码和审过的版本不同：' + sha(dms)
    pd, info2 = patch_dmshal(d, dms)
    os.makedirs(OUT, exist_ok=True)
    open(os.path.join(OUT, 'libswdapaidl.so'), 'wb').write(pa)
    open(os.path.join(OUT, 'libdmshal_dolby.so'), 'wb').write(pd)
    print('补丁后 libswdapaidl.so', sha(pa), len(pa), info)
    print('补丁后 libdmshal_dolby.so', sha(pd), len(pd), info2)

if __name__ == '__main__':
    main()
