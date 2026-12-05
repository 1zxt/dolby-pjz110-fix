# 把补好的 libdmshal_dolby.so 里那段机器指令，和改系统播放器的那段，一条条执行，检查真正的成品。用法：python run_hook_dms.py
import glob, os, re, subprocess, tempfile
HERE = os.path.dirname(os.path.abspath(__file__))
LIB = os.path.join(HERE, 'out', 'libdmshal_dolby.so')


def _find_ndk_bin():
    if os.environ.get('NDK_BIN'):
        return os.environ['NDK_BIN']
    for env in ('ANDROID_NDK_HOME', 'ANDROID_NDK_ROOT'):
        if os.environ.get(env):
            found = sorted(glob.glob(os.path.join(os.environ[env], 'toolchains', 'llvm', 'prebuilt', '*', 'bin')))
            if found:
                return found[0]
    return 'F:/sdk/android/ndk/29.0.14206865/toolchains/llvm/prebuilt/windows-x86_64/bin'


BIN = _find_ndk_bin()
EXE = '.exe' if os.path.exists(os.path.join(BIN, 'llvm-objdump.exe')) else ''
START = 0xf280
NAME = b'debug.mio.dolby.spat\0'
END = START + open(os.path.join(HERE, 'out', 'hook_dms.bin'), 'rb').read().index(NAME)   # 后面是标记的名字
ORIG, CONNECT, ASK, PROP, HIDL, SKIP = 0x9250, 0xbafc, 0xc508, 0xf1f0, 0x140b0, 0x140b8


def load(raw_bytes, start):
    """反汇编一段字节。代码在节之外，所以先单独取出来"""
    code = {}
    with tempfile.TemporaryDirectory() as t:
        raw, elf = os.path.join(t, 'a.bin'), os.path.join(t, 'a.o')
        open(raw, 'wb').write(raw_bytes)
        subprocess.run([os.path.join(BIN, 'llvm-objcopy' + EXE), '-I', 'binary', '-O', 'elf64-littleaarch64',
                        '--rename-section=.data=.text,code', raw, elf], check=True)
        txt = subprocess.run([os.path.join(BIN, 'llvm-objdump' + EXE), '-d', '--no-show-raw-insn', '-M', 'no-aliases',
                              elf], capture_output=True, text=True, check=True).stdout
    for l in txt.splitlines():
        m = re.match(r'^\s+([0-9a-f]+):\s+(\S+)\s*(.*?)(?:\s*//.*)?$', l)
        if m:
            op, ar = m[2], re.sub(r'\s*<.*?>', '', m[3]).strip()
            if op in ('b', 'bl', 'cbz', 'cbnz', 'tbz', 'tbnz', 'adr', 'adrp') or op.startswith('b.'):   # 按从 0 开始反汇编的，目标换算成真实地址
                *h, t = ar.split(', ')
                base = start & ~0xfff if op == 'adrp' else start
                ar = ', '.join(h + [hex((int(t, 16) + base) & ((1 << 64) - 1))])
            code[start + int(m[1], 16)] = (op, ar)
    assert sorted(code) == list(range(start, start + len(raw_bytes), 4)), '有没认出来的指令'
    return code


CODE = load(open(LIB, 'rb').read()[START:END], START)
M64 = (1 << 64) - 1


def s64(v):
    return v - (1 << 64) if v >> 63 else v


def imm(t):
    return int(t.lstrip('#'), 0)


def shift(a, i):
    """取出像 lsl #16 这样的移位"""
    if len(a) <= i:
        return 'lsl', 0
    k, n = a[i].split()
    return k, imm(n)


