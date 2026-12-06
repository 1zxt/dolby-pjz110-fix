package org.lunaris.dolby.headtrack;

/**
 * 标准椭圆脸、无五官光滑灰人头 + 拟物双耳 + 旗舰入耳式 TWS 耳机 3D 网格。
 * 坐标系（右手系）：+X 右耳，+Y 头顶，-Z 正前。
 * 拒绝“头宽下巴尖”的夸张比例，采用端庄圆润的标准椭圆人头比例，配合精致入耳式 TWS 耳机腔体与前倾耳柄，
 * 无需五官即可从任意角度一眼辨识头部朝向。
 * 不依赖安卓类，可在电脑上单测及离线渲染预览。
 */
public final class HeadMesh {
    public static final int MAT_HEAD = 0;       // 光滑透视质感中性灰人头
    public static final int MAT_EAR = 1;        // 柔和雕塑双耳
    public static final int MAT_TWS_BODY = 2;   // TWS 耳机光面陶瓷腔体与耳柄
    public static final int MAT_TWS_TIP = 3;    // TWS 亲肤硅胶耳塞与深灰声学网罩
    public static final int MAT_TWS_ACCENT = 4; // TWS 耳机金属高光饰环 / 触控区

    public final float[] pos;     // 3 * vertexCount
    public final float[] norm;    // 3 * vertexCount (单位外法线)
    public final byte[] mat;      // vertexCount
    public final int[] tri;       // 3 * triCount
    public final int vertexCount;
    public final int triCount;

    // 标准椭圆脸轮廓控制点（上圆下润、匀称端庄，不尖下巴、不夸大颅顶）：{y, zFront(负为前), zBack(正为后), rx}
    private static final float[][] PROFILE = {
            // y,      zFront,  zBack,   rx
            {  0.840f,  0.020f,  0.020f, 0.000f }, // 0  标准圆顶极点
            {  0.822f, -0.155f,  0.195f, 0.165f }, // 1  圆润顶弧
            {  0.772f, -0.305f,  0.345f, 0.312f }, // 2  上额圆弧
            {  0.688f, -0.432f,  0.472f, 0.430f }, // 3  额顶过渡
            {  0.568f, -0.525f,  0.568f, 0.512f }, // 4  上颅平滑弧
            {  0.418f, -0.582f,  0.625f, 0.558f }, // 5  上脸标准椭弧
            {  0.248f, -0.606f,  0.646f, 0.572f }, // 6  标准椭圆最宽中段
            {  0.068f, -0.604f,  0.635f, 0.564f }, // 7  中脸平顺过渡（双耳水平）
            { -0.105f, -0.582f,  0.592f, 0.538f }, // 8  面颊圆润丰满（不内凹）
            { -0.268f, -0.542f,  0.522f, 0.492f }, // 9  下颊匀称弧线
            { -0.415f, -0.482f,  0.438f, 0.428f }, // 10 圆润下颌（拒绝尖下巴！）
            { -0.535f, -0.398f,  0.365f, 0.352f }, // 11 下巴圆弧收口
            { -0.618f, -0.295f,  0.326f, 0.285f }, // 12 颌底顺滑过渡
            { -0.678f, -0.228f,  0.322f, 0.262f }, // 13 颈部上缘
            { -0.768f, -0.232f,  0.332f, 0.272f }, // 14 颈部中段
            { -0.858f, -0.252f,  0.348f, 0.308f }, // 15 颈肩平滑过渡
            { -0.942f, -0.285f,  0.362f, 0.405f }, // 16 极简雕塑肩领
            { -1.005f, -0.288f,  0.355f, 0.468f }, // 17 底座圆润外缘
            { -1.048f, -0.230f,  0.290f, 0.410f }, // 18 底座软倒角
            { -1.072f, -0.110f,  0.170f, 0.220f }, // 19 底座内收
            { -1.080f,  0.025f,  0.025f, 0.000f }, // 20 底部封口
    };

    private HeadMesh(float[] pos, float[] norm, byte[] mat, int[] tri, int vc, int tc) {
        this.pos = pos;
        this.norm = norm;
        this.mat = mat;
        this.tri = tri;
        this.vertexCount = vc;
        this.triCount = tc;
    }

    public static HeadMesh create() {
        Builder b = new Builder();
        int headEndV = buildOvalHead(b);
        buildEar(b, -1f);
        buildEar(b, +1f);
        int smoothEndV = b.vc;
        // TWS 耳机保持精致清晰的工业倒角，不参与头模大尺度平滑
        buildTwsEarbud(b, -1f);
        buildTwsEarbud(b, +1f);
        return b.finish(headEndV, smoothEndV);
    }

