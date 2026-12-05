package org.lunaris.dolby.data;

import android.content.SharedPreferences;

/** 编译用占位：原 App 的 DolbyRepository，只列 DeviceMemoryFix 用到的方法。不打进 App。 */
public final class DolbyRepository {
    public final int getCurrentProfile() { throw new UnsupportedOperationException(); }
    public final SharedPreferences getProfilePrefs$app(int profile) { throw new UnsupportedOperationException(); }
    public final void setCurrentProfile(int profile) { throw new UnsupportedOperationException(); }
}
