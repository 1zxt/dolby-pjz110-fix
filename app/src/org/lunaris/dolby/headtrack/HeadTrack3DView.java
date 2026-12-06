package org.lunaris.dolby.headtrack;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import java.util.List;

/**
 * 双层斐波那契球面点阵（内实外虚）+ 声源定向高亮（Sound-Reactive Glow）+ 半透明磨砂标准椭圆人头（垂直 TWS 耳机）。
 * - 整洁有序的斐波那契球面双层结构（内实 240 点 + 外虚 180 点），平时全部保持暗灰微光不杂乱
 * - 声源发声/播放时，对应声道区域的球面点阵向外微幅凸起并泛起三层渐变光，一眼看懂声音方位
 * - 默认头部固定锁定、点阵随头转动；支持底部开关反切为“声场固定、头模转动”
 */
public final class HeadTrack3DView extends View {
    public static final int CAM_FRONT_CENTER = 0; // 正面中置：相机在中置声道方向正对听者
    public static final int CAM_STAGE_BACK = 1;  // 后上听音位
    public static final int CAM_TOP_RADAR = 2;   // 顶视声场雷达

    public interface Listener {
        void onSimEulerChanged(float yawDeg, float pitchDeg, float rollDeg);
        void onSpeakerSelected(ChannelLayout.Speaker speaker);
    }

    private static final int INNER_DOTS = 240; // 内实层斐波那契点
    private static final int OUTER_DOTS = 180; // 外虚层斐波那契点
    private static final int TOTAL_DOTS = INNER_DOTS + OUTER_DOTS;
    private static final float R_INNER = 1.64f;
    private static final float R_OUTER = 1.98f;

    private final HeadMesh mesh = HeadMesh.create();
    private final Paint meshPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint spritePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmpRect = new RectF();
    private final RectF badgeRect = new RectF();

    // 预烘焙贴图：柔光晕（发声区光晕、外层虚点）
    private final Bitmap spriteBokeh;
    private final Bitmap spriteDot;   // 实心圆点（只有边缘 1px 抗锯齿，不带光晕），静止点阵用它才干净

    // 预分配每帧头模缓冲（零 GC 分配）
    private final float[] vCamX, vCamY, vCamZ;
    private final float[] vScrX, vScrY;
    private final int[] vFrontColor, vBackColor;
    private final int[] frontTri, backTri;
    private final float[] frontZ, backZ;
    private final float[] drawVerts;
    private final int[] drawColors;

    // 预生成双层斐波那契球面单位方向
    private final float[] dotUX = new float[TOTAL_DOTS];
    private final float[] dotUY = new float[TOTAL_DOTS];
    private final float[] dotUZ = new float[TOTAL_DOTS];
    private final boolean[] dotOuter = new boolean[TOTAL_DOTS];
    private final float[] dotSX = new float[TOTAL_DOTS];
    private final float[] dotSY = new float[TOTAL_DOTS];
    private final float[] dotCZ = new float[TOTAL_DOTS];
    private final float[] dotEnergy = new float[TOTAL_DOTS];
    private final int[] dotAccent = new int[TOTAL_DOTS]; // 0 暗灰, 1 水平主声源渐变, 2 天空声源渐变
    private final int[] dotOrder = new int[TOTAL_DOTS];

    // 姿态与相机状态
    private final float[] headQ = new float[] { 1f, 0f, 0f, 0f };
    private final float[] renderQ = new float[] { 1f, 0f, 0f, 0f };
    private final float[] headMat = new float[9];
    private final float[] stageMat = new float[9];
    private final float[] headToStageMat = new float[9];
    private final float[] camMat = new float[9];
    private final float[] tmpQ = new float[4];

    private int cameraPreset = CAM_FRONT_CENTER;
    private float curCamYaw = 180f, curCamPitch = 8f;
    private float userCamYawOff = 0f, userCamPitchOff = 0f;
    private boolean headLockedView = true; // 默认：头部固定锁定，点阵随头转动
    private boolean simMode = false;
    private boolean autoDemo = false;
    private boolean audioPlaying = false;
    private boolean active = false;
    private float simYaw = 0f, simPitch = 0f, simRoll = 0f;
    private long demoStartMs = 0L;

    // 声道状态与每声道实时发声强度（Sound-Reactive Envelope）
    private List<ChannelLayout.Speaker> speakers = ChannelLayout.fromMask(0L);
    private final float[] spScrX = new float[20];
    private final float[] spScrY = new float[20];
    private final float[] spCamZ = new float[20];
    private final float[] spLevel = new float[20]; // 0..1 当前声道发声激励强度
    private final float[] spHitL = new float[20];
    private final float[] spHitT = new float[20];
    private final float[] spHitR = new float[20];
    private final float[] spHitB = new float[20];
    // 每帧先排好的胶囊位置与字号（点阵绘制前算好，用来让开胶囊）
    private final float[] spBadgeL = new float[20];
    private final float[] spBadgeT = new float[20];
    private final float[] spBadgeR = new float[20];
    private final float[] spBadgeB = new float[20];
    private final float[] spTextSize = new float[20];
    private float maxSpLevel = 0f;   // 本帧最强的声道能量：有明显声源时把静止点阵整体压暗一点，突出它
    private final float[] curEulerDeg = new float[3];
    private final int[] spOrder = new int[20];
    private int lastSpCount = 0;
    private long selectedSpeakerBit = 0L;

    // Material You 协调色板
    private int colBg = 0xFF1E1F24;
    private int colPrimary = 0xFFAAC7FF;
    private int colOnPrimary = 0xFF0A305F;
    private int colPrimaryContainer = 0xFF284777;
    private int colTertiary = 0xFFDDBCE0;
    private int colSurfaceHighest = 0xFF35363C;
    private int colOnSurface = 0xFFE3E2E6;
    private int colOnSurfaceVariant = 0xFFC4C6D0;
    private int colOutline = 0xFF44474F;
    private boolean darkTheme = true;

    // 点阵色板：静止色取自主题（onSurfaceVariant 往背景退一点），发声色按 9 级连续过渡，不再三段跳色
    private static final int LUT_STEPS = 9;
    private PorterDuffColorFilter cfRest, cfCoreWhite;
    private final PorterDuffColorFilter[] lutBed = new PorterDuffColorFilter[LUT_STEPS];
    private final PorterDuffColorFilter[] lutHeight = new PorterDuffColorFilter[LUT_STEPS];
    private int cachedW, cachedH;
    private RadialGradient bgGlow;

