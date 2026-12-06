package org.lunaris.dolby.headtrack;

import java.util.ArrayList;
import java.util.List;

/**
 * 标准杜比全景声 / ITU-R BS.2051 声道 3D 球面位置映射。
 * 坐标系（右手系，听者居原点）：+X 右，+Y 上，-Z 正前（中置 C）。
 * 不依赖安卓类，可在电脑上单测。
 */
public final class ChannelLayout {
    public static final int TIER_BED = 0;
    public static final int TIER_HEIGHT = 1;
    public static final int TIER_LFE = 2;

    // Android audio_channel_mask_t 输出位定义（audio-hal-enums.h）
    public static final long BIT_FL  = 0x00001L;
    public static final long BIT_FR  = 0x00002L;
    public static final long BIT_FC  = 0x00004L;
    public static final long BIT_LFE = 0x00008L;
    public static final long BIT_BL  = 0x00010L;
    public static final long BIT_BR  = 0x00020L;
    public static final long BIT_SL  = 0x00200L;
    public static final long BIT_SR  = 0x00400L;
    public static final long BIT_TFL = 0x01000L;
    public static final long BIT_TFC = 0x02000L;
    public static final long BIT_TFR = 0x04000L;
    public static final long BIT_TBL = 0x08000L;
    public static final long BIT_TBC = 0x10000L;
    public static final long BIT_TBR = 0x20000L;
    public static final long BIT_TSL = 0x40000L;
    public static final long BIT_TSR = 0x80000L;

    public static final long MASK_7_1_4 =
            BIT_FL | BIT_FR | BIT_FC | BIT_LFE | BIT_BL | BIT_BR | BIT_SL | BIT_SR
                    | BIT_TFL | BIT_TFR | BIT_TBL | BIT_TBR; // 0x2d63f

    public static final class Speaker {
        public final long bit;
        public final String code;
        public final String zhName;
        public final String enName;
        public final float azimuthDeg;   // 0=正前，负=左，正=右
        public final float elevationDeg; // 0=水平，正=天空，负=下方
        public final int tier;
        public final float ux, uy, uz;   // 单位球面 3D 方向
        public final boolean active;

        Speaker(long bit, String code, String zhName, String enName,
                float azimuthDeg, float elevationDeg, int tier, boolean active) {
            this.bit = bit;
            this.code = code;
            this.zhName = zhName;
            this.enName = enName;
            this.azimuthDeg = azimuthDeg;
            this.elevationDeg = elevationDeg;
            this.tier = tier;
            this.active = active;
            double az = Math.toRadians(azimuthDeg);
            double el = Math.toRadians(elevationDeg);
            double cosEl = Math.cos(el);
            this.ux = (float) (Math.sin(az) * cosEl);
            this.uy = (float) Math.sin(el);
            this.uz = (float) (-Math.cos(az) * cosEl);
        }

        Speaker withActive(boolean on) {
            return new Speaker(bit, code, zhName, enName, azimuthDeg, elevationDeg, tier, on);
        }
    }

    /** 标准 7.1.4 参考穹顶（12 个核心声道）。 */
    public static final Speaker[] REFERENCE_7_1_4 = new Speaker[] {
            new Speaker(BIT_FL,  "L",   "左前",     "Front Left",       -30f,   0f, TIER_BED,    true),
            new Speaker(BIT_FC,  "C",   "中置",     "Center",             0f,   0f, TIER_BED,    true),
            new Speaker(BIT_FR,  "R",   "右前",     "Front Right",      +30f,   0f, TIER_BED,    true),
            new Speaker(BIT_LFE, "LFE", "低音炮",   "Subwoofer (LFE)",    0f, -20f, TIER_LFE,    true),
            new Speaker(BIT_SL,  "Ls",  "左侧环绕", "Side Left",        -95f,   0f, TIER_BED,    true),
            new Speaker(BIT_SR,  "Rs",  "右侧环绕", "Side Right",       +95f,   0f, TIER_BED,    true),
            new Speaker(BIT_BL,  "Lb",  "左后环绕", "Back Left",       -138f,   0f, TIER_BED,    true),
            new Speaker(BIT_BR,  "Rb",  "右后环绕", "Back Right",      +138f,   0f, TIER_BED,    true),
            new Speaker(BIT_TFL, "TFL", "左前天空", "Top Front Left",   -42f, +42f, TIER_HEIGHT, true),
            new Speaker(BIT_TFR, "TFR", "右前天空", "Top Front Right",  +42f, +42f, TIER_HEIGHT, true),
            new Speaker(BIT_TBL, "TBL", "左后天空", "Top Back Left",   -135f, +42f, TIER_HEIGHT, true),
            new Speaker(BIT_TBR, "TBR", "右后天空", "Top Back Right",  +135f, +42f, TIER_HEIGHT, true),
    };

