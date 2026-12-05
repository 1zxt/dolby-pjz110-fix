package org.lunaris.dolby.info;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 读懂系统音频服务的状态文字。不依赖安卓类，可以在电脑上测试。 */
public final class AudioDump {
    private AudioDump() {}

    /** 一路正在出声的声音，以及它所在的输出。 */
    public static final class Playing {
        public int threadType;      // 0 混音 1 直通 4 硬件解码 5 低延迟 7 空间音频 8 比特直出
        public int threadRate;      // 输出采样率
        public int halFormat;       // 输出位深格式
        public long halMask;        // 输出声道
        public long devices;        // 输出设备（音频服务的编号）
        public int pid, uid, session;
        public int format;          // 这路声音的格式
        public long mask;           // 这路声音的声道
        public int rate;            // 这路声音的采样率
        public int usage;
        public boolean muted;
        public boolean dap;         // 这个输出上有没有杜比音效
    }

    private static final Pattern THREAD = Pattern.compile("^\\S[^\\n]*thread 0x[0-9a-f]+, name ([^,]+), tid \\d+, type (\\d+) \\((\\w+)\\)");
    private static final Pattern HEX = Pattern.compile("0x([0-9a-fA-F]+)");
    private static final Pattern TRACK = Pattern.compile("^\\s+(?:\\S{1,2}\\s+)?(\\d+)\\s+(yes|no)\\s+(\\d+)/\\s*(\\d+)\\s+(\\d+)\\s+(\\d+)\\s+(\\S+)\\s+0x([0-9a-fA-F]+)\\s+([0-9A-Fa-f]{8})\\s+([0-9A-Fa-f]{8})\\s+(\\d+)\\s+(\\d+)\\s+(\\d+)\\s+(\\d+)\\s+(\\S+)");

    public static List<Playing> parse(String dump) {
        List<Playing> out = new ArrayList<>();
        Playing cur = null;
        List<Playing> here = new ArrayList<>();
        boolean log = false;
        boolean dap = false;
        for (String line : dump.split("\n")) {
            Matcher t = THREAD.matcher(line);
            if (t.find()) {
                finish(out, here, cur, dap);
                cur = new Playing();
                cur.threadType = Integer.parseInt(t.group(2));
                log = false;
                dap = false;
                continue;
            }
            if (cur == null) continue;
            if (!line.isEmpty() && !Character.isWhitespace(line.charAt(0)) && line.contains(" thread 0x")) {
                finish(out, here, cur, dap);
                cur = null;
                continue;
            }
            String s = line.trim();
            if (s.startsWith("Local log")) log = true;
            if (s.startsWith("Sample rate: ")) cur.threadRate = number(s, 13);
            else if (s.startsWith("HAL format: ")) cur.halFormat = (int) hex(s);
            else if (s.startsWith("Channel mask: ")) cur.halMask = hex(s);
            else if (s.startsWith("Output devices: ")) cur.devices = hex(s);
            else if (s.equals("- name: DAP")) dap = true;
            else if (!log && (s.contains(" yes ") || s.startsWith("yes "))) {
                Matcher m = TRACK.matcher(line);
                if (m.find() && m.group(2).equals("yes")) {
                    Playing p = new Playing();
                    p.pid = Integer.parseInt(m.group(3));
                    p.uid = Integer.parseInt(m.group(4));
                    p.session = Integer.parseInt(m.group(5));
                    p.format = (int) Long.parseLong(m.group(9), 16);
                    p.mask = Long.parseLong(m.group(10), 16);
                    p.rate = Integer.parseInt(m.group(11));
                    p.usage = Integer.parseInt(m.group(13));
                    p.muted = m.group(15).equals("-inf");
                    here.add(p);
                }
            }
        }
        finish(out, here, cur, dap);
        return out;
    }

    private static void finish(List<Playing> out, List<Playing> here, Playing th, boolean dap) {
        if (th != null && th.threadType != 3 && th.threadType != 6) {
            for (Playing p : here) {
                p.threadType = th.threadType;
                p.threadRate = th.threadRate;
                p.halFormat = th.halFormat;
                p.halMask = th.halMask;
                p.devices = th.devices;
                p.dap = dap;
                out.add(p);
            }
        }
        here.clear();
    }

    /** 同时有好几路时，选最像在放音乐的那一路。 */
    public static Playing main(List<Playing> list) {
        Playing best = null;
        int score = -1;
        for (Playing p : list) {
            int s = 0;
            if (p.usage == 1) s += 8;            // 媒体
            else if (p.usage == 14) s += 4;      // 游戏
            else if (p.usage == 0) s += 2;       // 没说明用途
            else if (p.usage != 16) continue;    // 通知、提示音、通话等不管
            if (!p.muted) s += 16;
            if (p.threadType == 7) s += 2;
            if (channels(p.mask) > 2) s += 2;
            if (p.threadType == 1 || p.threadType == 4 || p.threadType == 8) s += 1;
            if (s > score) { score = s; best = p; }
        }
        return best;
    }

