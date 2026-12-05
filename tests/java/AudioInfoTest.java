import org.lunaris.dolby.info.*;
import java.nio.file.*;
import java.util.*;

/** 用手机上录下的音频状态文字，检查解析和通知文字。用法见 tests/run.py。 */
public class AudioInfoTest {
    static int ok, bad;

    static void eq(String what, Object got, Object want) {
        if (Objects.equals(got, want)) ok++;
        else { bad++; System.out.println("不对  " + what + "：得到 " + got + "，应为 " + want); }
    }

    /** 一行大约有几个汉字宽，按真机截图估。 */
    static double width(String l) {
        double w = 0;
        for (char c : l.toCharArray()) w += c == ' ' ? 0.27 : c == '（' || c == '）' ? 0.6 : c == '→' ? 0.9 : c < 0x2000 ? 0.52 : 1;
        return w;
    }

    static String read(String f) throws Exception { return new String(Files.readAllBytes(Paths.get(f)), "UTF-8"); }

    /** 没有录音文件时用的小样本：字段和顺序与真机一致。 */
    static String thread(String name, int type, String kind, String rate, String hal, String mask, String dev, boolean dap, String... tracks) {
        StringBuilder b = new StringBuilder("Output thread 0xb4000079ce838900, name " + name + ", tid 4582, type " + type + " (" + kind + "):\n");
        b.append("  Standby: no\n  Sample rate: " + rate + " Hz\n  HAL format: " + hal + " (X)\n  Channel mask: " + mask + " (front)\n  Output devices: " + dev + " (Y)\n");
        if (dap) b.append("    1 effects:\n      - name: DAP\n");
        b.append("  Tracks of which are active\n");
        for (String t : tracks) b.append(t).append('\n');
        b.append("  Local log:\n   12-03 04:00:00 AT::add (0x1)     59    yes   20632/  10390     201      41 A  0x000 00000001 00000003  48000  3   1  2   -26\n");
        return b.toString();
    }

    static String track(int pid, int uid, String format, String mask, int rate, int usage, String vol) {
        return String.format("     59    yes   %d/ %d     201      41 A  0x000 %s %s  %d  3   %d  2   %s  0   0 ", pid, uid, format, mask, rate, usage, vol);
    }

    static AudioDump.Playing one(String dump) { return AudioDump.main(AudioDump.parse(dump)); }