class Cpu:
    def __init__(s, stubs, code=None, start=START):
        s.code, s.start = code or CODE, start
        s.x = [0xdead0000 + i for i in range(31)]
        s.sp = 0x7fff0000
        s.mem = {}
        s.stubs = stubs
        s.steps = 0
        s.N = s.Z = s.V = s.C = 0
        s.seen = set()

    def rd(s, a, n):
        return int.from_bytes(bytes(s.mem.get(a + i, 0) for i in range(n)), 'little')

    def wr(s, a, v, n):
        for i, b in enumerate((v & ((1 << 8 * n) - 1)).to_bytes(n, 'little')):
            s.mem[a + i] = b

    def g(s, r):
        if r in ('xzr', 'wzr'):
            return 0
        if r == 'sp':
            return s.sp
        v = s.x[int(r[1:])]
        return v if r[0] == 'x' else v & 0xffffffff

    def p(s, r, v):
        if r in ('xzr', 'wzr'):
            return
        if r == 'sp':
            s.sp = v & M64
        else:
            s.x[int(r[1:])] = v & (M64 if r[0] == 'x' else 0xffffffff)

    def addr(s, t):
        m = re.match(r'\[(\w+)(?:, (#-?\w+|x\d+)(?:, lsl #(\d+))?)?\]$', t)
        assert m, t
        a = s.g(m[1])
        if m[2]:
            a += imm(m[2]) if m[2][0] == '#' else s.g(m[2]) << int(m[3] or 0)
        return a & M64

    def cmp(s, a, b):
        r = (a - b) & M64
        s.N = r >> 63
        s.Z = int(r == 0)
        s.V = ((a ^ b) & (a ^ r)) >> 63
        s.C = int(a >= b)

    def cond(s, c):
        return {'eq': s.Z, 'ne': not s.Z, 'lt': s.N != s.V, 'gt': not s.Z and s.N == s.V, 'hs': s.C, 'lo': not s.C}[c]

    def run(s):
        s.x[30] = 0xEEEE
        pc = s.start
        while pc != 0xEEEE:
            s.steps += 1
            assert s.steps < 5000
            s.seen.add(pc)
            op, ar = s.code[pc]
            a = [t.strip() for t in re.split(r',\s*(?![^\[]*\])', ar)] if ar else []
            nx = pc + 4
            if op in ('sub', 'add', 'subs'):
                if a[2][0] == '#':
                    v = imm(a[2]) << shift(a, 3)[1]
                else:
                    k, n = shift(a, 3)
                    v = s.g(a[2]) << n if k == 'lsl' else s64(s.g(a[2])) >> n
                v &= M64
                if op == 'subs':
                    assert a[0] in ('xzr', 'wzr')
                    x = s.g(a[1])
                    if a[1][0] == 'w':      # 32 位比较：放到高位，结果一样
                        x, v = x << 32, (v & 0xffffffff) << 32
                    s.cmp(x, v)
                else:
                    s.p(a[0], s.g(a[1]) + (v if op == 'add' else -v))
            elif op == 'orr':
                s.p(a[0], s.g(a[1]) | s.g(a[2]))
            elif op == 'and':
                s.p(a[0], s.g(a[1]) & imm(a[2]))
            elif op in ('csel', 'csinc'):
                s.p(a[0], s.g(a[1]) if s.cond(a[3]) else s.g(a[2]) + (op == 'csinc'))
            elif op in ('tbz', 'tbnz'):
                if (s.g(a[0]) >> imm(a[1]) & 1 == 0) == (op == 'tbz'):
                    nx = imm(a[2])
            elif op == 'ldrb':
                s.p(a[0], s.rd(s.addr(a[1]), 1))
            elif op == 'asr':
                s.p(a[0], s64(s.g(a[1])) >> imm(a[2]))
            elif op in ('movz', 'movn', 'mov'):
                assert op != 'movn' and a[1][0] == '#'
                s.p(a[0], imm(a[1]) << shift(a, 2)[1])
            elif op == 'movk':
                k = shift(a, 2)[1]
                s.p(a[0], s.g(a[0]) & ~(0xffff << k) | imm(a[1]) << k)
            elif op in ('adr', 'adrp'):
                s.p(a[0], imm(a[1]))
            elif op in ('stp', 'ldp'):
                pre = a[2].endswith('!')
                q, w = s.addr(a[2].rstrip('!')), 8 if a[0][0] == 'x' else 4
                if pre:
                    s.sp = q
                for i in (0, 1):
                    if op == 'stp':
                        s.wr(q + i * w, s.g(a[i]), w)
                    else:
                        s.p(a[i], s.rd(q + i * w, w))
                if len(a) > 3:
                    s.sp += imm(a[3])
            elif op in ('str', 'stlr'):
                s.wr(s.addr(a[1]), s.g(a[0]), 8 if a[0][0] == 'x' else 4)
            elif op in ('ldr', 'ldar'):
                s.p(a[0], s.rd(s.addr(a[1]), 8 if a[0][0] == 'x' else 4))
            elif op in ('cbz', 'cbnz'):
                if (s.g(a[0]) == 0) == (op == 'cbz'):
                    nx = imm(a[1])
            elif op == 'b':
                nx = imm(a[0])
            elif op.startswith('b.'):
                if s.cond(op[2:]):
                    nx = imm(a[0])
            elif op == 'bl':
                assert s.sp % 16 == 0
                ret = s.stubs[imm(a[0])](s)
                for i in range(0, 19):      # 被调函数会弄脏这些寄存器
                    s.x[i] = 0xbad00000 + i
                s.x[0] = 0xbad0000000000000 | (ret & 0xffffffff) if ret is not None else 0xbad1
                s.x[30] = nx
                s.cmp(1, 2)
            elif op in ('nop', 'hint'):
                pass
            elif op == 'ret':
                nx = s.x[30]
            else:
                raise SystemExit('没实现的指令 ' + op + ' ' + ar)
            pc = nx