    /** 标准椭圆无五官光滑人头 + 极简半身颈座。 */
    private static int buildOvalHead(Builder b) {
        final int rings = 42;
        final int segs = 44;
        int startV = b.vc;

        for (int r = 0; r <= rings; r++) {
            float u = (float) r / rings;
            float[] prof = sampleProfile(u);
            float y = prof[0];
            float zFront = prof[1];
            float zBack = prof[2];
            float rx = prof[3];

            float zCenter = 0.5f * (zFront + zBack);
            float rz = 0.5f * (zBack - zFront);

            for (int s = 0; s <= segs; s++) {
                float phi = (float) (2.0 * Math.PI * s / segs);
                float sinP = (float) Math.sin(phi);
                float cosP = (float) Math.cos(phi);

                // 纯净标准椭圆横截面（无任何尖下巴压缩、无五官凹凸）
                float x = rx * sinP;
                float z = zCenter - rz * cosP;
                b.addVertex(x, y, z, MAT_HEAD);
            }
        }

        int stride = segs + 1;
        for (int r = 0; r < rings; r++) {
            for (int s = 0; s < segs; s++) {
                int i0 = startV + r * stride + s;
                int i1 = i0 + 1;
                int i2 = i0 + stride;
                int i3 = i2 + 1;
                b.addTri(i0, i1, i2);
                b.addTri(i1, i3, i2);
            }
        }
        return b.vc;
    }

    /** 柔和饱满的拟物雕塑人耳（留出舒适耳甲位供 TWS 耳机自然贴合佩戴）。 */
    private static void buildEar(Builder b, float side) {
        final int rings = 14;
        final int segs = 22;
        int startV = b.vc;

        // 在 y = -0.02 处椭圆头宽约 0.55，耳朵内嵌 0.06 确保无缝融合
        final float baseX = side * 0.492f;
        final float baseY = -0.015f;
        final float baseZ = 0.045f;

        for (int r = 0; r <= rings; r++) {
            float u = (float) r / rings;
            float th = (float) (u * Math.PI);
            float sinT = (float) Math.sin(th);
            float cosT = (float) Math.cos(th);

            for (int s = 0; s <= segs; s++) {
                float phi = (float) (2.0 * Math.PI * s / segs);
                float cp = (float) Math.cos(phi); // +1 上耳廓, -1 耳垂
                float sp = (float) Math.sin(phi); // +1 后耳轮, -1 前耳屏

                float yRad = (cp >= 0f ? 0.172f : 0.148f);
                float zRad = (sp >= 0f ? 0.114f : 0.072f) * (0.90f + 0.12f * cp);

                // 外耳轮圆润微翘，中心耳甲轻微柔和内收承托 TWS 耳机
                float flare = 0.048f + 0.052f * smoothstep(-0.45f, 1.0f, sp);
                float helix = 0.016f * gauss(u, 0.48f, 0.15f) * smoothstep(-0.3f, 0.7f, sp + 0.35f * cp);
                float concha = -0.016f * smoothstep(0.62f, 1.0f, u) * (1f - 0.35f * Math.max(0f, -cp));

                float localY = yRad * sinT * cp;
                float localZ = zRad * sinT * sp;
                float tiltY = localY * 0.985f - localZ * 0.17f;
                float tiltZ = localY * 0.17f + localZ * 0.985f;

                float depthX = 0.046f * (1f - cosT) * 0.5f + flare * sinT + helix + concha;
                if (u < 0.14f) depthX *= (u / 0.14f);

                b.addVertex(baseX + side * depthX, baseY + tiltY, baseZ + tiltZ, MAT_EAR);
            }
        }

        int stride = segs + 1;
        for (int r = 0; r < rings; r++) {
            for (int s = 0; s < segs; s++) {
                int i0 = startV + r * stride + s;
                int i1 = i0 + 1;
                int i2 = i0 + stride;
                int i3 = i2 + 1;
                if (side > 0f) {
                    b.addTri(i0, i1, i2);
                    b.addTri(i1, i3, i2);
                } else {
                    b.addTri(i0, i2, i1);
                    b.addTri(i1, i2, i3);
                }
            }
        }
    }

