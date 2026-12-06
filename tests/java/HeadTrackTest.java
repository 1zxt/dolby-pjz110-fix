package org.lunaris.dolby.headtrack;

import java.util.List;

/** 电脑端单测：SpatialStatus 解析、ChannelLayout 坐标映射、QuatMath 旋转互逆性、HeadMesh 外法线一致性。 */
public final class HeadTrackTest {
    private static int pass, fail;

    private static void check(String name, boolean cond) {
        if (cond) {
            pass++;
            System.out.println("通过 " + name);
        } else {
            fail++;
            System.out.println("失败 " + name);
        }
    }

    private static boolean near(float a, float b, float eps) {
        return Math.abs(a - b) <= eps;
    }

    public static void main(String[] args) {
        testSpatialStatus();
        testChannelLayout();
        testQuatMath();
        testChannelLock();
        testHeadMesh();
        System.out.println("头部追踪合计：通过 " + pass + "，失败 " + fail);
        if (fail != 0) System.exit(1);
    }

    private static void testSpatialStatus() {
        String live = " Spatializer:\n"
                + "  Supported levels: [ NONE MULTICHANNEL BED_PLUS_OBJECTS], mLevel: MULTICHANNEL\n"
                + "  mHeadTrackingModes: [ DISABLED RELATIVE_WORLD], Desired: WORLD_RELATIVE, Actual RELATIVE_WORLD\n"
                + "  mSupportsHeadTracking: true\n"
                + "  Num Active Tracks: 1\n"
                + "  HeadSensorHandle: 0x01000002\n"
                + "    autoRecenterWindowDuration: 6000.0000 ms\n"
                + "    autoRecenterRotationalThreshold: 0.183260 radians\n"
                + "LastRecenterHead: 12-06 13:30:12.780 recenter Head from calculate: head movement\n";
        SpatialStatus st = SpatialStatus.parse(live);
        check("SpatialStatus 实时追踪与自动回正参数解析",
                st.spatialEnabled && st.headTrackingSupported && st.headTrackingEnabled
                        && st.headTrackingActive && st.shouldShowDock()
                        && st.activeTracks == 1 && st.headSensorHandle == 0x01000002
                        && st.autoRecenterWindowMs == 6000L
                        && near(st.autoRecenterThresholdRad, 0.18326f, 1e-4f)
                        && st.lastRecenterEvent.contains("13:30:12.780"));

        String paused = " Spatializer:\n"
                + "  mLevel: MULTICHANNEL\n"
                + "  Desired: WORLD_RELATIVE, Actual STATIC\n"
                + "  mSupportsHeadTracking: true\n"
                + "  Num Active Tracks: 0\n";
        SpatialStatus stPaused = SpatialStatus.parse(paused);
        check("SpatialStatus 暂停但头部追踪开着仍显示 Dock",
                stPaused.spatialEnabled && stPaused.headTrackingEnabled && !stPaused.headTrackingActive
                        && stPaused.shouldShowDock());

        String off = " Spatializer:\n"
                + "  mLevel: MULTICHANNEL\n"
                + "  Desired: DISABLED, Actual DISABLED\n"
                + "  mSupportsHeadTracking: true\n";
        SpatialStatus stOff = SpatialStatus.parse(off);
        check("SpatialStatus 仅开空间音频未开头部追踪不显示 Dock",
                stOff.spatialEnabled && !stOff.headTrackingEnabled && !stOff.shouldShowDock());

        String none = " Spatializer:\n  mLevel: NONE\n  Desired: WORLD_RELATIVE, Actual DISABLED\n";
        check("SpatialStatus 空间音频关闭时不显示 Dock", !SpatialStatus.parse(none).shouldShowDock());
    }

    private static void testChannelLayout() {
        List<ChannelLayout.Speaker> ch714 = ChannelLayout.fromMask(ChannelLayout.MASK_7_1_4);
        int active714 = 0, heights = 0;
        for (ChannelLayout.Speaker s : ch714) {
            if (s.active) active714++;
            if (s.active && s.tier == ChannelLayout.TIER_HEIGHT) heights++;
        }
        check("ChannelLayout 7.1.4 共 12 激活声道含 4 天空", active714 == 12 && heights == 4);
        check("ChannelLayout 7.1.4 标签", "7.1.4".equals(ChannelLayout.layoutLabel(ChannelLayout.MASK_7_1_4)));

        List<ChannelLayout.Speaker> ch51 = ChannelLayout.fromMask(0x3fL);
        int active51 = 0;
        boolean hasSurround110 = false;
        for (ChannelLayout.Speaker s : ch51) {
            if (s.active) active51++;
            if (s.active && "Ls".equals(s.code) && near(s.azimuthDeg, -110f, 0.1f)) hasSurround110 = true;
        }
        check("ChannelLayout 5.1 映射 6 声道且环绕摆位 110°", active51 == 6 && hasSurround110);
        check("ChannelLayout 5.1 标签", "5.1".equals(ChannelLayout.layoutLabel(0x3fL)));
        check("ChannelLayout 2.0 标签", "2.0".equals(ChannelLayout.layoutLabel(0x3L)));
        check("ChannelLayout 空掩码默认 7.1.4", "7.1.4".equals(ChannelLayout.layoutLabel(0L)));
    }