    private static final Speaker[] EXTRA_HEIGHTS = new Speaker[] {
            new Speaker(BIT_TFC, "TFC", "正前天空", "Top Front Center",   0f, +45f, TIER_HEIGHT, true),
            new Speaker(BIT_TBC, "TBC", "正后天空", "Top Back Center",  180f, +45f, TIER_HEIGHT, true),
            new Speaker(BIT_TSL, "TSL", "左侧天空", "Top Side Left",    -90f, +45f, TIER_HEIGHT, true),
            new Speaker(BIT_TSR, "TSR", "右侧天空", "Top Side Right",   +90f, +45f, TIER_HEIGHT, true),
    };

    private ChannelLayout() {}

    /**
     * 按当前音频流声道掩码生成 3D 声道列表。
     * 若 mask == 0（当前无音频播放 / 离线演示），默认以 7.1.4 全景声参考布局展示。
     */
    public static List<Speaker> fromMask(long mask) {
        boolean demoDefault = (mask == 0L) || (((mask >>> 30) & 3L) != 0L);
        long bits = demoDefault ? MASK_7_1_4 : (mask & 0x3fffffffL);
        // 5.1 流在安卓里常用 BL/BR（0x10/0x20）表示环绕位，此时把它们放在 ±110° 更符合 ITU 5.1 摆位
        boolean is51BackOnly = !demoDefault
                && (bits & (BIT_BL | BIT_BR)) != 0
                && (bits & (BIT_SL | BIT_SR)) == 0;

        List<Speaker> list = new ArrayList<>(14);
        for (Speaker ref : REFERENCE_7_1_4) {
            boolean on = (bits & ref.bit) != 0;
            if (is51BackOnly && (ref.bit == BIT_BL || ref.bit == BIT_BR)) {
                float az = ref.bit == BIT_BL ? -110f : +110f;
                list.add(new Speaker(ref.bit, ref.bit == BIT_BL ? "Ls" : "Rs",
                        ref.bit == BIT_BL ? "左环绕" : "右环绕",
                        ref.bit == BIT_BL ? "Surround Left" : "Surround Right",
                        az, 0f, TIER_BED, true));
            } else {
                list.add(ref.withActive(on));
            }
        }
        for (Speaker ex : EXTRA_HEIGHTS) {
            if ((bits & ex.bit) != 0) list.add(ex.withActive(true));
        }
        return list;
    }

    /** 简洁制式名，如 "7.1.4"、"5.1"、"2.0"。 */
    public static String layoutLabel(long mask) {
        if (mask == 0L) return "7.1.4";
        if (((mask >>> 30) & 3L) != 0L) {
            int n = Long.bitCount(mask & 0x3fffffffL);
            return n > 0 ? n + "ch" : "7.1.4";
        }
        long m = mask & 0x3fffffffL;
        int total = Long.bitCount(m);
        if (total <= 0) return "7.1.4";
        int lfe = Long.bitCount(m & 0x800008L);
        int top = Long.bitCount(m & (0x800L | 0x1000 | 0x2000 | 0x4000 | 0x8000 | 0x10000 | 0x20000 | 0x40000 | 0x80000));
        int bed = total - lfe - top;
        if (total == 1) return "1.0";
        return bed + "." + lfe + (top > 0 ? "." + top : "");
    }

    /** 能否锁定朝向：LFE 没有方向感，只高亮不锁定。 */
    public static boolean lockable(Speaker sp) {
        return sp != null && sp.tier != TIER_LFE;
    }

    /** 面向该声道的头部偏航（度）。方位 负=左，而偏航 正=左转，所以取反，结果在 (-180, 180]。 */
    public static float faceYawDeg(Speaker sp) {
        float d = -sp.azimuthDeg % 360f;
        if (d > 180f) d -= 360f;
        if (d <= -180f) d += 360f;
        return d;
    }

    /** 面向该声道的头部俯仰（度）。正=抬头；限制在与手动拖拽一致的 ±45°。 */
    public static float facePitchDeg(Speaker sp) {
        return Math.max(-45f, Math.min(45f, sp.elevationDeg));
    }

    public static int[] tierCounts(long mask) {
        long m = (mask == 0L || (((mask >>> 30) & 3L) != 0L)) ? MASK_7_1_4 : (mask & 0x3fffffffL);
        int lfe = Long.bitCount(m & 0x800008L);
        int top = Long.bitCount(m & (0x800L | 0x1000 | 0x2000 | 0x4000 | 0x8000 | 0x10000 | 0x20000 | 0x40000 | 0x80000));
        int bed = Math.max(0, Long.bitCount(m) - lfe - top);
        return new int[] { bed, lfe, top };
    }
}