SHARE = [0x53504b4d, 0x53504b50, 0x41444556, 0x43484354, 0x4441504f, 0x4445414d, 0x41504d4f, 0x53504141]
fails = total = 0
covered = set()


def case(name, keys, aidl, want, want_ret=0, aidl_ret=0, dev=0x80, ask_ret=0, hal=0x7000, pre=None, conn=None, ask=None, post=None, prop='', typ=6, maxch=-1, cfg=0x6000, owner=0x500, asked=None):
    global fails, total
    log = []
    KV, OV, KB, OB = 0x1000, 0x1100, 0x2000, 0x3000

    def orig(c):
        assert (c.x[0], c.x[1], c.x[2]) == (0x500, KV, OV)
        log.append('orig')
        for i, v in enumerate(aidl):
            c.wr(OB + 8 * i, v, 8)
        c.wr(OV + 8, OB + 8 * len(aidl), 8)
        return aidl_ret

    def connect(c):
        log.append('conn')
        r = c.x[8]
        assert c.sp <= r and r + 16 <= c.sp + 0x20, '返回值写到了不该写的地方'
        c.wr(r, hal, 8)
        c.wr(r + 8, 0x7100 if hal else 0, 8)

    def askf(c):
        log.append('ask')
        assert c.x[1] & 0xffffffff == 0x41444556 and c.sp <= c.x[2] and c.x[2] + 8 <= c.sp + 0x20
        assert c.x[0] == (pre or {}).get('hidl', hal)
        if ask_ret == 0:
            c.wr(c.x[2], dev, 8)
        return ask_ret

    def propf(c):
        log.append('prop')
        assert bytes(c.mem.get(c.x[0] + i, 0) for i in range(len(NAME))) == NAME and c.sp <= c.x[1] and c.x[1] + 92 <= c.x[29]
        for i, b in enumerate(prop.encode() + b'\0'):
            c.wr(c.x[1] + i, b, 1)
        return len(prop)

    c = Cpu({ORIG: orig, CONNECT: connect, ASK: askf, PROP: propf})
    for i, b in enumerate(open(LIB, 'rb').read()[END:END + len(NAME)]):
        c.wr(END + i, b, 1)
    c.wr(0x6000 + 0x88, owner, 8)
    c.wr(0x6000 + 0x70, typ, 4)
    c.wr(0x6000 + 0x14, maxch, 4)
    c.wr(KV, KB, 8)
    c.wr(KV + 8, KB + 4 * len(keys), 8)
    for i, k in enumerate(keys):
        c.wr(KB + 4 * i, k, 4)
    c.wr(OV, OB, 8)
    c.wr(OV + 8, OB, 8)
    if pre:
        c.wr(HIDL, pre.get('hidl', 0), 8)
        c.wr(SKIP, pre.get('skip', 0), 4)
    c.x[0], c.x[1], c.x[2], c.x[19] = 0x500, KV, OV, cfg
    keep = {i: c.x[i] for i in range(19, 30)}
    sp = c.sp
    c.run()
    covered.update(c.seen)
    got = [c.rd(OB + 8 * i, 8) for i in range(len(aidl))]
    good = got == [w & M64 for w in want] and c.x[0] & 0xffffffff == want_ret & 0xffffffff
    good = good and c.sp == sp and all(c.x[i] == v for i, v in keep.items()) and log.count('orig') == 1
    if conn is not None:
        good = good and log.count('conn') == conn
    if ask is not None:
        good = good and log.count('ask') == ask
    if asked is not None:
        good = good and log.count('prop') == asked
    if post:
        good = good and c.rd(HIDL, 8) == post[0] and c.rd(SKIP, 4) == post[1]
    total += 1
    fails += not good
    print('通过' if good else '失败', name, '' if good else (got, log, hex(c.x[0])))


