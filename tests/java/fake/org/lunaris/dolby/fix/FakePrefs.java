package org.lunaris.dolby.fix;

import android.content.SharedPreferences;
import java.util.*;

/** 测试用的 SharedPreferences：数据放在内存里。 */
public final class FakePrefs implements SharedPreferences {
    public final Map<String, Object> m = new HashMap<>();

    public FakePrefs put(String k, Object v) { m.put(k, v); return this; }

    public Map<String, ?> getAll() { return m; }
    public String getString(String k, String d) { return m.containsKey(k) ? (String) m.get(k) : d; }
    @SuppressWarnings("unchecked")
    public Set<String> getStringSet(String k, Set<String> d) { return m.containsKey(k) ? (Set<String>) m.get(k) : d; }
    public int getInt(String k, int d) { return m.containsKey(k) ? (Integer) m.get(k) : d; }
    public long getLong(String k, long d) { return m.containsKey(k) ? (Long) m.get(k) : d; }
    public float getFloat(String k, float d) { return m.containsKey(k) ? (Float) m.get(k) : d; }
    public boolean getBoolean(String k, boolean d) { return m.containsKey(k) ? (Boolean) m.get(k) : d; }
    public boolean contains(String k) { return m.containsKey(k); }
    public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}
    public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}

    public Editor edit() {
        Map<String, Object> pending = new HashMap<>();
        Set<String> gone = new HashSet<>();
        boolean[] clear = {false};
        return new Editor() {
            public Editor putString(String k, String v) { pending.put(k, v); return this; }
            public Editor putStringSet(String k, Set<String> v) { pending.put(k, v); return this; }
            public Editor putInt(String k, int v) { pending.put(k, v); return this; }
            public Editor putLong(String k, long v) { pending.put(k, v); return this; }
            public Editor putFloat(String k, float v) { pending.put(k, v); return this; }
            public Editor putBoolean(String k, boolean v) { pending.put(k, v); return this; }
            public Editor remove(String k) { gone.add(k); return this; }
            public Editor clear() { clear[0] = true; return this; }
            public boolean commit() {
                if (clear[0]) m.clear();
                for (String k : gone) m.remove(k);
                m.putAll(pending);
                return true;
            }
            public void apply() { commit(); }
        };
    }
}