    /**
     * 旗舰级入耳式 TWS 耳机 3D 模型（贴耳鹅卵石腔体 + 垂直利落耳柄 + 硅胶耳塞 + 金属饰环）。
     * 耳柄自然垂直向下并贴合耳廓侧缘（绝不外撇成八字），兼顾利落工业美感与自然佩戴比例。
     */
    private static void buildTwsEarbud(Builder b, float side) {
        // 耳机腔体紧密嵌入耳甲腔，避免横向突兀外凸
        final float hx = side * 0.556f;
        final float hy = -0.036f;
        final float hz = 0.022f;

        // 1) 硅胶耳塞头（向耳道内侧插入，深灰哑光材质）
        addEllipsoid(b, hx - side * 0.048f, hy + 0.004f, hz - 0.016f,
                0.050f, 0.046f, 0.046f, 10, 14, MAT_TWS_TIP);

        // 2) 紧凑贴耳声学腔体（亮面陶瓷白/银质感）
        addEllipsoid(b, hx + side * 0.008f, hy + 0.004f, hz + 0.004f,
                0.056f, 0.072f, 0.064f, 14, 18, MAT_TWS_BODY);

        // 3) 腔体外侧精致金属声学饰点
        addEllipsoid(b, hx + side * 0.052f, hy + 0.012f, hz + 0.010f,
                0.018f, 0.034f, 0.030f, 8, 14, MAT_TWS_ACCENT);

        // 4) 垂直利落耳机柄（严格垂直向下、微收贴脸颊 2°，绝不外撇八字！）
        final int stemRings = 16;
        final int stemSegs = 16;
        int startV = b.vc;

        // 垂直向下并略微朝前贴合下颌线（ax 微向内收，消除任何八字外撇）
        float ax = -side * 0.035f, ay = -0.992f, az = -0.120f;
        float al = (float) Math.sqrt(ax * ax + ay * ay + az * az);
        ax /= al; ay /= al; az /= al;

        // 构造耳柄局部正交基 (uAxis, vAxis)
        float ux = side, uy = 0f, uz = 0f;
        float dotUA = ux * ax + uy * ay + uz * az;
        ux -= dotUA * ax; uy -= dotUA * ay; uz -= dotUA * az;
        float ul = (float) Math.sqrt(ux * ux + uy * uy + uz * uz);
        ux /= ul; uy /= ul; uz /= ul;

        float vx = ay * uz - az * uy;
        float vy = az * ux - ax * uz;
        float vz = ax * uy - ay * ux;

        final float stemLen = 0.228f;
        final float sx0 = hx + side * 0.026f;
        final float sy0 = hy - 0.026f;
        final float sz0 = hz + 0.008f;

        for (int r = 0; r <= stemRings; r++) {
            float t = (float) r / stemRings;
            float dist = t * stemLen;
            float radU, radV;
            if (t < 0.08f) {
                float k = t / 0.08f;
                radU = 0.034f * (0.58f + 0.42f * (float) Math.sin(k * Math.PI * 0.5));
                radV = 0.040f * (0.58f + 0.42f * (float) Math.sin(k * Math.PI * 0.5));
            } else if (t <= 0.88f) {
                float k = (t - 0.08f) / 0.80f;
                radU = lerp(0.031f, 0.023f, k);
                radV = lerp(0.037f, 0.027f, k);
            } else {
                float k = (t - 0.88f) / 0.12f;
                float cap = (float) Math.cos(k * Math.PI * 0.5);
                radU = 0.023f * cap;
                radV = 0.027f * cap;
            }
            int m = (t >= 0.83f && t <= 0.94f) ? MAT_TWS_ACCENT : MAT_TWS_BODY;

            float cx = sx0 + ax * dist;
            float cy = sy0 + ay * dist;
            float cz = sz0 + az * dist;

            for (int s = 0; s <= stemSegs; s++) {
                float phi = (float) (2.0 * Math.PI * s / stemSegs);
                float cp = (float) Math.cos(phi);
                float sp = (float) Math.sin(phi);
                float px = cx + ux * (radU * cp) + vx * (radV * sp);
                float py = cy + uy * (radU * cp) + vy * (radV * sp);
                float pz = cz + uz * (radU * cp) + vz * (radV * sp);
                b.addVertex(px, py, pz, m);
            }
        }

        int stride = stemSegs + 1;
        for (int r = 0; r < stemRings; r++) {
            for (int s = 0; s < stemSegs; s++) {
                int i0 = startV + r * stride + s;
                int i1 = i0 + 1;
                int i2 = i0 + stride;
                int i3 = i2 + 1;
                b.addTri(i0, i2, i1);
                b.addTri(i1, i2, i3);
            }
        }
    }