A = [11, 12, 2, 14, 15, 16, 17, 18]


def sw(d):
    return A[:2] + [d] + A[3:]


for d in (0x2, 0x8, 0x80, 0x400, 0x4000, 0x8000):
    case('设备换成 0x%x' % d, SHARE, A, sw(d), dev=d, conn=1, ask=1, post=(0x7000, 0))
for d in (0, M64, 0x82, 1, 0x100000080, 0x40000000, 0x3ff, 0x401, 0x8001, 1 << 63):
    case('不认识的 0x%x 不采用' % d, SHARE, A, A, dev=d)
case('已连着就不再连', SHARE, A, sw(0x80), pre=dict(hidl=0x7abc), conn=0, ask=1, post=(0x7abc, 0))
case('AC4 启动数据前一半原样', [0x42425f48], [0x1122334455667788], [0x1122334455667788], conn=0, ask=0)
case('AC4 启动数据后一半原样', [0x42425f4c], [M64 - 1], [M64 - 1], conn=0, ask=0)
case('没问设备不碰 HIDL', [0x53504b4d, 0x43484354], [5, 6], [5, 6], conn=0, ask=0)
case('空问题', [], [], [], conn=0, ask=0)
case('AIDL 出错原样返回', SHARE, A, A, want_ret=-19, aidl_ret=-19, conn=0, ask=0)
case('答案个数不对不改', SHARE, A[:5], A[:5], conn=0, ask=0)
case('连不上就保持原样并等待', SHARE, A, A, hal=0, conn=1, ask=0, post=(0, 500))
case('等待中不重连', SHARE, A, A, pre=dict(skip=3), conn=0, ask=0, post=(0, 2))
case('服务断开用原答案', SHARE, A, A, pre=dict(hidl=0x7abc), ask_ret=0x80000002, conn=0, ask=1, post=(0, 500))


def sp(d, mono):
    return [mono, A[1], d] + A[3:]