    private static void testQuatMath() {
        float[] q = new float[4], deg = new float[3];
        QuatMath.fromEulerDeg(32f, -15f, 8f, q);
        QuatMath.toEulerDeg(q, deg);
        check("QuatMath 欧拉角往返一致",
                near(deg[0], 32f, 0.1f) && near(deg[1], -15f, 0.1f) && near(deg[2], 8f, 0.1f));

        // 传感器正 Z 旋转 90°（左转头） -> 世界系 yaw = +90°
        QuatMath.fromHeadTrackerVec(0f, 0f, (float) (Math.PI * 0.5), q);
        QuatMath.toEulerDeg(q, deg);
        check("QuatMath 传感器左转头对应 +90° Yaw", near(deg[0], 90f, 0.2f) && near(deg[1], 0f, 0.2f));

        // 传感器正 Y 旋转 25°（+Y=左耳，正转=低头） -> 世界系 pitch = -25°
        QuatMath.fromHeadTrackerVec(0f, (float) Math.toRadians(25.0), 0f, q);
        QuatMath.toEulerDeg(q, deg);
        check("QuatMath 传感器低头对应 -25° Pitch", near(deg[1], -25f, 0.2f) && near(deg[0], 0f, 0.2f) && near(deg[2], 0f, 0.2f));

        // 传感器负 Y 旋转 25°（抬头） -> 世界系 pitch = +25°
        QuatMath.fromHeadTrackerVec(0f, (float) Math.toRadians(-25.0), 0f, q);
        QuatMath.toEulerDeg(q, deg);
        check("QuatMath 传感器抬头对应 +25° Pitch", near(deg[1], 25f, 0.2f) && near(deg[0], 0f, 0.2f) && near(deg[2], 0f, 0.2f));

        // 传感器正 X 旋转 20°（+X=鼻尖，正转=右耳下倾） -> 世界系 roll = +20°
        QuatMath.fromHeadTrackerVec((float) Math.toRadians(20.0), 0f, 0f, q);
        QuatMath.toEulerDeg(q, deg);
        check("QuatMath 传感器右倾对应 +20° Roll", near(deg[2], 20f, 0.2f) && near(deg[0], 0f, 0.2f) && near(deg[1], 0f, 0.2f));

        // 相对归中：ref == cur -> 0°
        float[] rel = new float[4];
        QuatMath.relative(q, q, rel);
        QuatMath.toEulerDeg(rel, deg);
        check("QuatMath 归中后相对角归零", near(deg[0], 0f, 0.05f) && near(deg[1], 0f, 0.05f) && near(deg[2], 0f, 0.05f));

        // 四元数夹角计算
        float[] qa = new float[4], qb = new float[4];
        QuatMath.fromEulerDeg(0f, 0f, 0f, qa);
        QuatMath.fromEulerDeg(30f, 0f, 0f, qb);
        check("QuatMath 夹角计算准确", near((float) Math.toDegrees(QuatMath.angleBetween(qa, qb)), 30f, 0.1f));

        // fromHeadTrackerVec <-> toHeadTrackerVec 严格互逆（含复合三轴）
        float[] vIn = new float[] { 0.28f, -0.41f, 0.73f };
        float[] qRt = new float[4], vOut = new float[3];
        QuatMath.fromHeadTrackerVec(vIn[0], vIn[1], vIn[2], qRt);
        QuatMath.toHeadTrackerVec(qRt, vOut);
        check("QuatMath 头追轴角往返互逆",
                near(vIn[0], vOut[0], 1e-4f) && near(vIn[1], vOut[1], 1e-4f) && near(vIn[2], vOut[2], 1e-4f));
    }

