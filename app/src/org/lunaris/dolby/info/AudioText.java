package org.lunaris.dolby.info;

import java.util.ArrayList;
import java.util.List;

/** 把查到的信息排成通知里的文字。不依赖安卓类，可以在电脑上测试。 */
public final class AudioText {
    AudioText() {}

    /** 正在放的文件本身的信息；在线播放时没有。 */
    public static final class Source {
        public String kind;
        public int channels, rate, bits;
        public long bitrate;
        public boolean average;      // 码率是用文件大小除以时长算的
        public int objects;          // AC4 A-JOC 还原出的对象数（dac4 里写的）
        public boolean header;       // 这份信息是从文件头里读出来的（拆轨记录的没头， DRM 流的什么也读不到）
    }

    // 系统展开的通知最多 10 行，所以每一行都要尽量短；实在放不下时被截掉的是最后的“应用”
    public String title, summary;
    public List<String> lines = new ArrayList<>();

    /**
     * @param p       正在出声的那一路
     * @param codec   系统解码器名字，没有就是 null
     * @param src     文件信息，没有就是 null
     * @param device  设备名字
     * @param bt      蓝牙编码，没有就是 null
     * @param spat    空间音频标记：0 没开 1 开着没处理 2 耳机在处理 3 扬声器在处理
     * @param dolbyOn App 里的杜比开关
     * @param app     播放的应用名字
     */
    public static AudioText of(AudioDump.Playing p, String codec, Source src, String device, String bt, String spat, boolean dolbyOn, String app) {
        return of(p, codec, src, device, bt, spat, dolbyOn, app, null);
    }

    /** 老的单解码器写法：和通知走同一条合成路径。 */
    public static AudioText of(AudioDump.Playing p, String codec, Source src, String device, String bt, String spat, boolean dolbyOn, String app, String profile) {
        return of(p, PlaybackFormat.resolve(p.format, codec, src, null), device, bt, spat, dolbyOn, app, profile);
    }

