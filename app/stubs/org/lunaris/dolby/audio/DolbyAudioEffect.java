package org.lunaris.dolby.audio;
import org.lunaris.dolby.DolbyConstants.DsParam;
/** 编译用：原 App 里的同名类（Kotlin），只列 SceneFix 用到的方法。 */
public final class DolbyAudioEffect {
public final void setDapParameter(DsParam p, int v, int profile) {}
public final void setDapParameter(DsParam p, boolean v, int profile) {}
public final void setDapParameter(DsParam p, int[] v, int profile) {}
public final int[] getDapParameter(DsParam p, int profile) { return null; }
public final int getDapParameterInt(DsParam p, int profile) { return 0; }
public final void resetProfileSpecificSettings(int profile) {}
}
