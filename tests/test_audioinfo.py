# 在 Linux（WSL）上测后台小程序：认人、固定命令、只交出公共存储里的音频文件。用法：python3 test_audioinfo.py 源码.c
import array, os, shutil, socket, subprocess, sys, tempfile, time
src = sys.argv[1]
w = tempfile.mkdtemp()
music = w + '/storage/'
os.makedirs(music); os.makedirs(w + '/private'); os.makedirs(w + '/app')
fake = w + '/dumpsys'
open(fake, 'w').write("""#!/bin/bash
case "$3" in
  media.audio_flinger) printf 'AF\\n'; head -c 300000 /dev/zero | tr '\\0' x ;;
  media.resource_manager) printf '    Pid: 1\\n        Name: c2.dolby.ac4.decoder\\n  Events logs (most recent at top):\\n secret\\n' ;;
  media.extractor) printf 'Available\\nRecent extractors, most recent first:\\n  12-03: MPEG4Extractor for mime NULL, source X(fd(/mnt/My Song, pid 9.m4a)), pid 3588: active\\n    track {mime: (char*) audio/eac3} : active\\n' ;;
  bluetooth_manager) printf 'private 11:22\\n a\\000b\\n  x mCodecConfig: {codecName:LDAC}\\n' ;;
  media.audio_policy) printf 'Other\\n Spatializer:\\n  mLevel: MULTICHANNEL\\n  Desired: WORLD_RELATIVE, Actual RELATIVE_WORLD\\n  CommandLog:\\n  secret\\n  SpatializerPoseController:\\n    autoRecenterWindowDuration: 6000.0000 ms\\n    autoRecenterRotationalThreshold: 0.183260 radians\\n   ReCenterHistory:\\n    12-06 13:29:13.117 recenter Head from calculate: head movement\\n    12-06 13:30:12.780 recenter Head from calculate: head movement\\n   SensorPoseProvider:\\n' ;;
  sensorservice) printf '0x01000002) Test Buds  | BT | type: android.sensor.head_tracker(37) | perm: n/a\\nTest Buds: last 2 events\\n\t 1 (ts=10.1, wall=12:00:00) 0.10, 0.20, 0.30, 0.00, 0.00, 0.00,\\n\t 2 (ts=10.2, wall=12:00:01) -0.15, -0.69, -2.95, 0.11, 0.12, 0.19,\\nOther\\n' ;;
  slow) sleep 30 ;;
esac
""")
app = w + '/app_process'
open(app, 'w').write('#!/bin/bash\necho "ok $CLASSPATH $*"\n')
os.chmod(fake, 0o755); os.chmod(app, 0o755)
name = 'dolby_test_%d' % os.getpid()
exe = w + '/audioinfo'
q = lambda k, v: '-D%s="%s"' % (k, v)
def build(out, data):
    subprocess.check_call(['gcc', '-O1', '-g', '-fsanitize=address,undefined', '-Wall', '-Wextra', '-Wno-unused-result', '-D_GNU_SOURCE', '-include', 'stddef.h', '-include', 'strings.h', q('SOCKET_NAME', name), q('APP_DATA', data),
                           q('DUMPSYS', fake), q('APP_PROCESS', app), q('MUSIC', music), src, '-o', out])
build(exe, w + '/app')
open(music + 'a.flac', 'wb').write(b'fLaC' + b'0' * 5000)
open(music + 'b.m4a', 'wb').write(b'\0\0\0\x18ftyp' + b'0' * 900)
open(music + 'c.txt', 'wb').write(b'text')
open(w + '/private/d.flac', 'wb').write(b'secret')
os.mkfifo(music + 'e.flac')
fs = [open(music + 'a.flac', 'rb', buffering=0), open(music + 'b.m4a', 'rb', buffering=0), open(music + 'c.txt', 'rb'), open(w + '/private/d.flac', 'rb'), os.fdopen(os.open(music + 'e.flac', os.O_RDONLY | os.O_NONBLOCK), 'rb')]
fs[0].read(1234)
env = dict(os.environ, media='0', mediaextractor='0', ASAN_OPTIONS='detect_leaks=0')
good = bad = 0
def ok(what, cond):
    global good, bad
    if cond: good += 1; print('通过 ', what)
    else: bad += 1; print('失败 ', what)
def start(x):
    p = subprocess.Popen([x, '/m/quiet.dex'], env=env)
    for _ in range(50):
        try:
            s = socket.socket(socket.AF_UNIX); s.connect('\0' + name); s.close(); return p
        except OSError: time.sleep(0.1)
    raise SystemExit('小程序没起来')