    /** 锁定声道 = 头转向它：把声道方向变换到头部坐标系后应在正前方（-Z），仰角超过 45° 的只差被截掉的那部分。 */
    private static void testChannelLock() {
        float[] q = new float[4];
        float[] m = new float[9];
        float[] c = new float[4];
        boolean allFront = true;
        String bad = "";
        for (ChannelLayout.Speaker sp : ChannelLayout.fromMask(ChannelLayout.MASK_7_1_4)) {
            if (!ChannelLayout.lockable(sp)) continue;
            QuatMath.fromEulerDeg(ChannelLayout.faceYawDeg(sp), ChannelLayout.facePitchDeg(sp), 0f, q);
            QuatMath.conjugate(q, c);              // 与 3D 视图一致：headToStage = conj(stageToHead)
            QuatMath.toMatrix3(c, m);
            float hx = m[0] * sp.ux + m[1] * sp.uy + m[2] * sp.uz;
            float hy = m[3] * sp.ux + m[4] * sp.uy + m[5] * sp.uz;
            float hz = m[6] * sp.ux + m[7] * sp.uy + m[8] * sp.uz;
            if (!(near(hx, 0f, 0.01f) && near(hy, 0f, 0.01f) && near(hz, -1f, 0.01f))) {
                allFront = false;
                bad += sp.code + " ";
            }
        }
        check("声道锁定：转头后被锁声道正对鼻尖" + (bad.isEmpty() ? "" : "（偏了：" + bad.trim() + "）"), allFront);
        boolean lfeSkipped = true;
        for (ChannelLayout.Speaker sp : ChannelLayout.fromMask(ChannelLayout.MASK_7_1_4)) {
            if (sp.bit == ChannelLayout.BIT_LFE) lfeSkipped = !ChannelLayout.lockable(sp);
        }
        check("声道锁定：LFE 只高亮不锁定", lfeSkipped);
        ChannelLayout.Speaker l = ChannelLayout.REFERENCE_7_1_4[0];
        check("声道锁定：左前声道对应向左转 30°", near(ChannelLayout.faceYawDeg(l), 30f, 0.01f));
        // 推给耳机的是 conj(q)，往返后仍是同一个转角
        QuatMath.fromEulerDeg(ChannelLayout.faceYawDeg(l), 0f, 0f, q);
        QuatMath.conjugate(q, c);
        float[] v = new float[3];
        QuatMath.toHeadTrackerVec(c, v);
        QuatMath.fromHeadTrackerVec(v[0], v[1], v[2], q);
        float[] deg = new float[3];
        QuatMath.toEulerDeg(q, deg);
        check("声道锁定：推给耳机的变换往返一致（-30° Yaw）", near(deg[0], -30f, 0.2f));
    }

    private static void testHeadMesh() {
        HeadMesh m = HeadMesh.create();
        check("HeadMesh 顶点与三角数充足", m.vertexCount > 3000 && m.triCount > 5000);
        // 核对主体、双耳与 TWS 耳机各材质外法线朝向
        double[] dotSum = new double[5];
        int[] cnt = new int[5];
        for (int i = 0; i < m.vertexCount; i++) {
            int k = i * 3;
            float px = m.pos[k], py = m.pos[k + 1], pz = m.pos[k + 2];
            float nx = m.norm[k], ny = m.norm[k + 1], nz = m.norm[k + 2];
            int mt = m.mat[i];
            float cx = 0f, cy = 0f, cz = 0f;
            if (mt == HeadMesh.MAT_EAR) {
                cx = px >= 0f ? 0.49f : -0.49f;
                cy = -0.015f;
                cz = 0.045f;
            } else if (mt >= HeadMesh.MAT_TWS_BODY) {
                cx = px >= 0f ? 0.58f : -0.58f;
                cy = py < -0.10f ? py : -0.044f;
                cz = py < -0.10f ? pz + 0.01f : 0.015f;
            }
            dotSum[mt] += (px - cx) * nx + (py - cy) * ny + (pz - cz) * nz;
            cnt[mt]++;
        }
        check("HeadMesh 标准椭圆头主体外法线正确", cnt[0] > 0 && dotSum[0] > 0);
        check("HeadMesh 雕塑双耳外法线正确", cnt[1] > 0 && dotSum[1] > 0);
        check("HeadMesh TWS 耳机主体外法线正确", cnt[2] > 0 && dotSum[2] > 0);
        check("HeadMesh TWS 硅胶耳塞外法线正确", cnt[3] > 0 && dotSum[3] > 0);
        check("HeadMesh TWS 金属饰环外法线正确", cnt[4] > 0 && dotSum[4] > 0);
    }
}