for t, m, k in ((6, -1, 'AC4'), (1, -1, 'E-AC3 双声道'), (1, 2, 'E-AC3 要 2 声道')):
    for st, dev, d, mono in (('', 2, 2, 11), ('0', 2, 2, 11), ('2', 2, 2, 1), ('2', 0x80, 2, 1), ('3', 2, 2, 1), ('1', 2, 0x80, 11),
                             ('1', 0x80, 0x80, 11), ('1', 0x4000, 0x4000, 11), ('2', 0x400, 0x400, 11), ('2', 0x8000, 0x8000, 11),
                             ('4', 2, 2, 11), ('/', 2, 2, 11), ('22', 2, 2, 11)):
        case('%s 标记[%s] 设备 0x%x' % (k, st, dev), SHARE, A, sp(d, mono), dev=dev, prop=st, typ=t, maxch=m, asked=1)
for t, m in ((1, 6), (1, 8), (1, 12), (5, 12), (5, -1), (3, -1), (0, -1), (-1, -1), (7, 2)):
    case('类型 %d 最多 %d 声道：不动' % (t, m), SHARE, A, sp(2, 11), dev=2, prop='2', typ=t, maxch=m, asked=0)
case('没有解码器设置', SHARE, A, sp(2, 11), dev=2, prop='2', cfg=0, asked=0)
case('解码器设置没对齐', SHARE, A, sp(2, 11), dev=2, prop='2', cfg=0x6004, asked=0)
case('解码器设置对不上', SHARE, A, sp(2, 11), dev=2, prop='2', owner=0x501, asked=0)
case('没问单声道', [0x41444556, 0x43484354], [2, 9], [0x80, 9], prop='2', asked=0)
case('没问单声道，连不上', [0x41444556, 0x43484354], [2, 9], [2, 9], hal=0, prop='2', asked=0, post=(0, 500))
case('没问单声道，等待重连', [0x41444556, 0x43484354], [2, 9], [2, 9], pre=dict(skip=3), prop='2', asked=0, post=(0, 2))
case('没问单声道，服务断开', [0x41444556, 0x43484354], [2, 9], [2, 9], pre=dict(hidl=0x7abc), ask_ret=1, prop='2', asked=0, post=(0, 500))
case('问的顺序不同', [0x53504b4d, 0x41444556], [5, 2], [1, 2], prop='2', asked=1)
case('连不上 HIDL 也处理空间音频', SHARE, A, sp(2, 1), hal=0, prop='2', post=(0, 500))
case('等待重连时也处理', SHARE, A, sp(2, 1), pre=dict(skip=3), prop='2', post=(0, 2))
case('服务断开时也处理', SHARE, A, sp(2, 1), pre=dict(hidl=0x7abc), ask_ret=1, prop='2', post=(0, 500))
miss = [hex(a) for a in sorted(set(CODE) - covered)]

# ---------- 系统播放器那段 ----------
NB = open(os.path.join(HERE, 'out', 'nuplayer.bin'), 'rb').read()
NS, GETINT = 0x17e580, 0x17c650
NCODE = load(NB[:NB.index(NAME)], NS)
nseen = set()
for val in (-1, 0, 1, 2, 3, 4, 0x7fffffff):
    for flag in (0, 1):
        def getint(c):
            assert bytes(c.mem.get(c.x[0] + i, 0) for i in range(len(NAME))) == NAME and c.x[1] & 0xffffffff == 0
            return val
        c = Cpu({GETINT: getint}, NCODE, NS)
        for i, b in enumerate(NB):
            c.wr(NS + i, b, 1)
        c.x[27] = 0x9000
        c.wr(0x9000 + 0x241, flag, 1)
        keep, spv = {i: c.x[i] for i in range(19, 30)}, c.sp
        c.run()
        nseen |= c.seen
        good = c.x[8] == (1 if val in (1, 2) else flag) and c.sp == spv and all(c.x[i] == v for i, v in keep.items())
        total += 1
        fails += not good
        print('通过' if good else '失败', '播放器：标记 %d，原来的通知 %d' % (val, flag))
miss += [hex(a) for a in sorted(set(NCODE) - nseen)]
print('合计：', total, '项，失败', fails, '；指令共', len(CODE) + len(NCODE), '条，没跑到的', miss)
raise SystemExit(fails != 0)