def ask(t, raw=False):
    s = socket.socket(socket.AF_UNIX); s.settimeout(12); s.connect('\0' + name)
    try: s.sendall(t if raw else (t + '\n').encode())
    except BrokenPipeError: pass
    if raw: s.shutdown(socket.SHUT_WR)
    out, fds = b'', []
    while True:
        try: d, anc, _, _ = s.recvmsg(65536, socket.CMSG_SPACE(16))
        except ConnectionResetError: break
        for l, ty, c in anc:
            a = array.array('i'); a.frombytes(c[:len(c) // 4 * 4]); fds += list(a)
        if not d: break
        out += d
    s.close()
    return out, fds
p = start(exe)
try:
    d, _ = ask('flinger'); ok('整份转储能传完', d.startswith(b'AF\n') and len(d) == 300003)
    ok('解码器：不带历史', ask('codecs')[0] == b'    Pid: 1\n        Name: c2.dolby.ac4.decoder\n  ')
    d = ask('extractor')[0].decode(); ok('拆文件：去掉文件名，保留进程号', 'Song' not in d and ', pid 3588: active' in d and 'audio/eac3' in d and d.startswith('mediaserver 0\n'))
    ok('蓝牙：只要编码那一行，前面夹着空字符也读得到', ask('bluetooth')[0] == b'mCodecConfig: {codecName:LDAC}\n')
    sp = ask('spatial')[0].decode(); ok('空间音频：提取 Spatializer 头与自动回正信息，不带日志', 'Desired: WORLD_RELATIVE' in sp and 'secret' not in sp and 'autoRecenterWindowDuration: 6000' in sp and 'LastRecenterHead: 12-06 13:30:12.780' in sp)
    hp = ask('headpose')[0].decode(); ok('头部姿态：提取最新一条头追事件', 'name=Test Buds\n' in hp and 'pose=10.200000 -0.1500 -0.6900 -2.9500' in hp)
    sb = ask('spatial_bridge')[0].decode(); ok('空间音频原生桥：通过 app_process 拉起 SpatialBridge', sb == 'ok /m/quiet.dex /system/bin org.lunaris.dolby.info.SpatialBridge\n')
    ok('关通知：固定命令', ask('quiet')[0].decode() == 'ok CLASSPATH_X'.replace('CLASSPATH_X', '/m/quiet.dex /system/bin org.lunaris.dolby.info.QuietChannel %d\n' % os.getuid()))
    ls = sorted(ask('files %d' % os.getpid())[0].decode().split('\n')[:-1])
    ok('列文件：只有公共存储里的两个音频文件', len(ls) == 2 and not any('flac' in l for l in ls))
    row = next(l.split() for l in ls if l.split()[1] == str(fs[0].fileno()))
    ok('列文件：大小和读到的位置', row[3:] == ['5004', '1234'])
    d, f = ask('open %d %s %s' % (os.getpid(), row[1], row[2]))
    ok('打开：交出一个只读文件', d == b'ok\n' and len(f) == 1 and os.pread(f[0], 4, 0) == b'fLaC')
    try: os.write(f[0], b'x'); w_ok = True
    except OSError: w_ok = False
    os.lseek(f[0], 3000, 0)
    ok('打开：不能写', not w_ok)
    ok('打开：不影响播放器读到的位置', fs[0].tell() == 1234)
    ok('打开：编号对不上就不给', ask('open %d %s 1' % (os.getpid(), row[1])) == (b'gone\n', []))
    for what, x in (('普通文件', fs[2]), ('应用私有的音频', fs[3]), ('管道', fs[4])):
        ok('打开：%s不给' % what, ask('open %d %d %d' % (os.getpid(), x.fileno(), os.fstat(x.fileno()).st_ino))[1] == [])
    for t in ('', 'x', 'flinger x', 'files', 'files -1', 'files 1 2', 'files 99999999', 'open 1 2', 'open 0 0 0', 'open -5 -5 5', 'open 1 2 3 4', 'flinger;id'):
        ok('乱问“%s”：不回答、不出错' % t, ask(t)[0] in (b'', b'gone\n'))
    ok('超长、没有换行：不回答', ask(b'A' * 5000, True)[0] == b'')
    ok('问完还活着', p.poll() is None and ask('codecs')[0] != b'')
finally: p.kill(); p.wait()
other = w + '/other'; build(other, '/proc/1')   # 属主是 root 的目录：当前用户不是它
if os.getuid() != 0:
    p = start(other)
    try: ok('不是杜比 App：一概不回答', ask('flinger')[0] == b'' and ask('files %d' % os.getpid())[0] == b'')
    finally: p.kill(); p.wait()
else:
    build(other, '/nonexistent'); p = start(other)
    try: ok('杜比 App 没装：一概不回答', ask('flinger')[0] == b'')
    finally: p.kill(); p.wait()
shutil.rmtree(w)
print('小程序合计：通过 %d，失败 %d' % (good, bad))
sys.exit(bad != 0)
