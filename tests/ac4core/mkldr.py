# 给 ac4core（手机上直接调杜比 AC4 核心的测试程序）准备“装载表”：
#   python -I mkldr.py <解码库.so> <输出.ldr> [--check <llvm-readelf>]
# 电脑上把库里的重定位（安卓压缩格式 APS2、RELR、PLT）全部解开，连同导出函数地址、
# 外层 ac4dec_wrapper_open 填的默认参数，写成一个简单的二进制文件；手机上的程序照着它把库装进内存，
# 不走系统的动态链接器（库依赖的 libcodec2 等系统库版本对不上也没关系，构造函数也不跑）。
# 只读解码库，不改它。--check 时用 llvm-readelf 的输出逐条核对解出来的重定位。
import hashlib
import struct
import subprocess
import sys

R_ABS64, R_GLOB_DAT, R_JUMP_SLOT, R_RELATIVE = 257, 1025, 1026, 1027
T_RELR = 0xFFFF  # 自定的：*P += 装载基址

# 外层 ac4dec_wrapper_open 从这些地址读默认值（反汇编得到）。键是库的 sha256 前 16 位。
TABLES = {
    # 一加原库（我们模块用的核心）
    '356ed05e': dict(q=0x348d0, dap=0x348d8, t38=0x358b0, t78=0x34c40, t88=0x350a0, t98=0x34968, t108=0x34850),
    # 索尼 Xperia 1 V（安卓 14 那版）
    'sony1v_a14': dict(q=0x36f00, dap=0x36ea8, t38=0x375b0, t78=0x381d0, t88=0x37230, t98=0x37080, t108=0x36e28),
}