    private static void addEllipsoid(Builder b, float cx, float cy, float cz,
            float rx, float ry, float rz, int rings, int segs, int mat) {
        int startV = b.vc;
        for (int r = 0; r <= rings; r++) {
            double th = Math.PI * r / rings;
            float sinT = (float) Math.sin(th);
            float cosT = (float) Math.cos(th);
            for (int s = 0; s <= segs; s++) {
                double phi = 2.0 * Math.PI * s / segs;
                float x = cx + rx * sinT * (float) Math.sin(phi);
                float y = cy + ry * cosT;
                float z = cz - rz * sinT * (float) Math.cos(phi);
                b.addVertex(x, y, z, mat);
            }
        }
        int stride = segs + 1;
        for (int r = 0; r < rings; r++) {
            for (int s = 0; s < segs; s++) {
                int i0 = startV + r * stride + s;
                int i1 = i0 + 1;
                int i2 = i0 + stride;
                int i3 = i2 + 1;
                b.addTri(i0, i1, i2);
                b.addTri(i1, i3, i2);
            }
        }
    }

    private static float[] sampleProfile(float u) {
        int n = PROFILE.length - 1;
        float f = QuatMath.clamp(u, 0f, 1f) * n;
        int i1 = Math.min((int) f, n - 1);
        float t = f - i1;
        int i0 = Math.max(i1 - 1, 0);
        int i2 = Math.min(i1 + 1, n);
        int i3 = Math.min(i1 + 2, n);
        float[] out = new float[4];
        for (int k = 0; k < 4; k++) {
            out[k] = catmullRom(PROFILE[i0][k], PROFILE[i1][k], PROFILE[i2][k], PROFILE[i3][k], t);
        }
        if (out[3] < 0f) out[3] = 0f;
        return out;
    }

    private static float catmullRom(float p0, float p1, float p2, float p3, float t) {
        float t2 = t * t, t3 = t2 * t;
        return 0.5f * ((2f * p1)
                + (-p0 + p2) * t
                + (2f * p0 - 5f * p1 + 4f * p2 - p3) * t2
                + (-p0 + 3f * p1 - 3f * p2 + p3) * t3);
    }

    private static float gauss(float x, float center, float sigma) {
        float d = (x - center) / sigma;
        return (float) Math.exp(-0.5 * d * d);
    }

