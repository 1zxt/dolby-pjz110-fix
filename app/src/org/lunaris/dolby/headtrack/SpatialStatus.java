package org.lunaris.dolby.headtrack;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 解析 dumpsys media.audio_policy 里的 Spatializer 状态头。不依赖安卓类，可在电脑上单测。 */
public final class SpatialStatus {
    public boolean spatialEnabled;
    public boolean headTrackingSupported;
    public boolean headTrackingEnabled;   // 用户开启了头部追踪（Desired != DISABLED）
    public boolean headTrackingActive;    // 当前正在实时追踪（Actual != DISABLED/STATIC）
    public int activeTracks;
    public int headSensorHandle = -1;
    public String desiredMode = "DISABLED";
    public String actualMode = "DISABLED";
    public long autoRecenterWindowMs = 6000L;
    public float autoRecenterThresholdRad = 0.18326f; // ~10.5°
    public String lastRecenterEvent = "";

    private static final Pattern LEVEL = Pattern.compile("mLevel:\\s*([A-Z0-9_]+)");
    private static final Pattern DESIRED = Pattern.compile("Desired:\\s*([A-Z0-9_]+)");
    private static final Pattern ACTUAL = Pattern.compile("Actual:?\\s*([A-Z0-9_]+)");
    private static final Pattern TRACKS = Pattern.compile("Num Active Tracks:\\s*(\\d+)");
    private static final Pattern HANDLE = Pattern.compile("HeadSensorHandle:\\s*0x([0-9a-fA-F]+)");
    private static final Pattern RECENTER_WIN = Pattern.compile("autoRecenterWindowDuration:\\s*([0-9.]+)");
    private static final Pattern RECENTER_THR = Pattern.compile("autoRecenterRotationalThreshold:\\s*([0-9.]+)");

    public static SpatialStatus parse(String dump) {
        SpatialStatus st = new SpatialStatus();
        if (dump == null || dump.isEmpty()) return st;
        for (String raw : dump.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            Matcher m = LEVEL.matcher(line);
            if (m.find()) {
                st.spatialEnabled = !"NONE".equals(m.group(1));
            }
            if (line.contains("mSupportsHeadTracking:")) {
                st.headTrackingSupported = line.contains("true");
            }
            m = DESIRED.matcher(line);
            if (m.find()) {
                st.desiredMode = m.group(1);
                st.headTrackingEnabled = isTrackingMode(st.desiredMode);
            }
            m = ACTUAL.matcher(line);
            if (m.find()) {
                st.actualMode = m.group(1);
                st.headTrackingActive = isTrackingMode(st.actualMode);
            }
            m = TRACKS.matcher(line);
            if (m.find()) {
                st.activeTracks = Integer.parseInt(m.group(1));
            }
            m = HANDLE.matcher(line);
            if (m.find()) {
                try {
                    st.headSensorHandle = (int) Long.parseLong(m.group(1), 16);
                } catch (NumberFormatException ignored) {
                }
            }
            m = RECENTER_WIN.matcher(line);
            if (m.find()) {
                try {
                    long ms = (long) Double.parseDouble(m.group(1));
                    if (ms >= 1000L && ms <= 30000L) st.autoRecenterWindowMs = ms;
                } catch (NumberFormatException ignored) {
                }
            }
            m = RECENTER_THR.matcher(line);
            if (m.find()) {
                try {
                    float rad = Float.parseFloat(m.group(1));
                    if (rad > 0.02f && rad < 1.5f) st.autoRecenterThresholdRad = rad;
                } catch (NumberFormatException ignored) {
                }
            }
            if (line.startsWith("LastRecenterHead:")) {
                st.lastRecenterEvent = line.substring("LastRecenterHead:".length()).trim();
            }
        }
        return st;
    }

    private static boolean isTrackingMode(String mode) {
        return mode != null
                && !"DISABLED".equals(mode)
                && !"STATIC".equals(mode)
                && !"OTHER".equals(mode)
                && (mode.contains("RELATIVE") || mode.contains("WORLD") || mode.contains("SCREEN"));
    }

    /** 决定 Dock 栏是否应该出现头部追踪入口。 */
    public boolean shouldShowDock() {
        return spatialEnabled && (headTrackingEnabled || headTrackingActive);
    }
}