    public static int channels(long mask) {
        if (((mask >>> 30) & 3) == 2) mask &= 0x3fffffffL;   // 按编号排的声道
        return Long.bitCount(mask & 0x3fffffffL);
    }

    private static int number(String s, int from) {
        int v = 0;
        for (int i = from; i < s.length() && Character.isDigit(s.charAt(i)); i++) v = v * 10 + s.charAt(i) - '0';
        return v;
    }

    private static long hex(String s) {
        Matcher m = HEX.matcher(s);
        return m.find() ? Long.parseLong(m.group(1), 16) : 0;
    }

    private static final Pattern RM_PID = Pattern.compile("^\\s*Pid:\\s*(\\d+)");
    private static final Pattern RM_NAME = Pattern.compile("^\\s*Name:\\s*(\\S+)");

    /** 某个应用正在用的音频解码器名字。 */
    public static List<String> codecs(String dump, int pid) {
        List<String> out = new ArrayList<>();
        int cur = -1;
        for (String line : dump.split("\n")) {
            if (line.contains("Events logs")) break;
            Matcher m = RM_PID.matcher(line);
            if (m.find()) { cur = Integer.parseInt(m.group(1)); continue; }
            m = RM_NAME.matcher(line);
            if (cur == pid && m.find()) {
                String n = m.group(1);
                if (AudioNames.codecKind(n) != null && !n.contains("encoder")) out.add(n);
            }
        }
        return out;
    }

    private static final Pattern EX_PID = Pattern.compile(", pid (\\d+): (\\w+)");
    private static final Pattern EX_INT = Pattern.compile("(#chn|srte|brte|bits): \\(int32_t\\) (\\d+)");
    private static final Pattern EX_MIME = Pattern.compile("mime: \\(char\\*\\) ([\\w/.+-]+)");

    /** 系统正在拆的音频里，属于这个应用（或系统播放服务）的第一条音轨；没有就返回 null。第一行是“mediaserver 进程号”。 */
    public static AudioText.Source extractor(String dump, int app) {
        boolean mine = false;
        int system = -1;
        AudioText.Source other = null;
        boolean byApp = false;
        for (String line : dump.split("\n")) {
            if (line.startsWith("mediaserver ")) { system = number(line, 12); continue; }
            Matcher m = EX_PID.matcher(line);
            if (m.find()) {
                int pid = Integer.parseInt(m.group(1));
                byApp = pid == app;
                mine = m.group(2).equals("active") && (byApp || pid == system);
                continue;
            }
            if (!mine || !line.contains("track {")) continue;
            m = EX_MIME.matcher(line);
            if (!m.find() || !m.group(1).startsWith("audio/")) continue;
            AudioText.Source s = new AudioText.Source();
            s.kind = AudioNames.mimeKind(m.group(1));
            m = EX_INT.matcher(line);
            while (m.find()) {
                int v = Integer.parseInt(m.group(2));
                switch (m.group(1)) {
                    case "#chn": s.channels = v; break;
                    case "srte": s.rate = v; break;
                    case "brte": s.bitrate = v; break;
                    default: s.bits = v;
                }
            }
            if (byApp) return s;
            if (other == null) other = s;      // 最近建的排在前面
        }
        return other;
    }

    private static final Pattern BT = Pattern.compile("codecName:\\s*([^,}]+)");

    /** 当前蓝牙耳机实际用的编码，拿不到就返回 null。 */
    public static String bluetooth(String dump) {
        for (String line : dump.split("\n")) {
            int i = line.indexOf("mCodecConfig:");
            if (i < 0) continue;
            String part = line.substring(i);
            int e = part.indexOf('}');
            if (e > 0) part = part.substring(0, e);
            Matcher m = BT.matcher(part);
            if (!m.find()) continue;
            String name = m.group(1).trim();
            if (name.equals("INVALID CODEC")) continue;
            StringBuilder b = new StringBuilder(name);
            Matcher r = Pattern.compile("mSampleRate:0x[0-9a-f]+\\((\\d+)\\)").matcher(part);
            Matcher d = Pattern.compile("mBitsPerSample:0x[0-9a-f]+\\((\\d+)\\)").matcher(part);
            String bits = d.find() ? d.group(1) + "bit" : null;
            String rate = r.find() ? AudioNames.rate(Integer.parseInt(r.group(1))) : null;
            if (bits != null || rate != null) b.append(' ').append(bits == null ? rate : rate == null ? bits : bits + "/" + rate);
            return b.toString();
        }
        return null;
    }
}