    // 触控状态
    private float downX, downY, lastX, lastY;
    private boolean dragging;
    private long lastTapMs;
    private Listener listener;
    // 声道锁定：点击胶囊后把（模拟的）头转向该声道，耳机联动时声场也一起转过去。LFE 没有方向，只高亮不锁定。
    private boolean lockActive = false;
    private float lockYaw = 0f, lockPitch = 0f;
    // 手动拖拽与自动演示互相独立：演示开着时拖动会暂时接管，停手 DEMO_RESUME_MS 后演示从当前角度平滑接着走
    private static final long DEMO_RESUME_MS = 1400L;
    private long manualHoldUntilMs = 0L;
    private boolean demoNeedsResync = true;
    private final float[] pTmp = new float[3];

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!active) return;
            invalidate();
            postOnAnimation(this);
        }
    };

    public HeadTrack3DView(Context context) {
        super(context);
        int vc = mesh.vertexCount;
        int tc = mesh.triCount;
        vCamX = new float[vc];
        vCamY = new float[vc];
        vCamZ = new float[vc];
        vScrX = new float[vc];
        vScrY = new float[vc];
        vFrontColor = new int[vc];
        vBackColor = new int[vc];
        frontTri = new int[tc];
        backTri = new int[tc];
        frontZ = new float[tc];
        backZ = new float[tc];
        drawVerts = new float[tc * 6];
        drawColors = new int[tc * 3];

        spriteBokeh = bakeGlowSprite(64, true);
        spriteDot = bakeDotSprite(32);
        buildDualFibonacciSphere();
        rebuildColorFilters();

        meshPaint.setStyle(Paint.Style.FILL);
        fillPaint.setStyle(Paint.Style.FILL);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeCap(Paint.Cap.ROUND);
        ringPaint.setStrokeJoin(Paint.Join.ROUND);
        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setFakeBoldText(true);
    }

    private static Bitmap bakeGlowSprite(int size, boolean bokeh) {
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        int[] px = new int[size * size];
        float half = (size - 1) * 0.5f;
        for (int y = 0; y < size; y++) {
            float dy = (y - half) / half;
            for (int x = 0; x < size; x++) {
                float dx = (x - half) / half;
                float r2 = dx * dx + dy * dy;
                if (r2 >= 1f) {
                    px[y * size + x] = 0;
                    continue;
                }
                float r = (float) Math.sqrt(r2);
                float a;
                if (bokeh) {
                    float s = 1f - r;
                    a = (float) Math.exp(-r2 * 3.8f) * s * s * 0.94f;
                } else {
                    float core = (float) Math.exp(-r2 * 14.5f);
                    float halo = (float) Math.exp(-r2 * 4.4f) * 0.42f;
                    float edge = QuatMath.clamp(1f - r, 0f, 1f);
                    a = QuatMath.clamp((core + halo) * (float) Math.pow(edge, 0.55), 0f, 1f);
                }
                int ai = Math.max(0, Math.min(255, (int) (a * 255f + 0.5f)));
                px[y * size + x] = (ai << 24) | 0x00FFFFFF;
            }
        }
        bmp.setPixels(px, 0, size, 0, 0, size, size);
        return bmp;
    }

    private static Bitmap bakeDotSprite(int size) {
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        int[] px = new int[size * size];
        float half = size * 0.5f;
        float edge = 1.5f / half;   // 约 1.5px 的抗锯齿边
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                float dx = (x + 0.5f - half) / half, dy = (y + 0.5f - half) / half;
                float r = (float) Math.sqrt(dx * dx + dy * dy);
                float a = QuatMath.clamp((1f - r) / edge, 0f, 1f);
                px[y * size + x] = ((int) (a * 255f + 0.5f) << 24) | 0x00FFFFFF;
            }
        }
        bmp.setPixels(px, 0, size, 0, 0, size, size);
        return bmp;
    }

    private void buildDualFibonacciSphere() {
        final double goldenAngle = Math.PI * (3.0 - Math.sqrt(5.0));
        for (int i = 0; i < INNER_DOTS; i++) {
            double y = 1.0 - 2.0 * (i + 0.5) / INNER_DOTS;
            double rad = Math.sqrt(Math.max(0.0, 1.0 - y * y));
            double theta = goldenAngle * i;
            dotUX[i] = (float) (Math.cos(theta) * rad);
            dotUY[i] = (float) y;
            dotUZ[i] = (float) (Math.sin(theta) * rad);
            dotOuter[i] = false;
        }
        for (int i = 0; i < OUTER_DOTS; i++) {
            int idx = INNER_DOTS + i;
            double y = 1.0 - 2.0 * (i + 0.5) / OUTER_DOTS;
            double rad = Math.sqrt(Math.max(0.0, 1.0 - y * y));
            double theta = goldenAngle * i + 1.18;
            dotUX[idx] = (float) (Math.cos(theta) * rad);
            dotUY[idx] = (float) y;
            dotUZ[idx] = (float) (Math.sin(theta) * rad);
            dotOuter[idx] = true;
        }
    }

    private void rebuildColorFilters() {
        int rest = blendColor(colOnSurfaceVariant, colBg, darkTheme ? 0.18f : 0.12f);
        int bedBright = darkTheme
                ? blendColor(colPrimary, 0xFF88CCFF, 0.40f)
                : blendColor(colPrimary, 0xFF2858C8, 0.40f);
        int heightBright = darkTheme
                ? blendColor(colTertiary, 0xFFD9B8FF, 0.45f)
                : blendColor(colTertiary, 0xFF7A48C4, 0.45f);
        cfRest = new PorterDuffColorFilter(rest, PorterDuff.Mode.SRC_IN);
        for (int i = 0; i < LUT_STEPS; i++) {
            float t = i / (float) (LUT_STEPS - 1);
            float k = 1f - (1f - t) * (1f - t);   // 前段变色快，低能量也能看出方向
            lutBed[i] = new PorterDuffColorFilter(blendColor(rest, bedBright, k), PorterDuff.Mode.SRC_IN);
            lutHeight[i] = new PorterDuffColorFilter(blendColor(rest, heightBright, k), PorterDuff.Mode.SRC_IN);
        }
        cfCoreWhite = new PorterDuffColorFilter(darkTheme ? 0xFFF7FBFF : 0xFFFFFFFF, PorterDuff.Mode.SRC_IN);
    }

    private PorterDuffColorFilter energyFilter(int kind, float e) {
        if (kind == 0 || e < 0.06f) return cfRest;
        int idx = Math.max(1, Math.min(LUT_STEPS - 1, Math.round(e * (LUT_STEPS - 1))));
        return kind == 2 ? lutHeight[idx] : lutBed[idx];
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public void setPalette(int bg, int primary, int onPrimary, int primaryContainer,
            int tertiary, int surfaceHighest, int onSurface, int onSurfaceVariant,
            int outline, boolean dark) {
        boolean changed = (this.colPrimary != primary || this.colTertiary != tertiary
                || this.colBg != bg || this.darkTheme != dark || this.colOnSurfaceVariant != onSurfaceVariant);
        this.colBg = bg;
        this.colPrimary = primary;
        this.colOnPrimary = onPrimary;
        this.colPrimaryContainer = primaryContainer;
        this.colTertiary = tertiary;
        this.colSurfaceHighest = surfaceHighest;
        this.colOnSurface = onSurface;
        this.colOnSurfaceVariant = onSurfaceVariant;
        this.colOutline = outline;
        this.darkTheme = dark;
        if (changed) {
            bgGlow = null;
            rebuildColorFilters();
        }
        invalidate();
    }

    public void setHeadQuaternion(float w, float x, float y, float z) {
        if (simMode || autoDemo) return;
        headQ[0] = w; headQ[1] = x; headQ[2] = y; headQ[3] = z;
        QuatMath.normalize(headQ);
    }

    public void setSimEuler(float yawDeg, float pitchDeg, float rollDeg) {
        this.simYaw = yawDeg;
        this.simPitch = pitchDeg;
        this.simRoll = rollDeg;
        if (autoDemo) demoNeedsResync = true;   // 演示中归中：从 0° 接着演示
        if (simMode && !autoDemo) {
            QuatMath.fromEulerDeg(simYaw, simPitch, simRoll, headQ);
            invalidate();
        }
    }

    /** 当前是否锁定了某个有方向的声道。 */
    public boolean isLocked() {
        return lockActive;
    }

    /** 锁定声道对应的头部朝向（度）：[yaw, pitch]，yaw 正=左转，pitch 正=抬头。 */
    public void getLockEuler(float[] out) {
        out[0] = lockYaw;
        out[1] = lockPitch;
    }

    /** 当前模拟姿态（度）：[yaw, pitch, roll]。 */
    public void getSimEuler(float[] out) {
        out[0] = simYaw;
        out[1] = simPitch;
        out[2] = simRoll;
    }

    /** 解除声道锁定与高亮（不回调 listener，由调用方自己更新界面）。 */
    public void clearLock() {
        lockActive = false;
        selectedSpeakerBit = 0L;
        invalidate();
    }

    private void unlockByUser() {
        if (selectedSpeakerBit == 0L && !lockActive) return;
        clearLock();
        if (listener != null) listener.onSpeakerSelected(null);
    }

    public void setModes(boolean sim, boolean demo, int camPreset, boolean headLocked) {
        boolean demoJustOn = demo && !this.autoDemo;
        this.simMode = sim;
        this.autoDemo = demo;
        if (this.cameraPreset != camPreset) {
            this.cameraPreset = camPreset;
            this.userCamYawOff = 0f;
            this.userCamPitchOff = 0f;
        }
        this.headLockedView = headLocked;
        if (demoJustOn) demoNeedsResync = true;
        if (sim && !demo) {
            QuatMath.fromEulerDeg(simYaw, simPitch, simRoll, headQ);
        }
        invalidate();
    }

    public void setAudioPlaying(boolean playing) {
        this.audioPlaying = playing;
        invalidate();
    }

    private long currentMask = -1L;

    /**
     * 声道掩码变化时才重建声道列表（页面每 2 秒刷新一次状态，以前每次都换新列表，
     * 点击命中用的是上一帧的下标，换表那一刻可能对不上）。
     * 锁定 / 高亮的声道在新格式里没有了，就解除并通知页面（否则全部点阵变暗、耳机还停在旧方向）。
     */
    public void setChannelMask(long mask) {
        if (mask == currentMask) return;
        currentMask = mask;
        this.speakers = ChannelLayout.fromMask(mask);
        lastSpCount = 0;   // 旧热区作废，等下一帧重新计算
        if (selectedSpeakerBit != 0L) {
            boolean still = false;
            for (ChannelLayout.Speaker sp : speakers) {
                if (sp.bit == selectedSpeakerBit && sp.active) { still = true; break; }
            }
            if (!still) unlockByUser();
        }
        invalidate();
    }

    public void setActive(boolean on) {
        if (this.active == on) return;
        this.active = on;
        removeCallbacks(ticker);
        if (on) {
            if (autoDemo) demoNeedsResync = true;
            postOnAnimation(ticker);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        setActive(false);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = x;
                downY = lastY = y;
                dragging = false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = x - lastX;
                float dy = y - lastY;
                float dist = (float) Math.hypot(x - downX, y - downY);
                if (dist > 8f * getResources().getDisplayMetrics().density) {
                    dragging = true;
                }
                if (dragging) {
                    if (simMode) {
                        unlockByUser();   // 手动拖头 = 放弃锁定，交还手指控制
                        manualHoldUntilMs = SystemClock.uptimeMillis() + DEMO_RESUME_MS;   // 演示中拖动：暂时接管，松手后演示从这里接着走
                        // 跟手：正在转的东西（头部固定时是点阵球，声场固定时是头）朝向镜头的那一面，跟着手指走。
                        // 方向按当前相机实时算，任何视角、两种模式都一致，不再按视角写死正负号。
                        simYaw = wrap180(simYaw + dragSign(true) * dx * 0.42f);
                        simPitch = QuatMath.clamp(simPitch + dragSign(false) * dy * 0.34f, -45f, 45f);
                        simRoll = QuatMath.clamp(simYaw * -0.05f, -15f, 15f);
                        QuatMath.fromEulerDeg(simYaw, simPitch, simRoll, headQ);
                        if (listener != null) listener.onSimEulerChanged(simYaw, simPitch, simRoll);
                    } else {
                        // 相机 yaw 增大时场景近侧向左移，所以取反：手往右拖，场景往右转（像拨地球仪）
                        userCamYawOff = wrap180(userCamYawOff - dx * 0.45f);
                        userCamPitchOff = QuatMath.clamp(userCamPitchOff + dy * 0.35f, -35f, 55f);
                    }
                    invalidate();
                }
                lastX = x;
                lastY = y;
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                if (!dragging && e.getActionMasked() == MotionEvent.ACTION_UP) {
                    long now = SystemClock.uptimeMillis();
                    if (now - lastTapMs < 280L) {
                        userCamYawOff = 0f;
                        userCamPitchOff = 0f;
                        if (simMode) {
                            unlockByUser();
                            manualHoldUntilMs = SystemClock.uptimeMillis() + DEMO_RESUME_MS;
                            simYaw = 0f; simPitch = 0f; simRoll = 0f;
                            QuatMath.identity(headQ);
                            if (listener != null) listener.onSimEulerChanged(0f, 0f, 0f);
                        }
                    } else {
                        hitTestSpeaker(x, y);
                    }
                    lastTapMs = now;
                    invalidate();
                }
                return true;
        }
        return super.onTouchEvent(e);
    }

    private void hitTestSpeaker(float tx, float ty) {
        float dp = getResources().getDisplayMetrics().density;
        int n = Math.min(lastSpCount, Math.min(speakers.size(), spScrX.length));
        ChannelLayout.Speaker hit = null;

        // 1) 优先按从近到远顺序命中真实“锚点+胶囊标签”完整点击区域（点击胶囊或圆环都能精准触发）
        for (int k = n - 1; k >= 0; k--) {
            int i = spOrder[k];
            ChannelLayout.Speaker sp = speakers.get(i);
            if (!sp.active) continue;
            if (tx >= spHitL[i] && tx <= spHitR[i] && ty >= spHitT[i] && ty <= spHitB[i]) {
                hit = sp;
                break;
            }
        }

        // 2) 兜底：若略微偏出胶囊边缘，按 38dp 半径就近吸附
        if (hit == null) {
            float bestD = 38f * dp;
            for (int k = n - 1; k >= 0; k--) {
                int i = spOrder[k];
                ChannelLayout.Speaker sp = speakers.get(i);
                if (!sp.active) continue;
                float mx = 0.5f * (spHitL[i] + spHitR[i]);
                float my = 0.5f * (spHitT[i] + spHitB[i]);
                float d = (float) Math.hypot(tx - mx, ty - my);
                if (d < bestD) {
                    bestD = d;
                    hit = sp;
                }
            }
        }

        if (hit != null) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            selectedSpeakerBit = (selectedSpeakerBit == hit.bit) ? 0L : hit.bit;
            lockActive = selectedSpeakerBit != 0L && ChannelLayout.lockable(hit);
            if (lockActive) {
                lockYaw = ChannelLayout.faceYawDeg(hit);
                lockPitch = ChannelLayout.facePitchDeg(hit);
            }
            if (listener != null) listener.onSpeakerSelected(selectedSpeakerBit == 0L ? null : hit);
        } else if (selectedSpeakerBit != 0L) {
            selectedSpeakerBit = 0L;
            lockActive = false;
            if (listener != null) listener.onSpeakerSelected(null);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float dp = getResources().getDisplayMetrics().density;
        float cx = w * 0.5f;
        float cy = h * 0.51f;
        float minDim = Math.min(w, h);
        float tSec = SystemClock.uptimeMillis() * 0.001f;

        // 1) 自动环视演示动画（平滑大角度左右环视 + 柔和仰俯，联动耳机听感时声场移动层次极清晰）
        long nowMs = SystemClock.uptimeMillis();
        if (lockActive && (simMode || autoDemo)) {
            // 锁定声道：模拟头平滑转向该声道并停住（演示暂停），停稳后不再重复推送
            float ny = lerpAngle(simYaw, lockYaw, 0.12f);
            float np = simPitch + (lockPitch - simPitch) * 0.12f;
            float nr = simRoll * 0.88f;
            if (Math.abs(wrap180(lockYaw - ny)) < 0.05f && Math.abs(lockPitch - np) < 0.05f && Math.abs(nr) < 0.05f) {
                ny = lockYaw; np = lockPitch; nr = 0f;
            }
            setSimPoseIfChanged(ny, np, nr);
            demoNeedsResync = true;
        } else if (autoDemo && nowMs >= manualHoldUntilMs) {
            if (demoNeedsResync) {
                // 从当前偏航所在的相位接着演示，避免一下跳回 0°
                demoStartMs = nowMs - demoPhaseMs(simYaw);
                demoNeedsResync = false;
            }
            float t = (nowMs - demoStartMs) * 0.001f;
            float yDeg = 82f * (float) Math.sin(t * 0.72f) + 12f * (float) Math.sin(t * 1.44f);
            float pDeg = 15f * (float) Math.sin(t * 0.54f + 0.6f);
            float rDeg = -7f * (float) Math.sin(t * 0.72f + 0.35f);
            // 轻度跟随而不是直接赋值：开演示、解锁、松手接回时都不会跳变
            setSimPoseIfChanged(lerpAngle(simYaw, yDeg, 0.2f),
                    simPitch + (pDeg - simPitch) * 0.2f,
                    simRoll + (rDeg - simRoll) * 0.2f);
        } else if (autoDemo) {
            demoNeedsResync = true;   // 手动接管中
        }

        // 2) 相机预设平滑过渡
        float tgtYaw, tgtPitch;
        if (cameraPreset == CAM_STAGE_BACK) {
            tgtYaw = 0f; tgtPitch = 28f;
        } else if (cameraPreset == CAM_TOP_RADAR) {
            tgtYaw = 0f; tgtPitch = 78f;
        } else {
            tgtYaw = 180f; tgtPitch = 8f;   // 相机 yaw 0 在脑后，180 在正前（中置 C 一侧）
        }
        curCamYaw = lerpAngle(curCamYaw, wrap180(tgtYaw + userCamYawOff), 0.16f);
        curCamPitch = curCamPitch + (QuatMath.clamp(tgtPitch + userCamPitchOff, -18f, 84f) - curCamPitch) * 0.16f;
        buildCameraMatrix(curCamYaw, curCamPitch, camMat);

        // 3) 120fps 四元数平滑跟随（默认 headLockedView=true：头固定、点阵随头转动）
        QuatMath.slerp(renderQ, headQ, (simMode && !autoDemo) ? 0.34f : 0.24f, renderQ);
        QuatMath.toEulerDeg(renderQ, curEulerDeg);
        // headToStageMat 始终将声场方向变换到“听者头部坐标系”（-Z=正前方凝视, +X=右耳, -X=左耳, +Y=头顶）
        QuatMath.conjugate(renderQ, tmpQ);
        QuatMath.toMatrix3(tmpQ, headToStageMat);
        if (headLockedView) {
            QuatMath.identity(tmpQ);
            QuatMath.toMatrix3(tmpQ, headMat);
            System.arraycopy(headToStageMat, 0, stageMat, 0, 9);
        } else {
            QuatMath.toMatrix3(renderQ, headMat);
            QuatMath.identity(tmpQ);
            QuatMath.toMatrix3(tmpQ, stageMat);
        }

        final float camDist = 5.45f;
        final float focal = minDim * 1.08f;

        // 4) 极简摄影棚柔和中心微光
        if (bgGlow == null || cachedW != w || cachedH != h) {
            cachedW = w; cachedH = h;
            int inner = withAlpha(darkTheme ? 0xFFA4B0C8 : 0xFF8C95A8, darkTheme ? 32 : 20);
            int outer = withAlpha(colBg, 0);
            bgGlow = new RadialGradient(cx, cy, minDim * 0.44f, inner, outer, Shader.TileMode.CLAMP);
        }
        glowPaint.setShader(bgGlow);
        canvas.drawRect(0, 0, w, h, glowPaint);

        // 5) 计算各声道的头部朝向感知发声能量（Directional Sound-Reactive Glow）
        // 核心体验：结合听者当前头部朝向（headToStageMat）与双耳听觉拾音，正常人类颈部转角（±30~60°）即可顺畅联动 L/C/R/Ls/Rs/Lb/Rb/TFL/TFR/TBL/TBR！
        int spCount = Math.min(speakers.size(), spScrX.length);
        lastSpCount = spCount;
        maxSpLevel = 0f;
        boolean activeSound = audioPlaying || autoDemo;
        for (int i = 0; i < spCount; i++) {
            ChannelLayout.Speaker sp = speakers.get(i);
            float level = 0f;
            if (sp.active) {
                if (selectedSpeakerBit != 0L) {
                    level = (sp.bit == selectedSpeakerBit) ? (0.94f + 0.06f * (float) Math.sin(tSec * 3.2f)) : 0f;
                } else {
                    // 将声道单位向量变换到听者头部坐标系：hx(+右耳), hy(+头顶), hz(-正前凝视/+脑后)
                    float hx = headToStageMat[0] * sp.ux + headToStageMat[1] * sp.uy + headToStageMat[2] * sp.uz;
                    float hy = headToStageMat[3] * sp.ux + headToStageMat[4] * sp.uy + headToStageMat[5] * sp.uz;
                    float hz = headToStageMat[6] * sp.ux + headToStageMat[7] * sp.uy + headToStageMat[8] * sp.uz;
                    level = computeDirectionalSoundLevel(sp, hx, hy, hz, curEulerDeg[0], curEulerDeg[1], activeSound, tSec);
                    // 拉开对比：一半亮的声道压下去，正对的声道保持满亮——同一时刻只有真正对着的方向跳出来
                    level = level * level * (3f - 2f * level);
                }
            }
            spLevel[i] = level;
            if (level > maxSpLevel) maxSpLevel = level;

            // 发声声道自身锚点也随能量向外凸起，与周边球面点阵隆起严丝合缝！
            float bulge = 0.28f * level * (0.45f + 0.55f * level);
            float r = (sp.tier == ChannelLayout.TIER_LFE ? R_INNER * 0.96f : R_INNER) + bulge;
            float wx = sp.ux * r, wy = sp.uy * r, wz = sp.uz * r;
            float sx = stageMat[0] * wx + stageMat[1] * wy + stageMat[2] * wz;
            float sy = stageMat[3] * wx + stageMat[4] * wy + stageMat[5] * wz;
            float sz = stageMat[6] * wx + stageMat[7] * wy + stageMat[8] * wz;
            project(sx, sy, sz, camDist, focal, cx, cy, pTmp);
            spScrX[i] = pTmp[0];
            spScrY[i] = pTmp[1];
            spCamZ[i] = pTmp[2];
            spOrder[i] = i;
        }
        sortIndicesByZ(spOrder, spCamZ, spCount);
        layoutBadges(spCount, dp);

        // 6) 计算双层斐波那契球面点阵：秩序流场微呼吸 + 声源定向向外凸起(Bulge) + 渐变光能量
        for (int i = 0; i < TOTAL_DOTS; i++) {
            float ux = dotUX[i], uy = dotUY[i], uz = dotUZ[i];
            boolean outer = dotOuter[i];

            // 极克制的有序流场微呼吸（保持斐波那契球面整洁几何秩序）
            // 内层保持严格的斐波那契几何（不抖，才整齐）；只有外层极轻微漂移，提供一点“呼吸感”
            float fx = 0f, fy = 0f, fz = 0f;
            if (outer) {
                final float speed = 0.50f, amp = 0.010f;
                fx = amp * (float) Math.sin(uy * 2.4f + uz * 1.9f + tSec * speed);
                fy = amp * (float) Math.cos(uz * 2.2f + ux * 2.0f - tSec * speed * 0.85f);
                fz = amp * (float) Math.sin(ux * 2.1f - uy * 2.5f + tSec * speed * 0.72f);
            }

            // 声源定向高亮（Sound-Reactive Glow）：仅当前聚焦/发声方向的点阵清晰向外凸起并泛起多层渐变光
            float maxE = 0f;
            int accentKind = 0;
            for (int s = 0; s < spCount; s++) {
                float lv = spLevel[s];
                if (lv <= 0.04f) continue;
                ChannelLayout.Speaker sp = speakers.get(s);
                float cosA = ux * sp.ux + uy * sp.uy + uz * sp.uz;
                if (cosA < 0.45f) continue;
                float d = 1f - cosA;
                boolean sel = (sp.bit == selectedSpeakerBit);
                float spread = outer ? (sel ? 0.175f : 0.150f) : (sel ? 0.140f : 0.120f);
                float e = (float) Math.exp(-d / spread) * lv;
                if (e > maxE) {
                    maxE = e;
                    accentKind = (sp.tier == ChannelLayout.TIER_HEIGHT) ? 2 : 1;
                }
            }

            // 声源定向向外凸起（清晰的 3D 声波穹顶隆起，一眼看清声音来自哪个方位！）
            float bulge = (outer ? 0.40f : 0.36f) * maxE * (0.40f + 0.60f * maxE);
            float baseR = (outer ? R_OUTER : R_INNER) + bulge;
            float wx = ux * baseR + fx;
            float wy = uy * baseR + fy;
            float wz = uz * baseR + fz;
            float sx = stageMat[0] * wx + stageMat[1] * wy + stageMat[2] * wz;
            float sy = stageMat[3] * wx + stageMat[4] * wy + stageMat[5] * wz;
            float sz = stageMat[6] * wx + stageMat[7] * wy + stageMat[8] * wz;
            project(sx, sy, sz, camDist, focal, cx, cy, pTmp);
            dotSX[i] = pTmp[0];
            dotSY[i] = pTmp[1];
            dotCZ[i] = pTmp[2];
            dotEnergy[i] = maxE;
            dotAccent[i] = maxE > 0.06f ? accentKind : 0;
            dotOrder[i] = i;
        }
        sortIndicesByZ(dotOrder, dotCZ, TOTAL_DOTS);

        // 7) 第一层：后半球双层点阵 + 后方声道精密锚点
        float headScrR = focal / camDist * 0.60f;   // 头模（含耳机）在屏幕上的大致半径
        drawFibonacciDotLayer(canvas, dp, true, cx, cy, headScrR);
        drawSpeakerFocusNodes(canvas, spCount, dp, tSec, cx, cy, true);

        // 8) 底部柔和悬浮投影
        project(0f, -1.16f, 0.02f, camDist, focal, cx, cy, pTmp);
        fillPaint.setColor(withAlpha(Color.BLACK, darkTheme ? 48 : 20));
        float shRx = minDim * 0.14f;
        float shRy = shRx * QuatMath.clamp((float) Math.sin(Math.toRadians(Math.max(14f, curCamPitch))), 0.24f, 0.82f);
        canvas.drawOval(pTmp[0] - shRx, pTmp[1] - shRy, pTmp[0] + shRx, pTmp[1] + shRy, fillPaint);

        // 9) 第二层：半透明磨砂标准椭圆灰人头 + 垂直利落 TWS 耳机
        drawFrostedOvalHeadWithTws(canvas, camDist, focal, cx, cy);

        // 10) 第三层：前半球双层点阵 + 前方声道精密锚点与胶囊标签
        drawFibonacciDotLayer(canvas, dp, false, cx, cy, headScrR);
        drawSpeakerFocusNodes(canvas, spCount, dp, tSec, cx, cy, false);
    }

    /**
     * 计算与真实人类颈部转角（±30°~60°）及双耳拾音相匹配的声源定向能量：
     * - 平视正前（Yaw≈0°）：前方主声场 C/L/R/LFE 清晰点亮，侧/后/天空声道保持克制暗灰；
     * - 左转头（+Yaw 25°~60°）：L、Ls 依次进入正前视野绽放，同时左耳迎向后方使 Lb 与 TBL 同步唤醒泛光；
     * - 右转头（-Yaw 25°~60°）：R、Rs 进入正前视野，同时右耳迎向后方使 Rb 与 TBR 同步唤醒泛光；
     * - 抬头（+Pitch 15°~40°）：TFL/TFR（配合左右转头时 TBL/TBR）泛起高亮天空紫渐变光；
     * - 不再需要把脖子扭到 135° 才能触发侧环绕和后脑声道！
     */
    private static float computeDirectionalSoundLevel(ChannelLayout.Speaker sp,
            float hx, float hy, float hz, float yawDeg, float pitchDeg, boolean activeSound, float t) {
        // forwardCos: +1 正对鼻尖，0 左右两侧，-1 脑后
        float forwardCos = QuatMath.clamp(-hz, -1f, 1f);
        float gazeSharp = (float) Math.pow(Math.max(0f, forwardCos), 3.6);
        float gazeWide = (float) Math.pow(Math.max(0f, forwardCos), 2.1);

        float pulse = activeSound
                ? (0.86f + 0.14f * (float) Math.sin(t * 2.8f + (float) Math.toRadians(sp.azimuthDeg)))
                : 0.78f;

        if (sp.bit == ChannelLayout.BIT_LFE) {
            float beat = activeSound ? (float) Math.pow(0.5 + 0.5 * Math.sin(t * 3.1f), 2.0) : 0.25f;
            return QuatMath.clamp((0.24f + 0.56f * gazeWide) * (0.50f + 0.50f * beat), 0f, 0.88f);
        }

        boolean frontMain = (sp.bit == ChannelLayout.BIT_FC
                || sp.bit == ChannelLayout.BIT_FL
                || sp.bit == ChannelLayout.BIT_FR);
        if (frontMain) {
            float sidePresence = activeSound ? (0.10f * Math.max(0f, forwardCos)) : 0f;
            return QuatMath.clamp((sidePresence + 0.94f * gazeSharp) * pulse, 0f, 1f);
        }

        // 侧环绕 / 后环绕 / 天空声道：结合“正面凝视”与“同侧转头双耳拾音（Ear-Facing Pickup）”
        // 当向右转头（yaw < 0）且声道在右侧（sp.ux > 0），或向左转头（yaw > 0）且声道在左侧（sp.ux < 0）时，
        // 即使只转头 30°~55°，同侧耳廓已直面该侧/后方声道，自然触发高亮与凸起！
        float turnTowardSameSide = 0f;
        if (sp.ux < -0.05f && yawDeg > 0f) {
            turnTowardSameSide = QuatMath.clamp((yawDeg - 14f) / 36f, 0f, 1f);
        } else if (sp.ux > 0.05f && yawDeg < 0f) {
            turnTowardSameSide = QuatMath.clamp((-yawDeg - 14f) / 36f, 0f, 1f);
        }
        // 该声道正对同侧耳轴的程度（hx 与 sp.ux 同号表示正对该侧耳廓）
        float earAlign = QuatMath.clamp((sp.ux < 0f ? -hx : hx), 0f, 1f);
        float earPickup = turnTowardSameSide * (float) Math.pow(earAlign, 1.5);

        if (sp.tier == ChannelLayout.TIER_HEIGHT) {
            float lookUpBoost = QuatMath.clamp((pitchDeg - 8f) / 28f, 0f, 1f);
            boolean rearTop = (sp.uz > 0.1f); // TBL / TBR
            float rearTopPickup = rearTop
                    ? (0.78f * earPickup * (0.65f + 0.35f * lookUpBoost) + 0.45f * lookUpBoost * turnTowardSameSide)
                    : (0.85f * lookUpBoost * Math.max(0.35f, forwardCos));
            float combined = Math.max(0.92f * gazeWide, rearTopPickup);
            return QuatMath.clamp(combined * pulse, 0f, 1f);
        }

        // 侧环绕 (Ls/Rs) 与后环绕 (Lb/Rb)
        boolean rearBed = (sp.uz > 0.25f); // Lb / Rb
        float surroundPickup = rearBed ? (0.86f * earPickup) : (0.76f * earPickup);
        float combined = Math.max(0.94f * gazeWide, surroundPickup);
        return QuatMath.clamp(combined * pulse, 0f, 1f);
    }

    /**
     * 绘制双层斐波那契球面点阵。
     * 视觉原则（减“脏”）：静止点是干净的实心小圆点、不带光晕；远处只变淡不变大（不再“越远越糊越大”）；
     * 外层只做很淡的空间暗示；被半透明头模挡住的背面点再压暗；只有发声区域才有光晕和变色，且颜色连续过渡。
     */
    private void drawFibonacciDotLayer(Canvas canvas, float dp, boolean backHalf,
            float headCx, float headCy, float headScrR) {
        final float maxZ = R_OUTER + 0.36f;
        final float headR2 = headScrR * headScrR;
        for (int k = 0; k < TOTAL_DOTS; k++) {
            int i = dotOrder[k];
            float cz = dotCZ[i];
            if (backHalf ? (cz >= 0f) : (cz < 0f)) continue;

            boolean outer = dotOuter[i];
            float e = dotEnergy[i];
            int kind = dotAccent[i];
            if (kind == 0) e = 0f;

            float depth01 = QuatMath.clamp((cz + maxZ) / (2f * maxZ), 0f, 1f);
            float near = depth01 * depth01 * (3f - 2f * depth01);   // smoothstep：前后层次分得开
            float persp = 0.72f + 0.42f * depth01;

            float size, alpha;
            if (!outer) {
                size = 1.35f * dp * persp + e * 4.8f * dp;
                alpha = (darkTheme ? 0.10f : 0.12f) + (darkTheme ? 0.52f : 0.50f) * near;
            } else {
                size = 2.6f * dp * persp + e * 4.4f * dp;
                alpha = (darkTheme ? 0.05f : 0.06f) + 0.17f * near;
            }
            if (dotCrowdsBadge(dotSX[i], dotSY[i], cz, size, 4f * dp)) continue;
            if (backHalf) {
                float dx = dotSX[i] - headCx, dy = dotSY[i] - headCy;
                if (dx * dx + dy * dy < headR2) alpha *= 0.40f;   // 透过头模看到的背面点：只留一点影子
            }
            // 有明显声源时，没被照到的点退后（最多压到 65%），被照到的点更亮
            alpha *= 1f - 0.35f * maxSpLevel * (1f - Math.min(1f, e * 3f));
            alpha = QuatMath.clamp(alpha + e * (outer ? 0.60f : 0.80f), 0.03f, 0.98f);

            // 发声区域的柔光晕：只给内层、能量够高时才画，强度克制
            if (!outer && e > 0.22f) {
                float glowR = size * 2.6f;
                float ga = (e - 0.22f) / 0.78f * alpha * (darkTheme ? 0.70f : 0.55f);
                spritePaint.setColorFilter(energyFilter(kind, 1f));
                spritePaint.setAlpha((int) (QuatMath.clamp(ga, 0f, 0.75f) * 255f));
                tmpRect.set(dotSX[i] - glowR, dotSY[i] - glowR, dotSX[i] + glowR, dotSY[i] + glowR);
                canvas.drawBitmap(spriteBokeh, null, tmpRect, spritePaint);
            }

            spritePaint.setColorFilter(energyFilter(kind, e));
            spritePaint.setAlpha((int) (alpha * 255f));
            tmpRect.set(dotSX[i] - size, dotSY[i] - size, dotSX[i] + size, dotSY[i] + size);
            canvas.drawBitmap(outer ? spriteBokeh : spriteDot, null, tmpRect, spritePaint);

            // 最强的发声中心：小小一点珍珠白高光（只在正面）
            if (!outer && !backHalf && e > 0.55f) {
                float coreR = size * 0.45f;
                spritePaint.setColorFilter(cfCoreWhite);
                spritePaint.setAlpha((int) (QuatMath.clamp((e - 0.55f) * 2.2f, 0f, 0.85f) * 255f));
                tmpRect.set(dotSX[i] - coreR, dotSY[i] - coreR, dotSX[i] + coreR, dotSY[i] + coreR);
                canvas.drawBitmap(spriteDot, null, tmpRect, spritePaint);
            }
        }
    }

    /** 先排好每个胶囊的位置和字号：点阵要据此让开胶囊，绘制和点击热区也用同一份。 */
    private void layoutBadges(int spCount, float dp) {
        for (int i = 0; i < spCount; i++) {
            ChannelLayout.Speaker sp = speakers.get(i);
            if (!sp.active) {
                spBadgeL[i] = spBadgeT[i] = spBadgeR[i] = spBadgeB[i] = 0f;
                continue;
            }
            boolean sel = (sp.bit == selectedSpeakerBit);
            float lv = spLevel[i];
            boolean focused = sel || lv > 0.22f;
            float eff = sel ? 1.0f : lv;
            float depth01 = QuatMath.clamp((spCamZ[i] + R_INNER) / (2f * R_INNER), 0f, 1f);
            float ts = (sel ? 10.6f : (focused ? 9.4f + 1.0f * eff : 8.3f)) * dp * (0.86f + 0.16f * depth01);
            labelPaint.setTextSize(ts);
            float tw = labelPaint.measureText(sp.code);
            float padX = (focused ? 5.5f : 4.2f) * dp;
            float padY = (focused ? 2.6f : 1.9f) * dp;
            Paint.FontMetrics fm = labelPaint.getFontMetrics();
            float pillH = (fm.descent - fm.ascent) + padY * 2f;
            float pillW = Math.max(pillH * 1.15f, tw + padX * 2f);
            float x = spScrX[i], y = spScrY[i];
            spTextSize[i] = ts;
            spBadgeL[i] = x - pillW * 0.5f;
            spBadgeT[i] = y - pillH * 0.5f;
            spBadgeR[i] = x + pillW * 0.5f;
            spBadgeB[i] = y + pillH * 0.5f;
        }
    }

    /**
     * 这个点会不会和某个胶囊挤在一起：落在胶囊里或紧贴胶囊边（留 gap 的空隙），并且胶囊在它前面（或差不多同一深度）。
     * 是的话这个点不画——声道胶囊本身就代表那个方向，旁边再贴一个点只会显得重叠、杂乱。
     */
    private boolean dotCrowdsBadge(float sx, float sy, float cz, float r, float gap) {
        for (int s = 0; s < lastSpCount; s++) {
            if (spBadgeR[s] <= spBadgeL[s]) continue;
            if (spCamZ[s] < cz - 0.35f) continue;   // 胶囊明显在点后面：点正常压在前面
            float pad = r + gap;
            if (sx > spBadgeL[s] - pad && sx < spBadgeR[s] + pad
                    && sy > spBadgeT[s] - pad && sy < spBadgeB[s] + pad) {
                return true;
            }
        }
        return false;
    }

    /**
     * 声道标识：每个声道只画一个胶囊，胶囊中心就是声道在球面上的真实位置（以前是“锚点圆环 + 上方标签”两个东西）。
     * - 水平声道 (L/C/R/Ls/Rs/Lb/Rb)：全圆角胶囊，主色
     * - 低频 (LFE)：全圆角胶囊 + 外圈第二道细描边，琥珀色
     * - 天空声道 (TFL/TFR/TBL/TBR…)：小圆角“方片”，天空紫，形状上就和水平声道区分开
     * - 发声/选中时：胶囊放大、背后柔光、外圈一道向外扩散的同形波纹；选中时实心填充并从头部中心引出射线
     */
    private void drawSpeakerFocusNodes(Canvas canvas, int spCount, float dp, float tSec,
            float headCx, float headCy, boolean backHalf) {
        int colLfe = darkTheme ? 0xFFFFB96A : 0xFFD97724;
        int colHeight = darkTheme
                ? blendColor(colTertiary, 0xFFDAB8FF, 0.40f)
                : blendColor(colTertiary, 0xFF7A48C4, 0.45f);
        int colBed = darkTheme
                ? blendColor(colPrimary, 0xFF8CCBFF, 0.35f)
                : blendColor(colPrimary, 0xFF2858C8, 0.35f);

        for (int k = 0; k < spCount; k++) {
            int i = spOrder[k];
            ChannelLayout.Speaker sp = speakers.get(i);
            if (!sp.active) continue;
            float cz = spCamZ[i];
            if (backHalf ? (cz >= 0f) : (cz < 0f)) continue;

            float lv = spLevel[i];
            boolean sel = (sp.bit == selectedSpeakerBit);
            boolean focused = sel || lv > 0.22f;
            float dim = (backHalf && !focused) ? 0.55f : 1f;   // 背面没发声的声道整体退后，不和正面抢
            float eff = sel ? 1.0f : lv;
            float depth01 = QuatMath.clamp((cz + R_INNER) / (2f * R_INNER), 0f, 1f);
            float scale = 0.76f + 0.32f * depth01;
            float x = spScrX[i], y = spScrY[i];

            boolean isLfe = (sp.tier == ChannelLayout.TIER_LFE);
            boolean isHeight = (sp.tier == ChannelLayout.TIER_HEIGHT);
            int accent = isLfe ? colLfe : (isHeight ? colHeight : colBed);

            // 胶囊尺寸（中心 = 声道位置），layoutBadges 已算好
            labelPaint.setTextSize(spTextSize[i]);
            Paint.FontMetrics fm = labelPaint.getFontMetrics();
            badgeRect.set(spBadgeL[i], spBadgeT[i], spBadgeR[i], spBadgeB[i]);
            float pillW = badgeRect.width(), pillH = badgeRect.height();
            float corner = isHeight ? pillH * 0.30f : pillH * 0.5f;

            // 点击热区：胶囊本身 + 10dp 容错
            float slop = 10f * dp;
            spHitL[i] = badgeRect.left - slop;
            spHitT[i] = badgeRect.top - slop;
            spHitR[i] = badgeRect.right + slop;
            spHitB[i] = badgeRect.bottom + slop;

            // 0) 选中：从人头中心引出射线，止于胶囊边缘
            if (sel) {
                float dx = x - headCx, dy = y - headCy;
                float len = (float) Math.hypot(dx, dy);
                float stop = Math.min(pillW, pillH) * 0.5f;
                if (len > stop + 1f) {
                    float t = (len - stop) / len;
                    ringPaint.setStrokeWidth(1.6f * dp);
                    ringPaint.setColor(withAlpha(accent, 150));
                    canvas.drawLine(headCx, headCy, headCx + dx * t, headCy + dy * t, ringPaint);
                }
            }

            // 1) 发声/选中：背后柔光 + 同形状向外扩散的波纹
            if (eff > 0.16f || sel) {
                float haloR = (sel ? 24f : 12f + 11f * eff) * dp * scale;
                spritePaint.setColorFilter(energyFilter(isHeight ? 2 : 1, 1f));
                spritePaint.setAlpha((int) (QuatMath.clamp(eff * (0.34f + 0.38f * depth01), 0f, 0.72f) * 255f));
                tmpRect.set(x - haloR, y - haloR, x + haloR, y + haloR);
                canvas.drawBitmap(spriteBokeh, null, tmpRect, spritePaint);

                float wave = (tSec * 0.9f + i * 0.23f) % 1f;
                float grow = wave * (sel ? 9f : 6.5f) * dp * scale;
                float rippleA = (1f - wave) * (1f - wave) * eff * (0.45f + 0.45f * depth01);
                ringPaint.setStrokeWidth((1.0f + 0.5f * eff) * dp);
                ringPaint.setColor(withAlpha(accent, (int) (rippleA * 255f)));
                tmpRect.set(badgeRect.left - grow, badgeRect.top - grow, badgeRect.right + grow, badgeRect.bottom + grow);
                canvas.drawRoundRect(tmpRect, corner + grow, corner + grow, ringPaint);
            }

            // 2) 胶囊底色：不透明，盖住身后的点阵（半透明时，身后发亮的点会透出来，看着像压在胶囊上）
            //    只有背面没发声的胶囊保留半透明，让它“退”到头模后面
            badgePaint.setStyle(Paint.Style.FILL);
            int fillAlpha = (backHalf && !focused) ? (int) (225 * dim) : 255;
            if (sel) {
                badgePaint.setColor(blendColor(colBg, accent, 0.95f));
            } else if (focused) {
                int pillFill = darkTheme ? blendColor(colBg, accent, 0.26f) : blendColor(Color.WHITE, accent, 0.13f);
                badgePaint.setColor(withAlpha(pillFill, fillAlpha));
            } else {
                badgePaint.setColor(withAlpha(colBg, fillAlpha));
            }
            canvas.drawRoundRect(badgeRect, corner, corner, badgePaint);

            // 3) 描边（LFE 外加第二道细描边）
            badgePaint.setStyle(Paint.Style.STROKE);
            badgePaint.setStrokeWidth((sel ? 1.4f : (focused ? 1.3f : 0.9f)) * dp);
            badgePaint.setColor(withAlpha(sel ? Color.WHITE : accent,
                    (int) ((sel ? 220 : (focused ? 200 : 120)) * (0.60f + 0.40f * depth01) * dim)));
            canvas.drawRoundRect(badgeRect, corner, corner, badgePaint);
            if (isLfe) {
                float o = 2.4f * dp * scale;
                tmpRect.set(badgeRect.left - o, badgeRect.top - o, badgeRect.right + o, badgeRect.bottom + o);
                badgePaint.setStrokeWidth(0.8f * dp);
                badgePaint.setColor(withAlpha(accent, (int) ((focused ? 140 : 80) * (0.60f + 0.40f * depth01) * dim)));
                canvas.drawRoundRect(tmpRect, corner + o, corner + o, badgePaint);
            }

            // 4) 文字
            int textCol;
            int textAlpha;
            if (sel) {
                textCol = isLfe ? Color.WHITE : (darkTheme ? colOnPrimary : Color.WHITE);
                textAlpha = 255;
            } else if (focused) {
                textCol = blendColor(colOnSurface, accent, darkTheme ? 0.45f : 0.65f);
                textAlpha = (int) (220 + 35 * depth01);
            } else {
                textCol = blendColor(colOnSurfaceVariant, accent, 0.30f);
                textAlpha = (int) ((160 + 70 * depth01) * dim);
            }
            labelPaint.setColor(withAlpha(textCol, textAlpha));
            float baseline = y - (fm.ascent + fm.descent) * 0.5f;
            canvas.drawText(sp.code, x, baseline, labelPaint);
        }
    }

    /** 渲染半透明磨砂材质标准椭圆灰人头 + 垂直利落 TWS 耳机（整体刚体干净仰俯/转头，不扭曲颈部）。 */
    private void drawFrostedOvalHeadWithTws(Canvas canvas, float camDist, float focal, float cx, float cy) {
        final int vc = mesh.vertexCount;
        final float[] pos = mesh.pos;
        final float[] norm = mesh.norm;
        final byte[] mat = mesh.mat;

        float m0 = camMat[0] * headMat[0] + camMat[1] * headMat[3] + camMat[2] * headMat[6];
        float m1 = camMat[0] * headMat[1] + camMat[1] * headMat[4] + camMat[2] * headMat[7];
        float m2 = camMat[0] * headMat[2] + camMat[1] * headMat[5] + camMat[2] * headMat[8];
        float m3 = camMat[3] * headMat[0] + camMat[4] * headMat[3] + camMat[5] * headMat[6];
        float m4 = camMat[3] * headMat[1] + camMat[4] * headMat[4] + camMat[5] * headMat[7];
        float m5 = camMat[3] * headMat[2] + camMat[4] * headMat[5] + camMat[5] * headMat[8];
        float m6 = camMat[6] * headMat[0] + camMat[7] * headMat[3] + camMat[8] * headMat[6];
        float m7 = camMat[6] * headMat[1] + camMat[7] * headMat[4] + camMat[8] * headMat[7];
        float m8 = camMat[6] * headMat[2] + camMat[7] * headMat[5] + camMat[8] * headMat[8];

        final float l1x = 0.42f, l1y = 0.64f, l1z = 0.64f;
        final float l2x = -0.68f, l2y = -0.18f, l2z = 0.71f;
        final float h1x = 0.23f, h1y = 0.35f, h1z = 0.91f;

        float accR = ((colPrimary >>> 16) & 0xFF) / 255f;
        float accG = ((colPrimary >>> 8) & 0xFF) / 255f;
        float accB = (colPrimary & 0xFF) / 255f;

        final float scale = 0.98f;
        for (int i = 0; i < vc; i++) {
            int k = i * 3;
            int mt = mat[i];
            float px = pos[k] * scale, py = pos[k + 1] * scale, pz = pos[k + 2] * scale;
            float vx = m0 * px + m1 * py + m2 * pz;
            float vy = m3 * px + m4 * py + m5 * pz;
            float vz = m6 * px + m7 * py + m8 * pz;
            vCamX[i] = vx;
            vCamY[i] = vy;
            vCamZ[i] = vz;
            float invZ = focal / (camDist - vz);
            vScrX[i] = cx + vx * invZ;
            vScrY[i] = cy - vy * invZ;

            float nx = m0 * norm[k] + m1 * norm[k + 1] + m2 * norm[k + 2];
            float ny = m3 * norm[k] + m4 * norm[k + 1] + m5 * norm[k + 2];
            float nz = m6 * norm[k] + m7 * norm[k + 1] + m8 * norm[k + 2];

            float d1 = Math.max(0f, nx * l1x + ny * l1y + nz * l1z);
            float d2 = Math.max(0f, nx * l2x + ny * l2y + nz * l2z);
            float hemi = 0.5f + 0.5f * ny;
            float fresnel = 1f - Math.max(0f, nz);
            float rim = fresnel * fresnel;
            float ndh = Math.max(0f, nx * h1x + ny * h1y + nz * h1z);

            if (mt == HeadMesh.MAT_TWS_BODY) {
                float spec = (float) Math.pow(ndh, 42.0) * 0.55f;
                float base = darkTheme ? 0.86f : 0.92f;
                float lum = QuatMath.clamp(base * (0.40f + 0.48f * d1 + 0.20f * d2) + spec + 0.16f * rim, 0f, 1f);
                vFrontColor[i] = packArgb(0.99f, lum * 0.97f, lum * 0.985f, Math.min(1f, lum * 1.02f));
                vBackColor[i] = 0;
            } else if (mt == HeadMesh.MAT_TWS_TIP) {
                float lum = QuatMath.clamp(0.32f * (0.38f + 0.52f * d1 + 0.18f * d2), 0f, 1f);
                vFrontColor[i] = packArgb(0.98f, lum * 0.95f, lum * 0.97f, lum * 1.04f);
                vBackColor[i] = 0;
            } else if (mt == HeadMesh.MAT_TWS_ACCENT) {
                float spec = (float) Math.pow(ndh, 30.0) * 0.45f;
                float sh = 0.42f + 0.52f * d1 + 0.16f * d2;
                vFrontColor[i] = packArgb(0.99f,
                        QuatMath.clamp(accR * sh + spec, 0f, 1f),
                        QuatMath.clamp(accG * sh + spec, 0f, 1f),
                        QuatMath.clamp(accB * sh + spec, 0f, 1f));
                vBackColor[i] = 0;
            } else {
                float spec = (float) Math.pow(ndh, 15.0) * (darkTheme ? 0.22f : 0.19f);
                float base = darkTheme ? 0.62f : 0.63f;
                float earDim = (mt == HeadMesh.MAT_EAR) ? 0.93f : 1.0f;
                float shade = ((darkTheme ? 0.28f : 0.32f) * (0.70f + 0.30f * hemi) + 0.52f * d1 + 0.24f * d2) * earDim;
                float rimGain = darkTheme ? 0.38f : 0.30f;
                float lum = QuatMath.clamp(base * shade + spec + rimGain * rim, 0f, 0.96f);
                float fa = QuatMath.clamp(0.58f + 0.36f * rim, 0.56f, 0.94f);
                vFrontColor[i] = packArgb(fa, lum * 0.96f, lum * 0.98f, Math.min(1f, lum * 1.02f));

                float backFresnel = 1f - Math.max(0f, -nz);
                float ba = QuatMath.clamp(0.14f + 0.18f * backFresnel * backFresnel, 0.12f, 0.32f);
                float bLum = darkTheme ? 0.50f : 0.72f;
                vBackColor[i] = packArgb(ba, bLum * 0.96f, bLum * 0.98f, Math.min(1f, bLum * 1.03f));
            }
        }

        final int tc = mesh.triCount;
        final int[] tri = mesh.tri;
        int fCnt = 0, bCnt = 0;
        for (int t = 0; t < tc; t++) {
            int k = t * 3;
            int a = tri[k], b = tri[k + 1], c = tri[k + 2];
            float cross = (vScrX[b] - vScrX[a]) * (vScrY[c] - vScrY[a])
                        - (vScrY[b] - vScrY[a]) * (vScrX[c] - vScrX[a]);
            float zSum = vCamZ[a] + vCamZ[b] + vCamZ[c];
            if (cross < 0f) {
                frontTri[fCnt] = t;
                frontZ[fCnt] = zSum;
                fCnt++;
            } else if (cross > 0f && mat[a] < HeadMesh.MAT_TWS_BODY) {
                backTri[bCnt] = t;
                backZ[bCnt] = zSum;
                bCnt++;
            }
        }

        if (bCnt > 0) {
            quickSort(backTri, backZ, 0, bCnt - 1);
            submitTris(canvas, tri, backTri, bCnt, vBackColor);
        }
        if (fCnt > 0) {
            quickSort(frontTri, frontZ, 0, fCnt - 1);
            submitTris(canvas, tri, frontTri, fCnt, vFrontColor);
        }
    }

    private void submitTris(Canvas canvas, int[] tri, int[] order, int count, int[] colors) {
        for (int i = 0; i < count; i++) {
            int t = order[i] * 3;
            int a = tri[t], b = tri[t + 1], c = tri[t + 2];
            int vi = i * 6;
            drawVerts[vi]     = vScrX[a]; drawVerts[vi + 1] = vScrY[a];
            drawVerts[vi + 2] = vScrX[b]; drawVerts[vi + 3] = vScrY[b];
            drawVerts[vi + 4] = vScrX[c]; drawVerts[vi + 5] = vScrY[c];
            int ci = i * 3;
            drawColors[ci] = colors[a];
            drawColors[ci + 1] = colors[b];
            drawColors[ci + 2] = colors[c];
        }
        canvas.drawVertices(
                Canvas.VertexMode.TRIANGLES,
                count * 6,
                drawVerts, 0,
                null, 0,
                drawColors, 0,
                null, 0, 0,
                meshPaint);
    }

    private void project(float wx, float wy, float wz, float camDist, float focal,
            float cx, float cy, float[] out) {
        float vx = camMat[0] * wx + camMat[1] * wy + camMat[2] * wz;
        float vy = camMat[3] * wx + camMat[4] * wy + camMat[5] * wz;
        float vz = camMat[6] * wx + camMat[7] * wy + camMat[8] * wz;
        float inv = focal / (camDist - vz);
        out[0] = cx + vx * inv;
        out[1] = cy - vy * inv;
        out[2] = vz;
    }

    private static void buildCameraMatrix(float yawDeg, float pitchDeg, float[] m) {
        double y = Math.toRadians(-yawDeg);
        double p = Math.toRadians(pitchDeg);
        float cy = (float) Math.cos(y), sy = (float) Math.sin(y);
        float cp = (float) Math.cos(p), sp = (float) Math.sin(p);
        m[0] = cy;       m[1] = 0f;  m[2] = sy;
        m[3] = sp * sy;  m[4] = cp;  m[5] = -sp * cy;
        m[6] = -cp * sy; m[7] = sp;  m[8] = cp * cy;
    }

    private static void sortIndicesByZ(int[] order, float[] z, int count) {
        for (int i = 1; i < count; i++) {
            int k = order[i];
            float kz = z[k];
            int j = i - 1;
            while (j >= 0 && z[order[j]] > kz) {
                order[j + 1] = order[j];
                j--;
            }
            order[j + 1] = k;
        }
    }

    private static void quickSort(int[] idx, float[] z, int lo, int hi) {
        if (hi - lo < 12) {
            for (int i = lo + 1; i <= hi; i++) {
                int ti = idx[i];
                float tz = z[i];
                int j = i - 1;
                while (j >= lo && z[j] > tz) {
                    idx[j + 1] = idx[j];
                    z[j + 1] = z[j];
                    j--;
                }
                idx[j + 1] = ti;
                z[j + 1] = tz;
            }
            return;
        }
        int mid = (lo + hi) >>> 1;
        float pivot = z[mid];
        int i = lo, j = hi;
        while (i <= j) {
            while (z[i] < pivot) i++;
            while (z[j] > pivot) j--;
            if (i <= j) {
                int ti = idx[i]; idx[i] = idx[j]; idx[j] = ti;
                float tz = z[i]; z[i] = z[j]; z[j] = tz;
                i++; j--;
            }
        }
        if (lo < j) quickSort(idx, z, lo, j);
        if (i < hi) quickSort(idx, z, i, hi);
    }

    private static int packArgb(float a, float r, float g, float b) {
        return (((int) (a * 255f + 0.5f)) << 24)
                | (((int) (r * 255f + 0.5f)) << 16)
                | (((int) (g * 255f + 0.5f)) << 8)
                | ((int) (b * 255f + 0.5f));
    }

    private final float[] dsQ = new float[4];
    private final float[] dsA = new float[9];
    private final float[] dsB = new float[9];
    private float lastYawSign = -1f, lastPitchSign = 1f;

    /**
     * 拖动方向的正负号：让“正在转的物体”朝向镜头的那个点，在屏幕上和手指同向移动。
     * yawAxis=true 看偏航对屏幕横向的影响；false 看俯仰对屏幕纵向（向下为正）的影响。
     * 头转到侧面时俯仰几乎不改变这个点的上下位置，此时沿用上一次的方向，避免来回翻。
     */
    private float dragSign(boolean yawAxis) {
        objectMatrix(simYaw, simPitch, simRoll, dsA);
        float c0 = camMat[6], c1 = camMat[7], c2 = camMat[8];          // 世界系里指向镜头的方向
        float lx = dsA[0] * c0 + dsA[3] * c1 + dsA[6] * c2;              // 该点在物体自身坐标里的位置
        float ly = dsA[1] * c0 + dsA[4] * c1 + dsA[7] * c2;
        float lz = dsA[2] * c0 + dsA[5] * c1 + dsA[8] * c2;
        final float eps = 2f;
        objectMatrix(simYaw + (yawAxis ? eps : 0f), simPitch + (yawAxis ? 0f : eps), simRoll, dsB);
        float wx = dsB[0] * lx + dsB[1] * ly + dsB[2] * lz;
        float wy = dsB[3] * lx + dsB[4] * ly + dsB[5] * lz;
        float wz = dsB[6] * lx + dsB[7] * ly + dsB[8] * lz;
        float d = yawAxis
                ? (camMat[0] * wx + camMat[1] * wy + camMat[2] * wz)       // 屏幕向右
                : -(camMat[3] * wx + camMat[4] * wy + camMat[5] * wz);     // 屏幕向下
        if (Math.abs(d) < 0.004f) return yawAxis ? lastYawSign : lastPitchSign;
        float sign = d > 0f ? 1f : -1f;
        if (yawAxis) lastYawSign = sign; else lastPitchSign = sign;
        return sign;
    }

    /** 画面上实际在转的物体的旋转矩阵：头部固定时是声场（姿态的逆），声场固定时是头本身。 */
    private void objectMatrix(float yaw, float pitch, float roll, float[] m) {
        QuatMath.fromEulerDeg(yaw, pitch, roll, dsQ);
        if (headLockedView) QuatMath.conjugate(dsQ, dsQ);
        QuatMath.toMatrix3(dsQ, m);
    }

    private void setSimPoseIfChanged(float y, float p, float r) {
        if (y == simYaw && p == simPitch && r == simRoll) return;
        simYaw = y; simPitch = p; simRoll = r;
        QuatMath.fromEulerDeg(y, p, r, headQ);
        if (listener != null) listener.onSimEulerChanged(y, p, r);
    }

    /** 解锁后演示从接近当前偏航的相位接着走，避免一下跳回 0°。只取主项 82·sin(0.72t) 反解。 */
    private static long demoPhaseMs(float yawDeg) {
        float r = QuatMath.clamp(yawDeg / 82f, -1f, 1f);
        return (long) (Math.asin(r) / 0.72 * 1000.0);
    }

    private static float wrap180(float deg) {
        float d = (deg + 180f) % 360f;
        if (d < 0f) d += 360f;
        return d - 180f;
    }

    private static float lerpAngle(float a, float b, float t) {
        float diff = wrap180(b - a);
        return wrap180(a + diff * t);
    }

    private static int withAlpha(int c, int a) {
        int aa = Math.max(0, Math.min(255, a));
        return (aa << 24) | (c & 0x00FFFFFF);
    }

    private static int blendColor(int c1, int c2, float ratio) {
        float inv = 1f - ratio;
        int r = (int) (Color.red(c1) * inv + Color.red(c2) * ratio + 0.5f);
        int g = (int) (Color.green(c1) * inv + Color.green(c2) * ratio + 0.5f);
        int b = (int) (Color.blue(c1) * inv + Color.blue(c2) * ratio + 0.5f);
        return Color.rgb(r, g, b);
    }
}
