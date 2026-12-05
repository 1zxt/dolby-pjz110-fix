// 在手机上直接用杜比解码器解一段音频，看输出几个声道、每个声道有没有声音。不放进模块。
// 只打印格式和数字，不打印文件名、歌名。要 root：
//   CLASSPATH=/data/local/tmp/decprobe.dex app_process / DecProbe list <目录>
//   CLASSPATH=/data/local/tmp/decprobe.dex app_process / DecProbe decode <目录> <序号> [最多声道] [起点秒] [时长秒] [节目版本号]
//   CLASSPATH=/data/local/tmp/decprobe.dex app_process / DecProbe info <目录> <序号>
//   CLASSPATH=/data/local/tmp/decprobe.dex app_process / DecProbe dump <目录> <序号> <输出文件> [起点秒] [时长秒]
// list：按文件名排序，每个文件只给序号、音频格式、声道数、采样率、时长。
// decode：最多声道给 0 表示不设 max-output-channel-count；默认从第 30 秒解 10 秒；节目版本号（AC4 的 presentation）不给就自动选。
// dump：把音轨原样导出成 [4 字节小端长度][一帧数据]…，给 tests/ac4core 的独立测试程序用；默认从第 30 秒导 10 秒。
// info：列出这个文件的节目版本（编号、制作给哪种回放、有没有旁白等），不打印文字标签；同时打印原始字节（系统 API 读不出来时自己解）。
import android.media.AudioPresentation;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Looper;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public class DecProbe {
    public static void main(String[] a) throws Exception {
        if (Looper.myLooper() == null) Looper.prepare();
        if (a.length >= 2 && a[0].equals("list")) {
            list(files(a[1]));
        } else if (a.length >= 3 && a[0].equals("decode")) {
            File[] f = files(a[1]);
            int i = Integer.parseInt(a[2]);
            int max = a.length > 3 ? Integer.parseInt(a[3]) : 0;
            double from = a.length > 4 ? Double.parseDouble(a[4]) : 30;
            double len = a.length > 5 ? Double.parseDouble(a[5]) : 10;
            int pres = a.length > 6 ? Integer.parseInt(a[6]) : -1;
            if (i < 0 || i >= f.length) throw new IllegalArgumentException("没有这个序号");
            decode(f[i], max, from, len, pres);
        } else if (a.length >= 4 && a[0].equals("dump")) {
            File[] f = files(a[1]);
            int i = Integer.parseInt(a[2]);
            if (i < 0 || i >= f.length) throw new IllegalArgumentException("没有这个序号");
            dump(f[i], a[3], a.length > 4 ? Double.parseDouble(a[4]) : 30, a.length > 5 ? Double.parseDouble(a[5]) : 10);
        } else if (a.length >= 3 && a[0].equals("info")) {
            File[] f = files(a[1]);
            int i = Integer.parseInt(a[2]);
            if (i < 0 || i >= f.length) throw new IllegalArgumentException("没有这个序号");
            info(f[i]);
        } else {
            System.out.println("用法见源码开头");
        }
    }

    static File[] files(String dir) {
        File[] f = new File(dir).listFiles(File::isFile);
        if (f == null) throw new IllegalArgumentException("读不到目录");
        Arrays.sort(f);
        return f;
    }

    static int track(MediaExtractor ex) {
        for (int t = 0; t < ex.getTrackCount(); t++) {
            String m = ex.getTrackFormat(t).getString(MediaFormat.KEY_MIME);
            if (m != null && m.startsWith("audio/")) return t;
        }
        return -1;
    }

    static int num(MediaFormat f, String k) {
        return f.containsKey(k) ? f.getInteger(k) : -1;
    }

    static void list(File[] f) {
        for (int i = 0; i < f.length; i++) {
            MediaExtractor ex = new MediaExtractor();
            try {
                ex.setDataSource(f[i].getPath());
                int t = track(ex);
                if (t < 0) { System.out.println("#" + i + " 没有音轨"); continue; }
                MediaFormat m = ex.getTrackFormat(t);
                long us = m.containsKey(MediaFormat.KEY_DURATION) ? m.getLong(MediaFormat.KEY_DURATION) : -1;
                System.out.printf(Locale.ROOT, "#%d %s 声道 %d 采样率 %d 时长 %ds%n", i, m.getString(MediaFormat.KEY_MIME),
                        num(m, MediaFormat.KEY_CHANNEL_COUNT), num(m, MediaFormat.KEY_SAMPLE_RATE), us / 1000000);
            } catch (Exception e) {
                System.out.println("#" + i + " 打不开（" + e.getClass().getSimpleName() + "）");
            } finally {
                ex.release();
            }
        }
    }

    static final String[] MASTER = {"没标明", "立体声", "环绕声", "3D（含顶部）", "耳机（IMS）"};

    static void info(File file) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        ex.setDataSource(file.getPath());
        int t = track(ex);
        if (t < 0) throw new IllegalStateException("没有音轨");
        System.out.println("格式：" + ex.getTrackFormat(t));
        MediaFormat tf = ex.getTrackFormat(t);
        if (tf.containsKey("audio-presentation-info")) {
            ByteBuffer bb = tf.getByteBuffer("audio-presentation-info");
            StringBuilder h = new StringBuilder();
            while (bb.hasRemaining()) h.append(String.format(Locale.ROOT, "%02x", bb.get() & 0xff));
            System.out.println("节目版本原始字节：" + h);
        }
        List<AudioPresentation> ps = ex.getAudioPresentations(t);
        System.out.println("节目版本 " + ps.size() + " 个");
        for (AudioPresentation p : ps) {
            int m = p.getMasteringIndication();
            System.out.printf(Locale.ROOT, "  版本 %d 节目 %d：制作给 %s；旁白 %b 字幕朗读 %b 对白增强 %b；标签 %d 个%n", p.getPresentationId(),
                    p.getProgramId(), m >= 0 && m < MASTER.length ? MASTER[m] : String.valueOf(m), p.hasAudioDescription(),
                    p.hasSpokenSubtitles(), p.hasDialogueEnhancement(), p.getLabels().size());
        }
        ex.release();
    }

    static void dump(File file, String out, double from, double len) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        ex.setDataSource(file.getPath());
        int t = track(ex);
        if (t < 0) throw new IllegalStateException("没有音轨");
        ex.selectTrack(t);
        MediaFormat in = ex.getTrackFormat(t);
        ex.seekTo((long) (from * 1e6), MediaExtractor.SEEK_TO_CLOSEST_SYNC);
        ByteBuffer b = ByteBuffer.allocate(1 << 20);
        long first = -1, last = 0, bytes = 0;
        int n = 0, min = Integer.MAX_VALUE, max = 0, head = -1;
        try (java.io.FileOutputStream os = new java.io.FileOutputStream(out)) {
            while (true) {
                b.clear();
                int k = ex.readSampleData(b, 0);
                if (k < 0) break;
                long ts = ex.getSampleTime();
                if (first < 0) first = ts;
                if (ts - first > len * 1e6) break;
                byte[] d = new byte[k];
                b.get(d, 0, k);
                if (head < 0 && k >= 2) head = (d[0] & 0xff) << 8 | (d[1] & 0xff);
                byte[] h = {(byte) k, (byte) (k >> 8), (byte) (k >> 16), (byte) (k >> 24)};
                os.write(h);
                os.write(d);
                n++; bytes += k; min = Math.min(min, k); max = Math.max(max, k); last = ts;
                ex.advance();
            }
        }
        ex.release();
        System.out.printf(Locale.ROOT, "导出：%s 声道 %d；%d 帧，%.2f 秒，帧长 %d~%d 字节，共 %d 字节，帧头 0x%04x%n",
                in.getString(MediaFormat.KEY_MIME), num(in, MediaFormat.KEY_CHANNEL_COUNT), n, (last - first) / 1e6,
                n > 0 ? min : 0, max, bytes, head);
    }

    /** 优先用杜比的解码器 */
    static String pick(String mime) {
        String any = null;
        for (MediaCodecInfo c : new MediaCodecList(MediaCodecList.ALL_CODECS).getCodecInfos()) {
            if (c.isEncoder()) continue;
            for (String t : c.getSupportedTypes()) {
                if (!t.equalsIgnoreCase(mime)) continue;
                if (c.getName().toLowerCase(Locale.ROOT).contains("dolby")) return c.getName();
                if (any == null) any = c.getName();
            }
        }
        return any;
    }

    static void decode(File file, int max, double from, double len, int pres) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        ex.setDataSource(file.getPath());
        int t = track(ex);
        if (t < 0) throw new IllegalStateException("没有音轨");
        ex.selectTrack(t);
        MediaFormat in = ex.getTrackFormat(t);
        String mime = in.getString(MediaFormat.KEY_MIME);
        String name = pick(mime);
        System.out.printf(Locale.ROOT, "输入：%s 声道 %d 采样率 %d；解码器 %s；最多声道 %s%n", mime,
                num(in, MediaFormat.KEY_CHANNEL_COUNT), num(in, MediaFormat.KEY_SAMPLE_RATE), name, max > 0 ? max : "不设");
        if (name == null) throw new IllegalStateException("没有解码器");
        if (max > 0) in.setInteger("max-output-channel-count", max);
        MediaCodec c = MediaCodec.createByCodecName(name);
        c.configure(in, null, null, 0);
        c.start();
        if (pres >= 0) {
            AudioPresentation chosen = null;
            for (AudioPresentation p : ex.getAudioPresentations(t)) if (p.getPresentationId() == pres) chosen = p;
            if (chosen == null) throw new IllegalArgumentException("没有这个节目版本");
            c.setAudioPresentation(chosen);
            System.out.println("指定节目版本 " + pres);
        }
        ex.seekTo((long) (from * 1e6), MediaExtractor.SEEK_TO_CLOSEST_SYNC);
        MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
        int ch = 0, rate = 48000, enc = 2;
        double[] sum = new double[0];
        double[] peak = new double[0];
        long frames = 0, want = 0;
        boolean inDone = false;
        long until = System.currentTimeMillis() + 60000;
        while (System.currentTimeMillis() < until) {
            if (!inDone) {
                int ib = c.dequeueInputBuffer(10000);
                if (ib >= 0) {
                    ByteBuffer b = c.getInputBuffer(ib);
                    int n = ex.readSampleData(b, 0);
                    if (n < 0) {
                        c.queueInputBuffer(ib, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        inDone = true;
                    } else {
                        c.queueInputBuffer(ib, 0, n, ex.getSampleTime(), 0);
                        ex.advance();
                    }
                }
            }
            int ob = c.dequeueOutputBuffer(bi, 10000);
            if (ob == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (frames > 0) report(ch, rate, frames, sum, peak);
                MediaFormat o = c.getOutputFormat();
                ch = num(o, MediaFormat.KEY_CHANNEL_COUNT);
                rate = num(o, MediaFormat.KEY_SAMPLE_RATE);
                enc = o.containsKey(MediaFormat.KEY_PCM_ENCODING) ? o.getInteger(MediaFormat.KEY_PCM_ENCODING) : 2;
                System.out.printf(Locale.ROOT, "输出：声道 %d 声道掩码 0x%x 采样率 %d 编码 %d%n", ch,
                        num(o, MediaFormat.KEY_CHANNEL_MASK), rate, enc);
                sum = new double[Math.max(ch, 0)];
                peak = new double[Math.max(ch, 0)];
                frames = 0;
                want = (long) (len * rate);
            } else if (ob >= 0) {
                if (ch > 0 && bi.size > 0) {
                    ByteBuffer b = c.getOutputBuffer(ob).order(ByteOrder.LITTLE_ENDIAN);
                    b.position(bi.offset).limit(bi.offset + bi.size);
                    int bytes = enc == 4 ? 4 : enc == 3 ? 1 : 2;
                    int n = bi.size / bytes / ch;
                    for (int k = 0; k < n; k++)
                        for (int j = 0; j < ch; j++) {
                            double v = enc == 4 ? b.getFloat() : enc == 3 ? ((b.get() & 0xff) - 128) / 128.0 : b.getShort() / 32768.0;
                            sum[j] += v * v;
                            peak[j] = Math.max(peak[j], Math.abs(v));
                        }
                    frames += n;
                }
                c.releaseOutputBuffer(ob, false);
                if ((bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0 || (want > 0 && frames >= want)) break;
            }
        }
        if (frames > 0) report(ch, rate, frames, sum, peak);
        else System.out.println("没有解出声音");
        c.stop();
        c.release();
        ex.release();
    }

    static void report(int ch, int rate, long frames, double[] sum, double[] peak) {
        StringBuilder s = new StringBuilder(String.format(Locale.ROOT, "解了 %.1f 秒，各声道音量（dBFS，均值/峰值）：", frames / (double) rate));
        for (int j = 0; j < ch; j++) {
            double rms = Math.sqrt(sum[j] / frames);
            s.append(String.format(Locale.ROOT, " %d:%s/%s", j, db(rms), db(peak[j])));
        }
        System.out.println(s);
    }

    static String db(double v) {
        return v <= 1e-6 ? "静音" : String.format(Locale.ROOT, "%.1f", 20 * Math.log10(v));
    }
}
