package org.lunaris.dolby.fix;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import java.util.function.IntFunction;
import org.lunaris.dolby.DolbyConstants.DsParam;
import org.lunaris.dolby.audio.DolbyAudioEffect;

/**
 * 替换原 App 的 DolbyRepository.applyProfileSettings（开机、换设备、重连音效时都会调用）。
 *
 * 原来的写法：把当前场景的环绕、对白增强、低音增强、智能均衡、音量均衡等开关按 App 自己存的值重写一遍，
 * 用户没设过的就写成“关”，于是场景出厂调音里开着的效果被关掉，电影、音乐这些场景变得差不多。
 *
 * 现在：只写用户在这个场景里自己设过的项，其余保持场景出厂调音。
 * 另外第一次运行时，把各场景恢复成出厂调音（原 App 已经改掉了一些），
 * 每个场景当前的均衡曲线照原样写回，用户自己设过的项也重新写回。
 *
 * “按设备记忆音效”换设备后（见 DeviceMemoryFix），场景设置里会有 RESET 标记：
 * 这时先把这个场景恢复出厂调音，再写回设置里存的均衡曲线和用户设过的项。
 */
public final class SceneFix {
    static final String TAG = "DolbySceneFix";
    /** App 里能选的场景：0 动态、1 视频、2 音乐、3 游戏、4 工作、5 休闲、6 心情 */
    static final int SCENES = 7;
    static final String FLAG_FILE = "dolby_fix", FLAG = "scenes_restored_1";
    /** 写在场景设置里的本模块内部项，以此开头；设备记录不拷这些。 */
    static final String INTERNAL = "dolby_fix_", RESET = INTERNAL + "reset";
    static final Object LOCK = new Object();

    private SceneFix() {}

    /** 由改过的 applyProfileSettings 调用。 */
    public static void apply(DolbyAudioEffect fx, Context ctx, int profile, boolean widening, boolean leveler) {
        try {
            String r = run(fx, p -> ctx.getSharedPreferences("profile_" + p, Context.MODE_PRIVATE),
                    ctx.getSharedPreferences(FLAG_FILE, Context.MODE_PRIVATE), profile, widening, leveler);
            if (!r.isEmpty()) Log.i(TAG, r);
        } catch (Throwable e) {
            Log.w(TAG, "scene " + profile + ": " + e);
        }
    }

    /** 不碰 Android 的部分，电脑上可测。返回要记进日志的文字。 */
    static String run(DolbyAudioEffect fx, IntFunction<SharedPreferences> prefs, SharedPreferences flag,
                      int profile, boolean widening, boolean leveler) {
        StringBuilder log = new StringBuilder();
        synchronized (LOCK) {
            if (!flag.getBoolean(FLAG, false)) restoreAll(fx, prefs, flag, widening, leveler, log);
        }
        SharedPreferences s = prefs.apply(profile);
        if (s.getBoolean(RESET, false)) resetScene(fx, s, profile, log);
        String set = applyUserSet(fx, s, profile, widening, leveler);
        if (!set.isEmpty()) log.append(log.length() > 0 ? "; " : "").append("scene ").append(profile).append(" user:").append(set);
        return log.toString();
    }

    /** 一次性：各场景恢复出厂调音，均衡曲线和用户设过的项写回。一个场景也没处理成功就下次再试。 */
    static void restoreAll(DolbyAudioEffect fx, IntFunction<SharedPreferences> prefs, SharedPreferences flag,
                           boolean widening, boolean leveler, StringBuilder log) {
        int done = 0;
        log.append("restore scenes:");
        for (int p = 0; p < SCENES; p++) {
            int[] gains;
            try {
                gains = fx.getDapParameter(DsParam.GEQ_BAND_GAINS, p);
            } catch (Exception e) {
                log.append(' ').append(p).append(" skip(").append(e.getMessage()).append(')');
                continue;
            }
            if (gains == null || gains.length != 20) {   // 读不到均衡曲线就不动这个场景，免得丢了用户调的曲线
                log.append(' ').append(p).append(" skip");
                continue;
            }
            try {
                fx.resetProfileSpecificSettings(p);
                fx.setDapParameter(DsParam.GEQ_BAND_GAINS, gains, p);
                applyUserSet(fx, prefs.apply(p), p, widening, leveler);
                log.append(' ').append(p);
                done++;
            } catch (Exception e) {
                log.append(' ').append(p).append(" fail(").append(e.getMessage()).append(')');
            }
        }
        if (done > 0) flag.edit().putBoolean(FLAG, true).commit();
    }