    private static float smoothstep(float a, float b, float x) {
        float t = QuatMath.clamp((x - a) / (b - a), 0f, 1f);
        return t * t * (3f - 2f * t);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static final class Builder {
        float[] pos = new float[5120 * 3];
        byte[] mat = new byte[5120];
        int[] tri = new int[12288 * 3];
        int vc, tc;

        void addVertex(float x, float y, float z, int m) {
            if (vc >= mat.length) {
                int n = mat.length * 2;
                float[] np = new float[n * 3];
                System.arraycopy(pos, 0, np, 0, vc * 3);
                pos = np;
                byte[] nm = new byte[n];
                System.arraycopy(mat, 0, nm, 0, vc);
                mat = nm;
            }
            int k = vc * 3;
            pos[k] = x; pos[k + 1] = y; pos[k + 2] = z;
            mat[vc] = (byte) m;
            vc++;
        }

        void addTri(int a, int b, int c) {
            if (tc * 3 + 3 > tri.length) {
                int[] nt = new int[tri.length * 2];
                System.arraycopy(tri, 0, nt, 0, tc * 3);
                tri = nt;
            }
            int k = tc * 3;
            tri[k] = a; tri[k + 1] = b; tri[k + 2] = c;
            tc++;
        }

        HeadMesh finish(int headEndV, int smoothEndV) {
            float[] p = new float[vc * 3];
            System.arraycopy(pos, 0, p, 0, vc * 3);
            byte[] m = new byte[vc];
            System.arraycopy(mat, 0, m, 0, vc);
            int[] t = new int[tc * 3];
            System.arraycopy(tri, 0, t, 0, tc * 3);

            // 仅对头模与双耳做两轮无收缩 Taubin 平滑，TWS 耳机保持锐利精致工业轮廓
            taubinSmooth(p, t, smoothEndV, tc, headEndV, 0.32f, -0.33f, 2);

            float[] n = new float[vc * 3];
            for (int i = 0; i < tc; i++) {
                int ia = t[i * 3] * 3;
                int ib = t[i * 3 + 1] * 3;
                int ic = t[i * 3 + 2] * 3;
                float e1x = p[ib] - p[ia], e1y = p[ib + 1] - p[ia + 1], e1z = p[ib + 2] - p[ia + 2];
                float e2x = p[ic] - p[ia], e2y = p[ic + 1] - p[ia + 1], e2z = p[ic + 2] - p[ia + 2];
                float nx = e1y * e2z - e1z * e2y;
                float ny = e1z * e2x - e1x * e2z;
                float nz = e1x * e2y - e1y * e2x;
                n[ia] += nx; n[ia + 1] += ny; n[ia + 2] += nz;
                n[ib] += nx; n[ib + 1] += ny; n[ib + 2] += nz;
                n[ic] += nx; n[ic + 1] += ny; n[ic + 2] += nz;
            }
            weldSeamNormals(p, n, headEndV);
            for (int i = 0; i < vc; i++) {
                int k = i * 3;
                float len = (float) Math.sqrt(n[k] * n[k] + n[k + 1] * n[k + 1] + n[k + 2] * n[k + 2]);
                if (len > 1e-6f) {
                    float inv = 1f / len;
                    n[k] *= inv; n[k + 1] *= inv; n[k + 2] *= inv;
                } else {
                    n[k + 1] = 1f;
                }
            }
            return new HeadMesh(p, n, m, t, vc, tc);
        }

        private static void weldSeamNormals(float[] p, float[] n, int headEndV) {
            final int stride = 45;
            int rings = headEndV / stride;
            for (int r = 0; r < rings; r++) {
                int i0 = (r * stride) * 3;
                int i1 = (r * stride + 44) * 3;
                float nx = n[i0] + n[i1], ny = n[i0 + 1] + n[i1 + 1], nz = n[i0 + 2] + n[i1 + 2];
                n[i0] = n[i1] = nx;
                n[i0 + 1] = n[i1 + 1] = ny;
                n[i0 + 2] = n[i1 + 2] = nz;
                float px = 0.5f * (p[i0] + p[i1]);
                float py = 0.5f * (p[i0 + 1] + p[i1 + 1]);
                float pz = 0.5f * (p[i0 + 2] + p[i1 + 2]);
                p[i0] = p[i1] = px;
                p[i0 + 1] = p[i1 + 1] = py;
                p[i0 + 2] = p[i1 + 2] = pz;
            }
        }

        private static void taubinSmooth(float[] p, int[] t, int smoothEndV, int tc, int headEndV,
                float lambda, float mu, int iters) {
            float[] sum = new float[smoothEndV * 3];
            int[] deg = new int[smoothEndV];
            for (int it = 0; it < iters; it++) {
                laplacianStep(p, t, smoothEndV, tc, headEndV, sum, deg, lambda);
                laplacianStep(p, t, smoothEndV, tc, headEndV, sum, deg, mu);
            }
        }

        private static void laplacianStep(float[] p, int[] t, int smoothEndV, int tc, int headEndV,
                float[] sum, int[] deg, float factor) {
            java.util.Arrays.fill(sum, 0f);
            java.util.Arrays.fill(deg, 0);
            for (int i = 0; i < tc; i++) {
                int a = t[i * 3], b = t[i * 3 + 1], c = t[i * 3 + 2];
                if (a >= smoothEndV || b >= smoothEndV || c >= smoothEndV) continue;
                accumEdge(p, sum, deg, a, b);
                accumEdge(p, sum, deg, b, c);
                accumEdge(p, sum, deg, c, a);
            }
            for (int i = 0; i < smoothEndV; i++) {
                if (deg[i] == 0) continue;
                int k = i * 3;
                float inv = 1f / deg[i];
                p[k]     += factor * (sum[k] * inv - p[k]);
                p[k + 1] += factor * (sum[k + 1] * inv - p[k + 1]);
                p[k + 2] += factor * (sum[k + 2] * inv - p[k + 2]);
            }
            final int stride = 45;
            int rings = headEndV / stride;
            for (int r = 0; r < rings; r++) {
                int i0 = (r * stride) * 3;
                int i1 = (r * stride + 44) * 3;
                p[i0] = p[i1] = 0.5f * (p[i0] + p[i1]);
                p[i0 + 1] = p[i1 + 1] = 0.5f * (p[i0 + 1] + p[i1 + 1]);
                p[i0 + 2] = p[i1 + 2] = 0.5f * (p[i0 + 2] + p[i1 + 2]);
            }
        }

        private static void accumEdge(float[] p, float[] sum, int[] deg, int a, int b) {
            int ka = a * 3, kb = b * 3;
            sum[ka] += p[kb]; sum[ka + 1] += p[kb + 1]; sum[ka + 2] += p[kb + 2]; deg[a]++;
            sum[kb] += p[ka]; sum[kb + 1] += p[ka + 1]; sum[kb + 2] += p[ka + 2]; deg[b]++;
        }
    }
}