    public static void main(String[] a) throws Exception {
        // 1. 12 声道 E-AC3 走空间音频
        AudioDump.Playing p = one(thread("AudioOut_5D", 7, "SPATIALIZER", "48000", "0x6", "0x00000003", "0x80", true, track(20632, 10390, "00000005", "0002D63F", 48000, 1, "-26")));
        eq("12 声道", AudioDump.channels(p.mask), 12);
        eq("12 声道写法", AudioNames.channels(p.mask), "12（7.1.4）");
        eq("空间音频线程", p.threadType, 7);
        eq("有杜比音效", p.dap, true);
        AudioText t = AudioText.of(p, "c2.dolby.eac3.decoder.eac3-joc", null, "蓝牙耳机", "LDAC 24bit/96kHz", "2", true, "播放器");
        eq("标题", t.title, "E-AC3 JOC · 12 声道 · 48kHz");
        eq("声道行", t.lines.get(2), "声道：12（7.1.4） → 空间音频 → 2");
        eq("码率行", t.lines.get(3), "码率：读不到（多为在线播放）");
        // 1b. 双声道 AC4 从空间音频的输出经过，但没被处理（真机 2026-12-03：标记 1，系统的活动数 0）
        p = one(thread("AudioOut_CD", 7, "SPATIALIZER", "192000", "0x6", "0x00000003", "0x80", false, track(29607, 10678, "00000001", "00000003", 48000, 1, "-1.5")));
        t = AudioText.of(p, "c2.dolby.ac4.decoder", null, "蓝牙耳机", "LHDC V5 24bit/192kHz", "1", true, "播放器");
        eq("没处理：声道行", t.lines.get(2), "声道：2（立体声）");
        eq("没处理：处理行", t.lines.get(6), "处理：杜比未作用 · 空间音频未处理");
        eq("没处理：摘要", t.summary, "蓝牙耳机 · 输出 24bit");
        t = AudioText.of(p, "c2.dolby.ac4.decoder", null, "蓝牙耳机", null, "2", true, "播放器");
        eq("双声道在处理：声道行", t.lines.get(2), "声道：2（立体声） → 空间音频 → 2");
        // 2. 本地 AC4：系统解码器 + 文件信息
        p = one(thread("AudioOut_25", 0, "MIXER", "48000", "0x6", "0x00000003", "0x2", true, track(20632, 10390, "00000001", "00000003", 48000, 1, "-26")));
        AudioText.Source s = new AudioText.Source();
        s.kind = "AC4"; s.channels = 2; s.rate = 48000; s.bitrate = 256000;
        t = AudioText.of(p, "c2.dolby.ac4.decoder", s, "手机扬声器", null, "0", true, "播放器");
        eq("AC4 标题", t.title, "AC4 · 2 声道 · 48kHz");
        eq("AC4 解码器", t.lines.get(1), "解码器：AC4（杜比解码器）");
        eq("AC4 码率", t.lines.get(3), "码率：256 kbps");
        eq("AC4 位深", t.lines.get(4), "位深：播放 16bit → 输出 24bit");
        eq("杜比开", t.lines.get(6), "处理：杜比开");
        // 3. 播放器自己解 FLAC，没有系统解码器
        s = new AudioText.Source();
        s.kind = "FLAC"; s.channels = 2; s.rate = 96000; s.bits = 24; s.bitrate = 2900000; s.average = true;
        p = one(thread("AudioOut_25", 0, "MIXER", "48000", "0x6", "0x00000003", "0x4000", true, track(20632, 10390, "00000005", "00000003", 96000, 1, "-26")));
        t = AudioText.of(p, null, s, "USB 设备", null, "0", false, null);
        eq("FLAC 标题", t.title, "FLAC · 2 声道 · 24bit/96kHz");
        eq("FLAC 解码器", t.lines.get(1), "解码器：FLAC（应用自己解码）");
        eq("FLAC 码率", t.lines.get(3), "码率：约 2900 kbps");
        eq("FLAC 位深", t.lines.get(4), "位深：24bit → 32位浮点 → 输出 24bit");
        eq("被转换", t.lines.get(5), "采样率：96kHz → 输出 48kHz（被转换）");
        eq("杜比关", t.lines.get(6), "处理：杜比关");
        // 4. 文件格式和在用的解码器对不上，就不采用
        t = AudioText.of(p, "c2.android.aac.decoder", s, "手机扬声器", null, "0", true, null);
        eq("对不上不采用", t.lines.get(3), "码率：读不到（多为在线播放）");
        // 5. 5.1 混成双声道，直通
        p = one(thread("AudioOut_2D", 0, "MIXER", "48000", "0x1", "0x00000003", "0x2", false, track(5, 6, "00000001", "0000003F", 48000, 1, "0")));
        t = AudioText.of(p, "c2.dolby.eac3.decoder.eac3", null, "手机扬声器", null, "0", true, null);
        eq("5.1 混成 2", t.lines.get(2), "声道：6（5.1） → 混成 2");
        eq("没作用", t.lines.get(6), "处理：杜比未作用");
        p = one(thread("AudioOut_3D", 1, "DIRECT", "48000", "0x9000000", "0x00000003", "0x400", false, track(5, 6, "09000000", "0000003F", 48000, 1, "0")));
        t = AudioText.of(p, null, null, "HDMI", null, "0", true, null);
        eq("直通 AC3", t.lines.get(1), "解码器：AC3（直通，不在手机上解码）");
        // 6. 通知声不算；停止后没有
        eq("提示音不算", one(thread("AudioOut_D", 0, "MIXER", "48000", "0x6", "0x3", "0x2", false, track(5, 6, "00000001", "00000003", 48000, 5, "0"))), null);
        eq("没在放", one(thread("AudioOut_D", 0, "MIXER", "48000", "0x6", "0x3", "0x2", false)), null);
        // 7. 同时两路：选没静音的、媒体用途的
        p = one(thread("AudioOut_D", 0, "MIXER", "48000", "0x6", "0x3", "0x2", false, track(7, 8, "00000001", "00000003", 48000, 1, "-inf"), track(5, 6, "00000001", "00000003", 44100, 1, "-3")));
        eq("选没静音的", p.pid, 5);
        // 8. 在用的解码器
        String rm = "  Processes:\n    Pid: 100\n      Client:\n        Name: c2.dolby.ac4.decoder\n    Pid: 200\n      Client:\n        Name: c2.android.aac.decoder\n        Name: c2.android.avc.decoder\n";
        eq("解码器 100", AudioDump.codecs(rm, 100), Arrays.asList("c2.dolby.ac4.decoder"));
        eq("解码器 200 不含视频", AudioDump.codecs(rm, 200), Arrays.asList("c2.android.aac.decoder"));
        // 9. 拆文件的记录（真机的写法）
        String ex = "mediaserver 3588\nRecent extractors, most recent first:\n"
            + "  12-03 12:37:10: OggExtractor for mime NULL, pid 3588: deleted\n    track {srte: (int32_t) 48000, mime: (char*) audio/vorbis, #chn: (int32_t) 2, brte: (int32_t) 224000} : deleted\n"
            + "  12-03 12:36:00: FLACExtractor for mime NULL, pid 3588: active\n    track {srte: (int32_t) 96000, mime: (char*) audio/flac, bits: (int32_t) 24, #chn: (int32_t) 2} : active\n";
        s = AudioDump.extractor(ex, 999);
        eq("拆文件", s.kind + s.rate + s.bits, "FLAC9600024");
        eq("拆文件没有别人的", AudioDump.extractor(ex.replace("3588: active", "77: active"), 999), null);
        // 10. 挑文件
        List<AudioFiles.Entry> n1 = AudioFiles.parse("100 20 5 1000 10\n100 21 6 2000 0\n"), n2 = AudioFiles.parse("100 20 5 1000 400\n100 21 6 2000 0\n");
        eq("两个都没动：不猜", AudioFiles.pick(n1, n1, null, 100), null);
        eq("在读的那个", AudioFiles.pick(n2, n1, null, 100).inode, 5L);
        eq("切歌后只有一个", AudioFiles.pick(AudioFiles.parse("100 21 6 2000 5\n"), n2, n2.get(0), 100).inode, 6L);
        eq("空", AudioFiles.pick(new ArrayList<>(), n1, null, 100), null);
        eq("格式不对的行忽略", AudioFiles.parse("x y z\n1 2 3 4\n").size(), 0);
        // 11. 蓝牙
        eq("蓝牙", AudioDump.bluetooth("mCodecConfig: {codecName:LDAC,mCodecType:4,mCodecPriority:1000000,mSampleRate:0x8(96000),mBitsPerSample:0x2(24),mChannelMode:0x2(STEREO)}"), "LDAC 24bit/96kHz");
        eq("蓝牙没连", AudioDump.bluetooth("nothing here"), null);
        // 11b. 展开的通知最多 10 行（真机截图量出每行约 18 个汉字宽）：各种长的情况都不能超
        String[] devs = {"OPPO Enco X3", "手机扬声器", "Sony WH-1000XM5 Headphones"};
        String[] bts = {"LHDC V5 24bit/192kHz", "AptX Adaptive 24bit/96kHz", null};
        int worst = 0;
        Map<String, Integer> longs = new TreeMap<>();
        for (int tt : new int[]{0, 1, 4, 5, 7, 8}) for (String mask : new String[]{"00000003", "0000003F", "0002D63F"}) for (String fmt : new String[]{"00000001", "00000005", "09000000"})
            for (String dv : devs) for (String bb : bts) for (String sp : new String[]{"0", "1", "2"}) for (String cd : new String[]{null, "c2.dolby.eac3.decoder.eac3", "c2.android.flac.decoder"}) for (int k = 0; k < 4; k++) {
                AudioText.Source q = null;
                if (k > 0) { q = new AudioText.Source(); q.kind = k == 1 ? "FLAC" : k == 2 ? "E-AC3 JOC" : "DSD"; q.channels = 6; q.rate = k == 3 ? 2822400 : 44100; q.bits = 24; q.bitrate = 9216000; q.average = true; }
                p = one(thread("AudioOut_D", tt, "X", "192000", "0x6", "0x3", "0x80", false, track(5, 6, fmt, mask, 48000, 1, "-1.5")));
                t = AudioText.of(p, cd, q, dv, bb, sp, true, "Salt Player");
                int n = 0;
                for (String l : t.lines) { int m = (int) Math.ceil(width(l) / 18.0); n += m; if (m > 1) longs.merge(l.replaceAll("（.*", "").replaceAll("[0-9]+", "#"), 1, Integer::sum); }
                if (n > worst) worst = n;
                if (n > 10) { eq("超过 10 行：" + t.lines, n, 10); }
            }
        eq("最长的情况不超过 10 行", worst <= 10, true);
        eq("截图里那行刚好一行", width("处理：杜比音效没作用到这路声音，空间") <= 18.0 && width("采样率：48kHz → 输出 192kHz（被转换）") <= 18.0, true);
        eq("截图里那行要两行", width("设备：OPPO Enco X3（LHDC V5 24bit/192kHz）") > 18.0, true);
        System.out.println("最多 " + worst + " 行，会折成两行的：" + longs.keySet());
        // 12. 录下的真机数据
        for (String f : a) {
            String d = read(f);
            List<AudioDump.Playing> l = AudioDump.parse(d);
            int yes = 0;
            for (String line : d.split("\n")) if (line.matches("^\\s+(?:\\S{1,2}\\s+)?\\d+\\s+yes\\s+\\d+/.*")) yes++;
            AudioDump.Playing m = AudioDump.main(l);
            System.out.println(f.replaceAll(".*[/\\\\]", "") + "：活动 " + l.size() + " 路（文件里标 yes 的共 " + yes + " 行），主 = " + (m == null ? "没有" : "线程类型 " + m.threadType + " 格式 " + m.format + " 声道 " + AudioNames.channels(m.mask) + " 采样率 " + m.rate + " 设备 0x" + Long.toHexString(m.devices) + " DAP " + m.dap));
        }
        System.out.println("通过 " + ok + "，失败 " + bad);
        System.exit(bad);
    }
}
