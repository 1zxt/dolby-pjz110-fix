package org.lunaris.dolby.fix;

import android.content.SharedPreferences;
import android.util.Log;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.IntFunction;
import org.lunaris.dolby.data.DolbyRepository;

/**
 * 替换原 App 的 DeviceStateManager.saveSnapshot / restoreSnapshot（“按设备记忆音效”，默认关）。
 *
 * 原来的写法：换设备时把当前场景的整套开关存下来，换回来时整套写回去，同时存进场景设置。
 * 音量均衡开关没设过就按“关”存，写回去就把场景出厂调音里的音量均衡关掉；
 * 写回之后每一项都成了“用户设过的”；高音、中音、低音级别还会在已经含这些调整的曲线上再调一次。
 *
 * 现在：存的是这个场景里用户自己设过的项（场景设置原样拷一份）。
 * 换回这台设备时，场景设置换成这份拷贝，并记下“先恢复出厂”；
 * 紧接着 App 重新套用设置，由 SceneFix 把场景恢复出厂调音，再写回均衡曲线和用户设过的项。
 * 记录和当前设置一样（例如连 / 断一次时同一台设备被连着读好几次）就什么都不改，免得效果来回翻。
 */
public final class DeviceMemoryFix {
    static final String VERSION = "snapshot_version", PROFILE = "profile", USER = "user.";
    /** 原来的格式是 2（整套值）；读到别的版本就丢掉，和原来一样。 */
    static final int FORMAT = 3;

    private DeviceMemoryFix() {}

    /** 由改过的 saveSnapshot 调用。日志里不写设备名（可能含蓝牙地址）。 */
    public static void save(SharedPreferences dev, String device, DolbyRepository repo) {
        try {
            int p = repo.getCurrentProfile();
            int n = saveTo(dev, p, repo.getProfilePrefs$app(p));
            Log.i(SceneFix.TAG, "device save: scene " + p + ", " + n + " user keys");
        } catch (Throwable e) {
            Log.w(SceneFix.TAG, "device save: " + e);
        }
    }

    /** 由改过的 restoreSnapshot 调用。返回值同原来：有可用的记录并已换上就是 true。 */
    public static boolean restore(SharedPreferences dev, String device, DolbyRepository repo) {
        try {
            StringBuilder note = new StringBuilder();
            int p = restoreTo(dev, repo::getProfilePrefs$app, note);
            if (p < 0) {
                if (p == OLD) Log.i(SceneFix.TAG, "device restore: old snapshot dropped");
                return false;
            }
            repo.setCurrentProfile(p);
            Log.i(SceneFix.TAG, "device restore: scene " + p + note);
            return true;
        } catch (Throwable e) {
            Log.w(SceneFix.TAG, "device restore: " + e);
            try { dev.edit().clear().apply(); } catch (Throwable ignored) { }
            return false;
        }
    }

    /** 把场景设置里用户设过的项拷进设备记录（先清空旧记录）。返回拷了几项。 */
    static int saveTo(SharedPreferences dev, int profile, SharedPreferences scene) {
        SharedPreferences.Editor e = dev.edit().clear().putInt(VERSION, FORMAT).putInt(PROFILE, profile);
        int n = 0;
        for (Map.Entry<String, ?> x : scene.getAll().entrySet()) {
            if (x.getKey().startsWith(SceneFix.INTERNAL)) continue;
            if (put(e, USER + x.getKey(), x.getValue())) n++;
        }
        e.apply();
        return n;
    }

    static final int NONE = -1, OLD = -2;

    static int restoreTo(SharedPreferences dev, IntFunction<SharedPreferences> scenes) {
        return restoreTo(dev, scenes, new StringBuilder());
    }

    /**
     * 场景设置换成设备记录里的拷贝，并记下“先恢复出厂”。返回场景号；没有记录 NONE，旧格式 OLD（已丢掉）。
     * 记录和场景设置现在完全一样时什么都不改（note 里写 " same"）：App 连 / 断一次设备会连着读好几次同一台设备的记录，
     * 每次都恢复出厂的话，效果会在出厂值和用户值之间快速翻几下。
     * 这时声音本来就是“出厂调音 + 这些设置”（SceneFix 保证），不用再恢复；之前留下还没做的“先恢复出厂”照样留着。
     */
    static int restoreTo(SharedPreferences dev, IntFunction<SharedPreferences> scenes, StringBuilder note) {
        if (!dev.contains(VERSION)) return NONE;
        if (dev.getInt(VERSION, -1) != FORMAT) {
            dev.edit().clear().apply();
            return OLD;
        }
        int p = dev.getInt(PROFILE, 0);
        Map<String, Object> want = new HashMap<>();
        for (Map.Entry<String, ?> x : dev.getAll().entrySet())
            if (x.getKey().startsWith(USER)) want.put(x.getKey().substring(USER.length()), x.getValue());
        SharedPreferences scene = scenes.apply(p);
        Map<String, Object> now = new HashMap<>();
        for (Map.Entry<String, ?> x : scene.getAll().entrySet())
            if (!x.getKey().startsWith(SceneFix.INTERNAL)) now.put(x.getKey(), x.getValue());
        if (now.equals(want)) {
            note.append(" same");
            return p;
        }
        SharedPreferences.Editor e = scene.edit().clear();
        for (Map.Entry<String, Object> x : want.entrySet()) put(e, x.getKey(), x.getValue());
        e.putBoolean(SceneFix.RESET, true).commit();
        return p;
    }

    @SuppressWarnings("unchecked")
    static boolean put(SharedPreferences.Editor e, String k, Object v) {
        if (v instanceof Boolean) e.putBoolean(k, (Boolean) v);
        else if (v instanceof Integer) e.putInt(k, (Integer) v);
        else if (v instanceof Long) e.putLong(k, (Long) v);
        else if (v instanceof Float) e.putFloat(k, (Float) v);
        else if (v instanceof String) e.putString(k, (String) v);
        else if (v instanceof Set) e.putStringSet(k, (Set<String>) v);
        else return false;
        return true;
    }
}