    /** 换设备后：场景恢复出厂调音，设置里存了均衡曲线就写回（同原 App 的 restoreProfilePreset），成功后去掉标记。 */
    static void resetScene(DolbyAudioEffect fx, SharedPreferences s, int p, StringBuilder log) {
        if (log.length() > 0) log.append("; ");
        try {
            fx.resetProfileSpecificSettings(p);
            int[] gains = gains(s.getString("dolby_preset", null));
            if (gains.length > 0) fx.setDapParameter(DsParam.GEQ_BAND_GAINS, gains, p);
            s.edit().remove(RESET).commit();
            log.append("device reset scene ").append(p).append(gains.length > 0 ? " eq" : "");
        } catch (Exception e) {
            log.append("device reset scene ").append(p).append(" fail(").append(e.getMessage()).append(')');
        }
    }

    /** 同原 App：按逗号分开，不是整数的跳过。 */
    static int[] gains(String s) {
        if (s == null) return new int[0];
        String[] a = s.split(",", -1);
        int[] out = new int[a.length];
        int n = 0;
        for (String x : a) {
            try { out[n] = Integer.parseInt(x); n++; } catch (NumberFormatException ignored) { }
        }
        return java.util.Arrays.copyOf(out, n);
    }

    /** 只写这个场景里用户设过的项，写法和原 App 一样。返回写了哪些。 */
    static String applyUserSet(DolbyAudioEffect fx, SharedPreferences s, int p, boolean widening, boolean leveler) {
        StringBuilder w = new StringBuilder();
        if (s.contains("dolby_ieq")) {
            fx.setDapParameter(DsParam.IEQ_PRESET, toInt(s.getString("dolby_ieq", "0")), p);
            w.append(" ieq");
        }
        if (s.contains("dolby_virtualizer")) {
            fx.setDapParameter(DsParam.HEADPHONE_VIRTUALIZER, s.getBoolean("dolby_virtualizer", false), p);
            w.append(" hpvirt");
        }
        if (s.contains("dolby_spk_virtualizer")) {
            fx.setDapParameter(DsParam.SPEAKER_VIRTUALIZER, s.getBoolean("dolby_spk_virtualizer", false), p);
            w.append(" spkvirt");
        }
        if (widening && s.contains("dolby_stereo_widening")) {
            fx.setDapParameter(DsParam.STEREO_WIDENING_AMOUNT, s.getInt("dolby_stereo_widening", 32), p);
            w.append(" widening");
        }
        if (s.contains("dolby_dialogue_enabled")) {
            fx.setDapParameter(DsParam.DIALOGUE_ENHANCER_ENABLE, s.getBoolean("dolby_dialogue_enabled", false), p);
            w.append(" dialog");
        }
        if (s.contains("dolby_dialogue_amount")) {
            fx.setDapParameter(DsParam.DIALOGUE_ENHANCER_AMOUNT, s.getInt("dolby_dialogue_amount", 6), p);
            w.append(" dialogamount");
        }
        if (s.contains("dolby_bass")) {
            fx.setDapParameter(DsParam.BASS_ENHANCER_ENABLE, s.getBoolean("dolby_bass", false), p);
            w.append(" bass");
        }
        if (leveler && (s.contains("dolby_volume") || s.contains("dolby_volume_amount"))) {
            int amount = 1;
            if (s.contains("dolby_volume_amount")) amount = s.getInt("dolby_volume_amount", 1);
            else try { amount = fx.getDapParameterInt(DsParam.VOLUME_LEVELER_AMOUNT, p); } catch (Exception ignored) { }
            amount = Math.max(0, Math.min(10, amount));
            levelerTuning(fx, p, amount);
            w.append(" leveler");
            if (s.contains("dolby_volume")) fx.setDapParameter(DsParam.VOLUME_LEVELER_ENABLE, s.getBoolean("dolby_volume", false), p);
        }
        return w.toString();
    }

    /** 同原 App 的 applyVolumeLevelerTuning。 */
    static void levelerTuning(DolbyAudioEffect fx, int p, int amount) {
        int out = amount == 0 ? -320 : -256;
        fx.setDapParameter(DsParam.VOLUME_LEVELER_IN_TARGET, -256, p);
        if (amount == 0) {
            fx.setDapParameter(DsParam.VOLUME_LEVELER_OUT_TARGET, out, p);
            fx.setDapParameter(DsParam.VOLUME_LEVELER_AMOUNT, amount, p);
        } else {
            fx.setDapParameter(DsParam.VOLUME_LEVELER_AMOUNT, amount, p);
            fx.setDapParameter(DsParam.VOLUME_LEVELER_OUT_TARGET, out, p);
        }
    }

    static int toInt(String s) {
        try { return s == null ? 0 : Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return 0; }
    }
}