    /** @param fmt 已经合成的格式结论 */
    public static AudioText of(AudioDump.Playing p, PlaybackFormat fmt, String device, String bt, String spat, boolean dolbyOn, String app, String profile) {
        AudioText t = new AudioText();
        String kind = fmt.kind;
        Source src = fmt.source;
        String by;
        if (fmt.decoder != null) {
            by = fmt.decoder.toLowerCase(java.util.Locale.ROOT).contains("dolby") ? "杜比解码器" : "系统解码器";
        } else if (AudioNames.compressed(p.format) != null) {
            by = p.threadType == 4 ? "硬件解码" : "直通，不在手机上解码";
        } else if (kind != null) {
            by = "解码器未知";
        } else {
            by = null;      // 原始编码未知，不断言是谁解的
        }
        String ch = AudioNames.channels(p.mask);
        int chN = AudioDump.channels(p.mask);

        // 标题：格式 · 声道 · 采样率
        List<String> head = new ArrayList<>();
        head.add(fmt.label());
        if (chN > 0) head.add(chN + " 声道");
        String hz = AudioNames.rate(src != null && src.rate > 0 ? src.rate : p.rate);
        boolean bitsKnown = src != null && src.bits > 0 && AudioNames.lossless(kind);
        if (bitsKnown && hz != null) head.add(src.bits + "bit/" + hz);
        else if (hz != null) head.add(hz);
        t.title = join(head, " · ");

        t.lines.add("设备：" + device + (bt != null ? "（" + bt + "）" : ""));
        t.lines.add("解码器：" + (kind != null && by != null ? kind + "（" + by + (fmt.inferred ? "，推断" : "") + "）" : by != null ? by : "原始编码未知"));

        StringBuilder c = new StringBuilder("声道：");
        // AC4 的 MP4 音轨头里声道数规定写 2，不代表内容（对象流也写 2），不显示
        boolean objs = src != null && src.objects > 0 && "AC4 A-JOC".equals(kind);
        // AC4_IMS=1：IMS 的双耳声放在 7.1.4 的前左右交给空间音频（模块设置），写成“2 → 7.1.4”
        boolean imsUp = "AC4 IMS".equals(kind) && chN > 2;
        if (objs) c.append(src.objects).append(" 对象 → ");
        else if (imsUp) c.append("2 → ");
        else if (src != null && src.channels > 0 && src.channels != chN && (kind == null || !kind.startsWith("AC4"))) c.append(src.channels).append(" → ");
        // 前面写了对象数时只写布局名（“7.1.4”），声道数标题里有，免得一行放不下
        if ((objs || imsUp) && ch != null && ch.indexOf('（') > 0 && ch.endsWith("）")) c.append(ch, ch.indexOf('（') + 1, ch.length() - 1);
        else c.append(ch != null ? ch : "未知");
        int out = AudioDump.channels(p.halMask);
        // 走空间音频的输出不等于被处理：双声道可能只是从那里经过，要看标记
        boolean spatial = p.threadType == 7 && (chN > 2 || "2".equals(spat) || "3".equals(spat));
        if (spatial) c.append(" → 空间音频 → ").append(out > 0 ? out : 2);
        else if (out > 0 && chN > out) c.append(" → 混成 ").append(out);
        t.lines.add(c.toString());

        String br = src != null ? AudioNames.kbps(src.bitrate) : null;
        if (br != null && src.average) br = "约 " + br;
        t.lines.add("码率：" + (br != null ? br : src == null ? "读不到（多为在线播放）" : "文件里没有写"));

        StringBuilder b = new StringBuilder("位深：");
        // 无损文件：文件 → 播放 → 输出；有损格式的文件没有位深，只写播放和输出
        String fb = bitsKnown ? src.bits + "bit" : null;
        String tb = AudioNames.bits(p.format), ob = AudioNames.bits(p.halFormat);
        String note = depthNote(bitsKnown ? src.bits : 0, p.format, p.halFormat);
        List<String> bl = new ArrayList<>();
        if (fb != null) bl.add(fb);
        if (tb != null && !tb.equals(fb) && !tb.equals(ob)) bl.add(fb == null ? "播放 " + tb : tb);
        if (ob != null) bl.add(bl.size() == 2 && !note.isEmpty() ? ob : "输出 " + ob);     // 三段又有说明时省掉“输出”，免得折行
        else if (tb != null && tb.equals(fb)) bl.add("播放 " + tb);
        b.append(bl.isEmpty() ? "未知" : join(bl, " → ")).append(note);
        t.lines.add(b.toString());

        StringBuilder r = new StringBuilder("采样率：");
        // 文件和播放的采样率不同不一定是重采样（HE-AAC 本来就会翻倍），只标系统转的那一步
        boolean three = src != null && src.rate > 0 && src.rate != p.rate;
        if (three) r.append(AudioNames.rate(src.rate)).append(" → ");
        r.append(p.rate > 0 ? AudioNames.rate(p.rate) : "未知");
        int last = p.threadRate > 0 ? p.threadRate : p.rate;
        if (last != p.rate) r.append(" → ").append(AudioNames.rate(last)).append(three ? "" : "（重采样）");
        if (p.hardRate > 0 && last > 0 && p.hardRate != last) r.append(" → 扬声器硬件 ").append(AudioNames.rate(p.hardRate));
        t.lines.add(r.toString());

        if (p.volumes) t.lines.add("音量：播放器" + (p.left == p.right ? db(p.left) : "左" + db(p.left) + "、右" + db(p.right)) + " · 系统" + (p.systemMuted ? "静音" : db(p.system)));

        String sp = null;
        if (spatial) sp = "处理中";
        else if (p.threadType == 7 || "1".equals(spat)) sp = "未处理";
        String path;
        switch (p.threadType) {
            case 0: path = "混音"; break;
            case 1: path = "直通"; break;
            case 4: path = "硬件解码"; break;
            case 5: path = "低延迟"; break;
            case 8: path = "比特直出"; break;
            default: path = null;
        }
        List<String> fx = new ArrayList<>();
        if (path != null) fx.add(path);
        if ((p.threadType == 1 || p.threadType == 8) && !p.dap && !p.oplus) fx.add("不经过杜比和系统音效");
        else {
            fx.add(!dolbyOn ? "杜比关" : p.dap ? (profile != null ? "杜比（" + profile + "）" : "杜比开") : "杜比未作用");
            if (sp != null && (path == null || p.threadType == 0)) fx.add("空间音频" + sp);   // 直通、硬件解码等不经过空间音频
            if (p.oplus) fx.add("OPLUS 音效");
        }
        t.lines.add("处理：" + join(fx, " · "));
        if (app != null) t.lines.add("应用：" + app);

        List<String> s = new ArrayList<>();
        s.add(device);
        if (br != null) s.add(br);
        String lastBits = ob != null ? ob : tb;
        if (lastBits != null) s.add("输出 " + lastBits);
        if (spatial) s.add("空间音频");
        t.summary = join(s, " · ");
        return t;
    }

    /** 这个 PCM 格式能装下多少位；浮点能准确装下 24 位。不是 PCM 返回 0。 */
    private static int depth(int format) {
        switch (format) {
            case 1: return 16;
            case 2: return 8;
            case 3: return 32;
            case 4: case 5: case 6: return 24;
            default: return 0;
        }
    }

    /**
     * 位深变化是丢了东西还是只补零。24 位以上之间的变化不说（硬件就是 24 位）。
     * 在线播放不知道原始位深，只说补零，不说无损：前面解码时可能已经截过。
     *
     * @param file 文件的位深，不知道是 0
     */
    private static String depthNote(int file, int format, int hal) {
        int play = depth(format), out = depth(hal);
        if (play == 0) return "";
        int kept = out > 0 ? Math.min(play, out) : play;
        int had = file > 0 ? file : play;
        if (kept < had && kept < 24) return "（丢 " + (had - kept) + " 位）";
        if (format != 5 && play < 24 && out > play) return file >= 8 ? "（补零无损）" : "（补零）";     // DSD 是 1 位，转成 PCM 不算无损
        return "";
    }

    private static String db(double v) {
        if (Double.isInfinite(v)) return "静音";
        String s = String.format(java.util.Locale.ROOT, "%.1f", Math.abs(v));
        if (s.endsWith(".0")) s = s.substring(0, s.length() - 2);
        return " " + (v < 0 && !s.equals("0") ? "−" : "") + s + " dB";
    }

    private static String join(List<String> l, String sep) {
        StringBuilder b = new StringBuilder();
        for (String s : l) { if (b.length() > 0) b.append(sep); b.append(s); }
        return b.toString();
    }
}
