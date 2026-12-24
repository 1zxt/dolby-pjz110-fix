# 本地编译出来的 APK 自检：不连手机。
# 用法：python3 verify_app.py [app/out/LunarisDolby.apk]
import hashlib, os, struct, subprocess, sys, zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
APK = sys.argv[1] if len(sys.argv) > 1 else os.path.join(HERE, 'app', 'out', 'LunarisDolby.apk')
BT = os.environ.get('BUILD_TOOLS', '/root/workspace/tools/sdk/build-tools/37.0.0')
JAVA = os.environ.get('JAVA', 'java')
sha = lambda b: hashlib.sha256(b).hexdigest()
fails = []
def check(name, ok, detail=''):
    print(('通过 ' if ok else '失败 ') + name + ('' if ok else '  ' + str(detail)))
    if not ok:
        fails.append(name)

raw = open(APK, 'rb').read()
z = zipfile.ZipFile(APK)
print('APK', os.path.basename(APK), len(raw), '字节', sha(raw))
check('压缩包完整', z.testzip() is None, z.testzip())
names = set(z.namelist())
for d in ('classes.dex', 'classes2.dex', 'classes3.dex', 'classes4.dex'):
    check('有 ' + d, d in names)
check('没有多余的 classes5.dex', 'classes5.dex' not in names)
check('没有 v1 签名残留', not any(n.startswith('META-INF/') and n.endswith(('.RSA', '.SF', '.DSA', '.EC')) for n in names))

# 补丁类/调用点
dex = b''.join(z.read(n) for n in names if n.startswith('classes') and n.endswith('.dex'))
for s in (b'AudioInfoRow', b'HeadTrackNav', b'SceneFix', b'DeviceMemoryFix', b'Ac4SettingsRow',
          b'CarouselSync', b'DefaultProfileRow', b'AppProfileSource', b'SpatialBridge'):
    check('dex 含 ' + s.decode(), s in dex)
q = open(os.path.join(HERE, 'app', 'out', 'quiet.dex'), 'rb').read()
check('quiet.dex 含 QuietChannel / SpatialBridge', b'QuietChannel' in q and b'SpatialBridge' in q)

# 清单版本
man = z.read('AndroidManifest.xml')
new_n = 'AlphaDroid-port-3.1.3-20261221'
old_ns = ('AlphaDroid-port-3.1.3-20260818', 'AlphaDroid-port-3.1.3-20261208')
fmt = [e for e in ('utf-8', 'utf-16le')
       if any(s.encode(e) in bytes(man) for s in old_ns) or new_n.encode(e) in bytes(man)]
check('版本名已换', bool(fmt) and all(new_n.encode(e) in bytes(man) for e in fmt), fmt)
check('没有旧版本名', not any(s.encode(e) in bytes(man) for s in old_ns for e in fmt), fmt)
# versionCode：二进制清单里资源号 0x0101021b
hs = struct.unpack_from('<H', bytes(man), 2)[0]
p, ids, code = hs, [], None
while p < len(man):
    t, h, size = struct.unpack_from('<HHI', bytes(man), p)
    if t == 0x0180:
        ids = list(struct.unpack_from('<%dI' % ((size - h) // 4), bytes(man), p + h))
    elif t == 0x0102 and code is None:
        astart, asize, acount = struct.unpack_from('<HHH', bytes(man), p + h + 8)
        for k in range(acount):
            q2 = p + h + astart + k * asize
            nm = struct.unpack_from('<I', bytes(man), q2 + 4)[0]
            if nm < len(ids) and ids[nm] == 0x0101021b:
                code = struct.unpack_from('<I', bytes(man), q2 + 16)[0]
    p += size
check('versionCode = 30', code == 30, code)

# 对齐：resources.arsc 必须不压缩且 4 字节对齐
zi = z.getinfo('resources.arsc')
nl, el = struct.unpack_from('<HH', raw, zi.header_offset + 26)
data_off = zi.header_offset + 30 + nl + el
check('resources.arsc 不压缩', zi.compress_type == 0, zi.compress_type)
check('resources.arsc 4 字节对齐', data_off % 4 == 0, data_off % 4)

# 签名
r = subprocess.run([JAVA, '-jar', os.path.join(BT, 'lib', 'apksigner.jar'), 'verify', '--min-sdk-version', '35',
                    '--print-certs', APK], capture_output=True, text=True)
check('apksigner 校验通过', r.returncode == 0, r.stdout + r.stderr)
print('   ' + '\n   '.join([l for l in (r.stdout or '').splitlines() if 'Signer' in l or 'DN' in l][:4]))

# 与 record 一致
if os.path.exists(os.path.join(HERE, 'app', 'out', 'sha256.txt')):
    want = dict(reversed(l.split()) for l in open(os.path.join(HERE, 'app', 'out', 'sha256.txt')).read().splitlines())
    check('sha256.txt 记录一致', want.get('LunarisDolby.apk') == sha(raw), want.get('LunarisDolby.apk'))

print()
print('失败 %d 项' % len(fails), fails if fails else '')
sys.exit(1 if fails else 0)
