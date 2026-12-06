"""在电脑上编译并运行 tests/java 里的测试（不碰手机）。用法：python tests/run_java.py [录下的 audio_flinger 文字 ...]
AudioInfoTest：音频信息通知的解析和文字；SceneFixTest：场景设置不再把出厂调音写成“关”；DeviceMemoryFixTest：按设备记忆音效。"""
import os, shutil, subprocess, sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
from build_app import ANDROID, KOTLIN, APP   # noqa: E402

OUT = ROOT / 'app/build/jtest'
JAVAC = ['javac', '-J-Dfile.encoding=UTF-8', '-J-Duser.language=en', '-encoding', 'UTF-8', '-source', '11', '-target', '11',
         '-proc:none', '-nowarn', '-Xlint:-options']


def javac(cp, dest, files):
    dest.mkdir(parents=True, exist_ok=True)
    r = subprocess.run(JAVAC + ['-cp', os.pathsep.join(map(str, cp)), '-d', str(dest)] + [str(f) for f in files])
    if r.returncode:
        sys.exit('编译失败')


def main():
    shutil.rmtree(OUT, ignore_errors=True)
    stubs, src, test = OUT / 'stubs', OUT / 'src', OUT / 'test'
    javac([ANDROID, KOTLIN], stubs, sorted((APP / 'stubs').rglob('*.java')))
    javac([ANDROID, KOTLIN, stubs], src, sorted((APP / 'src').rglob('*.java')))
    javac([ANDROID, KOTLIN, src, stubs], test, sorted((ROOT / 'tests/java').rglob('*.java')))
    cp = os.pathsep.join(map(str, [test, src, stubs, ANDROID, KOTLIN]))   # 测试用的假 DolbyAudioEffect 排在编译用的占位类前面
    bad = 0
    for cls, args in (('AudioInfoTest', sys.argv[1:]), ('org.lunaris.dolby.fix.SceneFixTest', []), ('org.lunaris.dolby.fix.DeviceMemoryFixTest', []), ('org.lunaris.dolby.headtrack.HeadTrackTest', [])):
        print('==', cls)
        bad |= subprocess.run(['java', '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-cp', cp, cls] + args).returncode
    sys.exit(bad)


if __name__ == '__main__':
    main()
