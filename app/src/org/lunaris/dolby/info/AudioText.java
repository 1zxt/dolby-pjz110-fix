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
    }

    // 系统展开的通知最多 10 行，所以每一行都要尽量短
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
        AudioText t = new AudioText();
        String hard = AudioNames.compressed(p.format);
        String used = codec != null ? AudioNames.codecKind(codec) : hard;
        // 文件格式和实际在用的解码器对不上，说明读到的不是正在放的文件
        if (src != null && used != null && !same(used, src.kind)) src = null;
        String kind, by;
        if (codec != null) {
            kind = AudioNames.codecKind(codec);
            if (src != null && "E-AC3".equals(kind) && "E-AC3 JOC".equals(src.kind)) kind = src.kind;
            by = codec.contains("dolby") ? "杜比解码器" : "系统解码器";
        } else if (hard != null) {
            kind = hard;
            by = p.threadType == 4 ? "硬件解码" : "直通，不在手机上解码";
        } else if (src != null && src.kind != null) {
            kind = src.kind;
            by = "应用自己解码";
        } else {
            kind = null;
            by = "应用自己解码，读不到原格式";
        }
        String ch = AudioNames.channels(p.mask);
        int chN = AudioDump.channels(p.mask);

        // 标题：格式 · 声道 · 采样率
        List<String> head = new ArrayList<>();
        head.add(kind != null ? kind : "PCM");
        if (chN > 0) head.add(chN + " 声道");
        String hz = AudioNames.rate(src != null && src.rate > 0 ? src.rate : p.rate);
        boolean bitsKnown = src != null && src.bits > 0 && AudioNames.lossless(kind);
        if (bitsKnown && hz != null) head.add(src.bits + "bit/" + hz);
        else if (hz != null) head.add(hz);
        t.title = join(head, " · ");

        t.lines.add("设备：" + device + (bt != null ? "（" + bt + "）" : ""));
        t.lines.add("解码器：" + (kind != null ? kind + "（" + by + "）" : by));

        StringBuilder c = new StringBuilder("声道：");
        if (src != null && src.channels > 0 && src.channels != chN) c.append(src.channels).append(" → ");
        c.append(ch != null ? ch : "未知");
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
        List<String> bl = new ArrayList<>();
        if (fb != null) bl.add(fb);
        if (tb != null && !tb.equals(fb) && !tb.equals(ob)) bl.add(fb == null ? "播放 " + tb : tb);
        if (ob != null) bl.add("输出 " + ob);
        else if (tb != null && tb.equals(fb)) bl.add("播放 " + tb);
        b.append(bl.isEmpty() ? "未知" : join(bl, " → "));
        t.lines.add(b.toString());

        StringBuilder r = new StringBuilder("采样率：");
        boolean three = src != null && src.rate > 0 && src.rate != p.rate;
        if (three) r.append(AudioNames.rate(src.rate)).append(" → ");
        r.append(p.rate > 0 ? AudioNames.rate(p.rate) : "未知");
        if (p.threadRate > 0 && p.threadRate != p.rate) r.append(three ? " → " : " → 输出 ").append(AudioNames.rate(p.threadRate)).append(three ? "" : "（被转换）");
        t.lines.add(r.toString());

        String sp = null;
        if (spatial) sp = "处理中";
        else if (p.threadType == 7 || "1".equals(spat)) sp = "未处理";
        String path;
        switch (p.threadType) {
            case 1: path = "直通"; break;
            case 4: path = "硬件解码"; break;
            case 5: path = "低延迟"; break;
            case 8: path = "比特直出"; break;
            default: path = null;
        }
        List<String> fx = new ArrayList<>();
        fx.add(!dolbyOn ? "杜比关" : p.dap ? "杜比开" : "杜比未作用");
        if (sp != null && path == null) fx.add("空间音频" + sp);   // 直通、硬件解码等不经过空间音频
        if (path != null) fx.add(path);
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

    private static boolean same(String used, String file) {
        if (file == null || used.equals(file)) return true;
        // 系统把 E-AC3 JOC、DTS-HD 这类当成一家处理；PCM 输出说明不了原格式
        return used.startsWith("E-AC3") && file.startsWith("E-AC3") || used.startsWith("DTS") && file.startsWith("DTS")
                || used.equals("PCM") || used.equals("IEC61937") || used.equals("压缩格式") || used.equals("AC4") && file.startsWith("AC4")
                || used.equals("E-AC3") && file.equals("AC3") || used.equals("AC3") && file.startsWith("E-AC3");
    }

    private static String join(List<String> l, String sep) {
        StringBuilder b = new StringBuilder();
        for (String s : l) { if (b.length() > 0) b.append(sep); b.append(s); }
        return b.toString();
    }
}
