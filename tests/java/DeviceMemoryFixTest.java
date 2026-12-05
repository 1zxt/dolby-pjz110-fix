package org.lunaris.dolby.fix;

import java.util.*;
import org.lunaris.dolby.audio.DolbyAudioEffect;
import static org.lunaris.dolby.DolbyConstants.DsParam.*;

/**
 * 检查 DeviceMemoryFix（替换原 App 的“按设备记忆音效”存 / 读）和它与 SceneFix 的配合。
 * 用法：python tests/run_java.py
 */
public class DeviceMemoryFixTest {
    static int ok, bad;

    static void eq(String what, Object got, Object want) {
        boolean same = got instanceof int[] && want instanceof int[] ? Arrays.equals((int[]) got, (int[]) want) : Objects.equals(got, want);
        if (same) ok++;
        else { bad++; System.out.println("不对  " + what + "：得到 " + str(got) + "，应为 " + str(want)); }
    }

    static String str(Object o) { return o instanceof int[] ? Arrays.toString((int[]) o) : String.valueOf(o); }

    static final int[] FLAT = new int[20];
    static final String CURVE = "56,56,53,50,44,71,62,54,46,40,32,32,32,32,30,30,30,30,30,30";
    static final int[] CURVE_INTS = {56, 56, 53, 50, 44, 71, 62, 54, 46, 40, 32, 32, 32, 32, 30, 30, 30, 30, 30, 30};

    /** “视频”出厂：环绕、对白增强、低音增强开，音量均衡开。 */
    static DolbyAudioEffect phone() {
        DolbyAudioEffect fx = new DolbyAudioEffect();
        for (int p = 0; p < 8; p++) {
            boolean movie = p == 1;
            fx.factory(p, SPEAKER_VIRTUALIZER, movie);
            fx.factory(p, HEADPHONE_VIRTUALIZER, movie);
            fx.factory(p, DIALOGUE_ENHANCER_ENABLE, movie);
            fx.factory(p, DIALOGUE_ENHANCER_AMOUNT, movie ? 4 : 6);
            fx.factory(p, BASS_ENHANCER_ENABLE, movie);
            fx.factory(p, IEQ_PRESET, 0);
            fx.factory(p, VOLUME_LEVELER_ENABLE, movie);
            fx.factory(p, VOLUME_LEVELER_AMOUNT, 1);
            fx.factory(p, GEQ_BAND_GAINS, FLAT.clone());
        }
        return fx;
    }

    static long count(List<String> calls, String prefix) { return calls.stream().filter(c -> c.startsWith(prefix)).count(); }

