package org.lunaris.dolby.audio;

import java.util.*;
import org.lunaris.dolby.DolbyConstants.DsParam;

/**
 * 测试用：代替原 App 的 DolbyAudioEffect，像杜比管理服务那样记着每个场景的出厂值和当前值。
 * 重置场景 = 当前值回到出厂值。每次写入都记进 calls，测试据此检查写了什么。
 */
public final class DolbyAudioEffect {
    public final Map<Integer, Map<DsParam, Object>> factory = new HashMap<>(), now = new HashMap<>();
    public final List<String> calls = new ArrayList<>();
    public boolean failGet, failReset;

    public void factory(int p, DsParam k, Object v) {
        factory.computeIfAbsent(p, x -> new HashMap<>()).put(k, v);
        now.computeIfAbsent(p, x -> new HashMap<>()).put(k, v);
    }

    void put(int p, DsParam k, Object v, String text) {
        now.computeIfAbsent(p, x -> new HashMap<>()).put(k, v);
        calls.add("set " + p + " " + k + "=" + text);
    }

    public Object get(int p, DsParam k) { return now.getOrDefault(p, Map.of()).get(k); }

    public final void setDapParameter(DsParam k, int v, int p) { put(p, k, v, String.valueOf(v)); }
    public final void setDapParameter(DsParam k, boolean v, int p) { put(p, k, v, String.valueOf(v)); }
    public final void setDapParameter(DsParam k, int[] v, int p) { put(p, k, v.clone(), Arrays.toString(v)); }

    public final int[] getDapParameter(DsParam k, int p) {
        if (failGet) throw new IllegalStateException("not ready");
        calls.add("get " + p + " " + k);
        Object v = get(p, k);
        return v instanceof int[] ? ((int[]) v).clone() : v instanceof Integer ? new int[]{(Integer) v} : new int[]{0};
    }

    public final int getDapParameterInt(DsParam k, int p) { return getDapParameter(k, p)[0]; }

    public final void resetProfileSpecificSettings(int p) {
        if (failReset) throw new IllegalStateException("not ready");
        calls.add("reset " + p);
        Map<DsParam, Object> f = new HashMap<>();
        for (Map.Entry<DsParam, Object> e : factory.getOrDefault(p, Map.of()).entrySet())
            f.put(e.getKey(), e.getValue() instanceof int[] ? ((int[]) e.getValue()).clone() : e.getValue());
        now.put(p, f);
    }
}