class Elf:
    def __init__(self, data):
        self.d = data
        assert data[:4] == b'\x7fELF' and data[4] == 2 and data[5] == 1, '不是 64 位小端 ELF'
        (self.phoff, self.shoff) = struct.unpack_from('<QQ', data, 0x20)
        (self.phentsize, self.phnum, self.shentsize, self.shnum, self.shstrndx) = struct.unpack_from('<HHHHH', data, 0x36)
        self.ph = [struct.unpack_from('<IIQQQQQQ', data, self.phoff + i * self.phentsize) for i in range(self.phnum)]
        self.sh = [struct.unpack_from('<IIQQQQIIQQ', data, self.shoff + i * self.shentsize) for i in range(self.shnum)]
        shstr = self.sh[self.shstrndx]
        self.secs = {}
        for s in self.sh:
            name = self.cstr(shstr[4] + s[0])
            self.secs[name] = s
        self.dyn = {}
        for p in self.ph:
            if p[0] == 2:  # PT_DYNAMIC
                off = p[2]
                while True:
                    tag, val = struct.unpack_from('<qQ', data, off)
                    off += 16
                    if tag == 0:
                        break
                    self.dyn.setdefault(tag, val)
        dynsym, dynstr = self.secs['.dynsym'], self.secs['.dynstr']
        self.syms = []
        for i in range(dynsym[5] // 24):
            name, info, other, shndx, value, size = struct.unpack_from('<IBBHQQ', data, dynsym[4] + i * 24)
            self.syms.append((self.cstr(dynstr[4] + name), info, shndx, value, size))

    def cstr(self, off):
        return self.d[off:self.d.index(b'\0', off)].decode()

    def off(self, va):
        for p in self.ph:
            if p[0] == 1 and p[3] <= va < p[3] + p[5]:
                return p[2] + va - p[3]
        raise ValueError('地址不在文件里：%#x' % va)

    def read(self, va, n):
        o = self.off(va)
        return self.d[o:o + n]

    def writable(self, va):
        return any(p[0] == 1 and (p[1] & 2) and p[3] <= va < p[3] + p[6] for p in self.ph)


def sleb(d, i):
    r = sh = 0
    while True:
        b = d[i]
        i += 1
        r |= (b & 0x7f) << sh
        sh += 7
        if not b & 0x80:
            if b & 0x40:
                r -= 1 << sh
            return r, i


def aps2(d):
    """安卓压缩重定位（bionic packed_reloc_iterator 的格式）"""
    assert d[:4] == b'APS2', '不是 APS2'
    i = 4
    count, i = sleb(d, i)
    offset, i = sleb(d, i)
    info = addend = 0
    out = []
    while len(out) < count:
        gsize, i = sleb(d, i)
        flags, i = sleb(d, i)
        if flags & 2:
            delta, i = sleb(d, i)
        if flags & 1:
            info, i = sleb(d, i)
        if flags & 8 and flags & 4:
            v, i = sleb(d, i)
            addend += v
        elif not flags & 8:
            addend = 0
        for _ in range(gsize):
            if flags & 2:
                offset += delta
            else:
                v, i = sleb(d, i)
                offset += v
            if not flags & 1:
                info, i = sleb(d, i)
            if flags & 8 and not flags & 4:
                v, i = sleb(d, i)
                addend += v
            out.append((offset & (2 ** 64 - 1), info & (2 ** 64 - 1), addend))
    return out


def relr(d):
    out = []
    where = 0
    for (e,) in struct.iter_unpack('<Q', d):
        if not e & 1:
            out.append(e)
            where = e + 8
        else:
            for k in range(63):
                if (e >> (k + 1)) & 1:
                    out.append(where + k * 8)
            where += 63 * 8
    return out


def relocs(e):
    rel = []
    dy = e.dyn
    if 0x60000011 in dy:  # DT_ANDROID_RELA
        rel += aps2(e.read(dy[0x60000011], dy[0x60000012]))
    if 7 in dy:  # DT_RELA
        rel += [struct.unpack_from('<QQq', e.read(dy[7], dy[8]), k) for k in range(0, dy[8], 24)]
    if 0x17 in dy:  # DT_JMPREL
        rel += [struct.unpack_from('<QQq', e.read(dy[0x17], dy[2]), k) for k in range(0, dy[2], 24)]
    rr = []
    for tag, sz in ((0x6fffe000, 0x6fffe001), (0x24, 0x23)):  # DT_ANDROID_RELR / DT_RELR
        if tag in dy:
            rr += relr(e.read(dy[tag], dy[sz]))
    return rel, rr


def defaults(e, t):
    """照 ac4dec_wrapper_open 的写法拼出 0x120 字节的外层结构和 0x20 字节的查询结构"""
    b = bytearray(0x120)
    struct.pack_into('<I', b, 0x28, 1)
    struct.pack_into('<Q', b, 0x30, 1000000)
    b[0x38:0x48] = e.read(t['t38'], 16)
    struct.pack_into('<I', b, 0x74, 0xffff)
    b[0x78:0x88] = e.read(t['t78'], 16)
    b[0x88:0x98] = e.read(t['t88'], 16)
    b[0x98:0xa0] = e.read(t['t98'], 8)
    b[0xa0:0xa8] = e.read(t['dap'], 8)
    struct.pack_into('<Q', b, 0xb0, 0x4000)
    struct.pack_into('<I', b, 0xfc, 1)  # 一加客户端用 {4, 2} 打开：走分帧器
    struct.pack_into('<I', b, 0x100, 1)
    b[0x108:0x110] = e.read(t['t108'], 8)
    struct.pack_into('<I', b, 0x110, 2)
    q = bytearray(0x20)
    q[0:8] = e.read(t['q'], 8)
    struct.pack_into('<I', q, 8, 1)
    struct.pack_into('<Q', q, 0x10, 1000000)
    struct.pack_into('<I', q, 0x18, 1)
    return bytes(b), bytes(q)


def check(e, path, rel, rr, readelf):
    """拿 llvm-readelf 的解码结果逐条比"""
    txt = subprocess.run([readelf, '-r', path], capture_output=True, text=True, check=True).stdout
    want = []
    relr_n = 0
    sec = None
    for ln in txt.splitlines():
        if ln.startswith('Relocation section'):
            sec = 'relr' if '.relr' in ln else 'rela'
            continue
        f = ln.split()
        if not f:
            continue
        if sec == 'rela' and len(f) >= 3 and f[2].startswith('R_AARCH64'):
            want.append((int(f[0], 16), f[2]))
        elif sec == 'relr':
            if f[0].endswith(':') and len(f) >= 3:
                relr_n += 1
            elif len(f) == 1:
                relr_n += 1
    names = {R_ABS64: 'R_AARCH64_ABS64', R_GLOB_DAT: 'R_AARCH64_GLOB_DAT', R_JUMP_SLOT: 'R_AARCH64_JUMP_SLOT',
             R_RELATIVE: 'R_AARCH64_RELATIVE'}
    got = [(o, names.get(i & 0xffffffff, str(i & 0xffffffff))) for o, i, a in rel]
    ok = sorted(got) == sorted(want)
    print('核对：重定位 %d 条（readelf %d 条）%s；RELR %d 个地址（readelf 列出 %d 行，含表头 1 行）' %
          (len(got), len(want), '一致' if ok else '不一致', len(rr), relr_n))
    if not ok:
        print('  不一致的前几条：', sorted(set(got) ^ set(want))[:5])
        sys.exit(1)


def main():
    sys.stdout.reconfigure(encoding='utf-8')
    a = sys.argv[1:]
    if len(a) < 2:
        sys.exit('用法见文件开头')
    data = open(a[0], 'rb').read()
    e = Elf(data)
    sha = hashlib.sha256(data).hexdigest()
    key = sha[:8]
    t = TABLES.get(key)
    if t is None:
        for k, v in TABLES.items():
            if k in a[0]:
                t = v
    if t is None:
        sys.exit('不认识这个库（sha %s…），先在 TABLES 里填外层默认值的地址' % sha[:16])
    rel, rr = relocs(e)
    if '--check' in a:
        check(e, a[0], rel, rr, a[a.index('--check') + 1])

    names, nidx, out = [], {}, []
    types = {}
    for off, info, add in rel:
        typ, si = info & 0xffffffff, info >> 32
        types[typ] = types.get(typ, 0) + 1
        if typ not in (R_ABS64, R_GLOB_DAT, R_JUMP_SLOT, R_RELATIVE):
            sys.exit('有不支持的重定位类型 %d（在 %#x）' % (typ, off))
        if not e.writable(off):
            sys.exit('重定位落在不可写的段里（%#x），不支持' % off)
        name_i, val = -1, 0
        if typ != R_RELATIVE:
            nm, inf, shndx, value, size = e.syms[si]
            if shndx != 0:
                val = value  # 库自己定义的，装载时加基址
                name_i = -2
            else:
                bind, styp = inf >> 4, inf & 0xf
                kind = (1 if styp == 1 else 0) | (2 if bind == 2 else 0)  # 1=数据 2=弱引用
                if nm not in nidx:
                    nidx[nm] = len(names)
                    names.append((nm, kind))
                name_i = nidx[nm]
        out.append(struct.pack('<QIiQq', off, typ, name_i, val, add))
    for off in rr:
        if not e.writable(off):
            sys.exit('RELR 落在不可写的段里（%#x）' % off)
        out.append(struct.pack('<QIiQq', off, T_RELR, -1, 0, 0))
    exports = [(nm, value) for nm, inf, shndx, value, size in e.syms
               if shndx != 0 and (nm.startswith('dlb_ac4dec_v2_') or nm.startswith('ac4framer_')
                                  or nm == 'ZGxiX3NlY19yZWdpc3Rlcl9ibG9iCg')]  # base64 的 dlb_sec_register_blob
    base, q = defaults(e, t)

    blob = bytearray(b'AC4L' + struct.pack('<IIII', 1, len(names), len(out), len(exports)))
    blob += base + q
    for nm, kind in names:
        s = nm.encode()
        blob += struct.pack('<BH', kind, len(s)) + s
    for r in out:
        blob += r
    for nm, value in exports:
        s = nm.encode()
        blob += struct.pack('<H', len(s)) + s + struct.pack('<Q', value)
    open(a[1], 'wb').write(blob)
    print('库 sha %s…：重定位 %d 条 + RELR %d 个，外部符号 %d 个，导出 %d 个，类型 %s' %
          (sha[:16], len(rel), len(rr), len(names), len(exports), types))
    print('外层默认：查询 %s；外层结构 0x38:%s 0x78:%s 0x88:%s 0x98:%s 0xa0:%s 0x108:%s' % (
        q[:8].hex(), base[0x38:0x48].hex(), base[0x78:0x88].hex(), base[0x88:0x98].hex(),
        base[0x98:0xa0].hex(), base[0xa0:0xa8].hex(), base[0x108:0x110].hex()))


main()