    public static void main(String[] a) {
        // 1. 存：场景设置原样拷进设备记录，旧记录清掉，本模块的内部标记不拷
        FakePrefs dev = new FakePrefs().put("snapshot_version", 2).put("ieq", 0).put("volume", false).put("eq_gains", "0,0");
        FakePrefs scene = new FakePrefs().put("dolby_bass", true).put("dolby_bass_level", 40).put("dolby_preset", CURVE)
                .put("dolby_ieq", "2").put(SceneFix.RESET, true);
        eq("存了几项", DeviceMemoryFix.saveTo(dev, 0, scene), 4);
        eq("记录格式 3", dev.getInt("snapshot_version", -1), 3);
        eq("记下场景", dev.getInt("profile", -1), 0);
        eq("布尔照拷", dev.m.get("user.dolby_bass"), true);
        eq("整数照拷", dev.m.get("user.dolby_bass_level"), 40);
        eq("文字照拷", dev.m.get("user.dolby_preset"), CURVE);
        eq("智能均衡照拷（文字）", dev.m.get("user.dolby_ieq"), "2");
        eq("内部标记不拷", dev.m.containsKey("user." + SceneFix.RESET), false);
        eq("旧格式的整套值清掉", dev.m.containsKey("volume") || dev.m.containsKey("ieq") || dev.m.containsKey("eq_gains"), false);
        eq("记录里一共 6 项", dev.m.size(), 6);

        // 2. 读：没有记录 / 旧格式
        Map<Integer, FakePrefs> scenes = new HashMap<>();
        for (int p = 0; p < 8; p++) scenes.put(p, new FakePrefs());
        scenes.get(1).put("dolby_dialogue_enabled", false);
        eq("没有记录", DeviceMemoryFix.restoreTo(new FakePrefs(), scenes::get), DeviceMemoryFix.NONE);
        FakePrefs old = new FakePrefs().put("snapshot_version", 2).put("profile", 1).put("dialogue", false).put("volume", false);
        eq("旧格式丢掉", DeviceMemoryFix.restoreTo(old, scenes::get), DeviceMemoryFix.OLD);
        eq("旧格式记录已清空", old.m.isEmpty(), true);
        eq("旧格式不动场景设置", scenes.get(1).m, Map.of("dolby_dialogue_enabled", false));

        // 3. 读：场景设置换成记录里的拷贝，别的设备上设的项去掉，记下“先恢复出厂”
        FakePrefs rec = new FakePrefs();
        DeviceMemoryFix.saveTo(rec, 1, new FakePrefs().put("dolby_bass", false).put("dolby_preset", CURVE));
        scenes.get(1).put("dolby_virtualizer", true);
        eq("读到场景 1", DeviceMemoryFix.restoreTo(rec, scenes::get), 1);
        eq("场景设置 = 记录 + 标记", scenes.get(1).m, Map.of("dolby_bass", false, "dolby_preset", CURVE, SceneFix.RESET, true));

        // 4. 整个过程：扬声器上“视频”什么都没设；蓝牙耳机上关了对白增强；来回切换
        DolbyAudioEffect fx = phone();
        scenes = new HashMap<>();
        for (int p = 0; p < 8; p++) scenes.put(p, new FakePrefs());
        Map<Integer, FakePrefs> sc = scenes;
        FakePrefs flag = new FakePrefs().put(SceneFix.FLAG, true);       // 装机后的一次性恢复已做过
        FakePrefs speaker = new FakePrefs(), bt = new FakePrefs();
        // 在蓝牙耳机上：用户关掉对白增强、调了均衡曲线（App 写效果并存进场景设置）
        fx.setDapParameter(DIALOGUE_ENHANCER_ENABLE, false, 1);
        fx.setDapParameter(GEQ_BAND_GAINS, CURVE_INTS, 1);
        sc.get(1).put("dolby_dialogue_enabled", false).put("dolby_preset", CURVE);
        DeviceMemoryFix.saveTo(bt, 1, sc.get(1));
        // 换到扬声器：扬声器的记录是空的（之前存过，用户没设任何项）
        DeviceMemoryFix.saveTo(speaker, 1, new FakePrefs());
        eq("换到扬声器", DeviceMemoryFix.restoreTo(speaker, sc::get), 1);
        fx.calls.clear();
        String log = SceneFix.run(fx, sc::get, flag, 1, true, true);
        System.out.println("日志：" + log);
        eq("扬声器：场景 1 恢复出厂一次", count(fx.calls, "reset 1"), 1L);
        eq("扬声器：对白增强回到出厂（开）", fx.get(1, DIALOGUE_ENHANCER_ENABLE), true);
        eq("扬声器：曲线回到出厂（平）", fx.get(1, GEQ_BAND_GAINS), FLAT);
        eq("扬声器：音量均衡保持出厂（开）", fx.get(1, VOLUME_LEVELER_ENABLE), true);
        eq("扬声器：没写任何开关", count(fx.calls, "set 1"), 0L);
        eq("扬声器：标记已去掉", sc.get(1).contains(SceneFix.RESET), false);
        eq("扬声器：日志", log, "device reset scene 1");
        // 再套用一次设置（例如重连音效）：不再恢复出厂
        fx.calls.clear();
        SceneFix.run(fx, sc::get, flag, 1, true, true);
        eq("之后不再恢复出厂", fx.calls.size(), 0);
        // 换回蓝牙耳机
        eq("换回蓝牙耳机", DeviceMemoryFix.restoreTo(bt, sc::get), 1);
        fx.calls.clear();
        log = SceneFix.run(fx, sc::get, flag, 1, true, true);
        System.out.println("日志：" + log);
        eq("蓝牙：先恢复出厂", fx.calls.get(0), "reset 1");
        eq("蓝牙：对白增强按用户设的（关）", fx.get(1, DIALOGUE_ENHANCER_ENABLE), false);
        eq("蓝牙：曲线是用户调的", fx.get(1, GEQ_BAND_GAINS), CURVE_INTS);
        eq("蓝牙：低音增强保持出厂（开）", fx.get(1, BASS_ENHANCER_ENABLE), true);
        eq("蓝牙：音量均衡没被写成关", count(fx.calls, "set 1 VOLUME_LEVELER"), 0L);
        eq("蓝牙：只写曲线和对白增强", fx.calls, List.of("reset 1", "set 1 GEQ_BAND_GAINS=" + Arrays.toString(CURVE_INTS),
                "set 1 DIALOGUE_ENHANCER_ENABLE=false"));
        eq("蓝牙：日志", log, "device reset scene 1 eq; scene 1 user: dialog");

        // 4b. App 连 / 断一次会连着读好几次同一台设备：记录和设置一样就不恢复出厂（真机上见过 3–8 次）
        fx = phone();
        Map<Integer, FakePrefs> sb = new HashMap<>();
        for (int p = 0; p < 8; p++) sb.put(p, new FakePrefs());
        fx.setDapParameter(DIALOGUE_ENHANCER_ENABLE, false, 1);
        sb.get(1).put("dolby_dialogue_enabled", false);
        FakePrefs ear = new FakePrefs(), spk = new FakePrefs();
        DeviceMemoryFix.saveTo(ear, 1, sb.get(1));
        DeviceMemoryFix.saveTo(spk, 1, new FakePrefs());
        fx.calls.clear();
        for (int i = 0; i < 3; i++) {
            StringBuilder note = new StringBuilder();
            eq("同一台耳机第 " + (i + 1) + " 次", DeviceMemoryFix.restoreTo(ear, sb::get, note), 1);
            eq("同一台耳机第 " + (i + 1) + " 次：记下“一样”", note.toString(), " same");
            SceneFix.run(fx, sb::get, flag, 1, true, true);
        }
        eq("同一台耳机：一次都没恢复出厂", count(fx.calls, "reset"), 0L);
        eq("同一台耳机：对白增强一直是关", count(fx.calls, "set 1 DIALOGUE_ENHANCER_ENABLE=true"), 0L);
        eq("同一台耳机：没加标记", sb.get(1).contains(SceneFix.RESET), false);
        // 换到扬声器，SceneFix 还没来得及做，又读了一次扬声器：标记留着，只恢复一次
        eq("换到扬声器", DeviceMemoryFix.restoreTo(spk, sb::get), 1);
        StringBuilder note = new StringBuilder();
        DeviceMemoryFix.restoreTo(spk, sb::get, note);
        eq("又读扬声器：一样", note.toString(), " same");
        eq("又读扬声器：标记留着", sb.get(1).getBoolean(SceneFix.RESET, false), true);
        fx.calls.clear();
        SceneFix.run(fx, sb::get, flag, 1, true, true);
        DeviceMemoryFix.restoreTo(spk, sb::get);
        SceneFix.run(fx, sb::get, flag, 1, true, true);
        eq("扬声器：只恢复出厂一次", count(fx.calls, "reset 1"), 1L);
        eq("扬声器：对白增强回到出厂（开）", fx.get(1, DIALOGUE_ENHANCER_ENABLE), true);
        // 换回耳机：设置不一样了，照常恢复出厂再写回
        eq("换回耳机", DeviceMemoryFix.restoreTo(ear, sb::get), 1);
        fx.calls.clear();
        SceneFix.run(fx, sb::get, flag, 1, true, true);
        eq("换回耳机：恢复出厂一次", count(fx.calls, "reset 1"), 1L);
        eq("换回耳机：对白增强是关", fx.get(1, DIALOGUE_ENHANCER_ENABLE), false);
        // 记录里的场景不是当前场景、但设置一样：也不用恢复
        FakePrefs other = new FakePrefs();
        DeviceMemoryFix.saveTo(other, 6, new FakePrefs());
        eq("别的场景、设置一样", DeviceMemoryFix.restoreTo(other, sb::get), 6);
        eq("别的场景、设置一样：不加标记", sb.get(6).contains(SceneFix.RESET), false);

        // 5. 杜比服务没准备好：恢复失败时标记留着，下次再做
        fx = phone();
        fx.failReset = true;
        FakePrefs s5 = new FakePrefs().put(SceneFix.RESET, true);
        StringBuilder l5 = new StringBuilder();
        SceneFix.resetScene(fx, s5, 2, l5);
        eq("失败时标记留着", s5.contains(SceneFix.RESET), true);
        eq("失败日志", l5.toString().startsWith("device reset scene 2 fail"), true);

        // 6. 曲线文字的读法同原 App
        eq("空文字", SceneFix.gains(null).length, 0);
        eq("坏值跳过", SceneFix.gains("1,x,3,"), new int[]{1, 3});

        System.out.println("通过 " + ok + "，失败 " + bad);
        System.exit(bad);
    }
}
