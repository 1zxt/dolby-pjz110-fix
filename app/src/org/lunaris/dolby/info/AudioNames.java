package org.lunaris.dolby.info;

/** 各种编号和名字对应的叫法。不依赖安卓类，可以在电脑上测试。 */
public final class AudioNames {
    private AudioNames() {}

    /** 解码器名字 -> 格式名；不认识或不是音频就返回 null。 */
    public static String codecKind(String name) {
        String n = name.toLowerCase(java.util.Locale.ROOT);
        if (n.contains("eac3-joc") || n.contains("eac3_joc")) return "E-AC3 JOC";
        if (n.contains("eac3") || n.contains("ec3")) return "E-AC3";
        if (n.contains("ac4")) return "AC4";
        if (n.contains("ac3")) return "AC3";
        if (n.contains("flac")) return "FLAC";
        if (n.contains("alac")) return "ALAC";
        if (n.contains("xaac") || n.contains("aac")) return "AAC";
        if (n.contains("mp3")) return "MP3";
        if (n.contains("opus")) return "Opus";
        if (n.contains("vorbis")) return "Vorbis";
        if (n.contains("ape")) return "APE";
        if (n.contains("dsd")) return "DSD";
        if (n.contains("mpegh")) return "MPEG-H";
        if (n.contains("amr")) return "AMR";
        if (n.contains("wma")) return "WMA";
        if (n.contains("dts")) return "DTS";
        if (n.contains("iamf")) return "IAMF";
        if (n.contains(".raw.")) return "PCM";
        return null;
    }

    /** 文件里的格式 -> 格式名。 */
    public static String mimeKind(String mime) {
        if (mime == null) return null;
        switch (mime) {
            case "audio/ac4": return "AC4";
            case "audio/eac3": return "E-AC3";
            case "audio/eac3-joc": return "E-AC3 JOC";
            case "audio/ac3": return "AC3";
            case "audio/flac": return "FLAC";
            case "audio/alac": return "ALAC";
            case "audio/mp4a-latm": return "AAC";
            case "audio/mpeg": return "MP3";
            case "audio/opus": return "Opus";
            case "audio/vorbis": return "Vorbis";
            case "audio/raw": return "PCM";
            case "audio/vnd.dts": return "DTS";
            case "audio/vnd.dts.hd": return "DTS-HD";
            case "audio/true-hd": return "TrueHD";
            case "audio/x-ape": case "audio/ape": return "APE";
            case "audio/x-ms-wma": return "WMA";
            case "audio/amr-wb": case "audio/3gpp": return "AMR";
            default:
                String k = codecKind(mime);
                return k != null ? k : mime.startsWith("audio/") ? mime.substring(6).toUpperCase(java.util.Locale.ROOT) : null;
        }
    }

    public static boolean lossless(String kind) {
        return "FLAC".equals(kind) || "ALAC".equals(kind) || "PCM".equals(kind) || "APE".equals(kind) || "DSD".equals(kind) || "TrueHD".equals(kind);
    }

    /** 音频服务里压缩格式的编号 -> 格式名；是 PCM 就返回 null。 */
    public static String compressed(int format) {
        switch (format >>> 24) {
            case 0x00: return null;
            case 0x01: return "MP3";
            case 0x02: case 0x03: case 0x17: return "AMR";
            case 0x04: case 0x05: case 0x06: case 0x14: case 0x1E: case 0x25: return "AAC";
            case 0x07: return "Vorbis";
            case 0x08: return "Opus";
            case 0x09: return "AC3";
            case 0x0A: return "E-AC3";
            case 0x0B: return "DTS";
            case 0x0C: return "DTS-HD";
            case 0x0D: return "IEC61937";
            case 0x0E: case 0x24: return "TrueHD";
            case 0x15: return "WMA";
            case 0x16: return "WMA Pro";
            case 0x18: return "MP2";
            case 0x1A: return "DSD";
            case 0x1B: return "FLAC";
            case 0x1C: return "ALAC";
            case 0x1D: return "APE";
            case 0x22: return "AC4";
            case 0x2C: return "MPEG-H";
            default: return "压缩格式";
        }
    }

    /** PCM 格式编号 -> 位深叫法。 */
    public static String bits(int format) {
        switch (format) {
            case 1: return "16bit";
            case 2: return "8bit";
            case 3: return "32bit";
            case 4: return "24bit";       // 8.24，实际 24 位
            case 5: return "32位浮点";
            case 6: return "24bit";
            default: return null;
        }
    }

    public static String rate(int hz) {
        if (hz <= 0) return null;
        if (hz % 1000 == 0) return hz / 1000 + "kHz";
        String s = String.format(java.util.Locale.ROOT, "%.2f", hz / 1000.0);
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s + "kHz";
    }

    public static String kbps(long bps) {
        if (bps <= 0) return null;
        return (bps + 500) / 1000 + " kbps";
    }

    /** 声道 -> “12（7.1.4）”这种写法。 */
    public static String channels(long mask) {
        int n = AudioDump.channels(mask);
        if (n == 0) return null;
        String layout = null;
        if (((mask >>> 30) & 3) == 0) {
            long m = mask & 0x3fffffffL;
            // 低音炮：0x8 和 0x10000000；顶部声道：0x100-0x80000 里的 T* 和顶部侧面
            int lfe = Long.bitCount(m & 0x800008L);
            int top = Long.bitCount(m & (0x800L | 0x1000 | 0x2000 | 0x4000 | 0x8000 | 0x10000 | 0x20000 | 0x40000 | 0x80000));
            int main = n - lfe - top;
            if (n > 1) layout = main + "." + lfe + (top > 0 ? "." + top : "");
        }
        if (n == 1) return "1（单声道）";
        if (n == 2 && "2.0".equals(layout)) return "2（立体声）";
        return layout == null ? String.valueOf(n) : n + "（" + layout + "）";
    }

    /** 音频服务的输出设备编号 -> {安卓设备类型, 默认叫法}；不认识返回 null。 */
    public static Object[] device(long d) {
        if (d == 0x1) return new Object[]{1, "听筒"};
        if (d == 0x2) return new Object[]{2, "手机扬声器"};
        if (d == 0x4) return new Object[]{3, "有线耳机"};
        if (d == 0x8) return new Object[]{4, "有线耳机"};
        if (d == 0x10 || d == 0x20 || d == 0x40) return new Object[]{7, "蓝牙通话"};
        if (d == 0x80 || d == 0x100) return new Object[]{8, "蓝牙耳机"};
        if (d == 0x200) return new Object[]{8, "蓝牙音箱"};
        if (d == 0x400) return new Object[]{9, "HDMI"};
        if (d == 0x2000) return new Object[]{12, "USB 配件"};
        if (d == 0x4000) return new Object[]{11, "USB 设备"};
        if (d == 0x4000000) return new Object[]{22, "USB 耳机"};
        if (d == 0x20000000) return new Object[]{26, "蓝牙耳机（LE）"};
        if (d == 0x20000001) return new Object[]{27, "蓝牙音箱（LE）"};
        if (d == 0x20000002) return new Object[]{30, "蓝牙广播"};
        if (d == 0x8000000) return new Object[]{23, "助听器"};
        return null;
    }

    public static boolean bluetooth(long d) {
        return d == 0x80 || d == 0x100 || d == 0x200 || (d & 0x20000000L) != 0;
    }
}
