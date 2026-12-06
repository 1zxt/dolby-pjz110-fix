package org.lunaris.dolby.info;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Root 侧空间音频原生 Binder 桥（打包在 quiet.dex 中，由 audioinfo 在用户进入头部追踪页时按需拉起）：
 * - 注册 ISpatializerHeadToSoundStagePoseCallback，以 60Hz 零延迟直读系统真实 HeadToStage 姿态（天然同步系统自动回正）
 * - 接收 App 指令：
 *     R               -> 调用 recenterHeadTracker()，同步归正耳机真实声场
 *     G rx ry rz      -> 调用 setSpatializerGlobalTransform([0,0,0,rx,ry,rz])，实时驱动耳机听感旋转
 *     C               -> 清零 GlobalTransform，瞬间恢复原声场
 *     Q               -> 优雅退出
 * - 无论正常退出、socket 断开（App 切后台/杀进程）还是收到 SIGTERM，均保证自动清零 GlobalTransform 并注销回调
 */
public final class SpatialBridge {
    private static final String CB_DESC = "android.media.ISpatializerHeadToSoundStagePoseCallback";
    private static final float[] ZERO_TRANSFORM = new float[] { 0f, 0f, 0f, 0f, 0f, 0f };

    private static volatile Object audioSvc;
    private static volatile Method mSetGlobalTransform;
    private static volatile Method mUnregisterCb;
    private static volatile Object registeredCb;
    private static volatile boolean transformDirty = false;
    private static volatile boolean cleaned = false;

    private static synchronized void cleanup() {
        if (cleaned) return;
        cleaned = true;
        Object svc = audioSvc;
        if (svc != null && transformDirty && mSetGlobalTransform != null) {
            try {
                mSetGlobalTransform.invoke(svc, (Object) ZERO_TRANSFORM);
            } catch (Throwable ignored) {
            }
            transformDirty = false;
        }
        if (svc != null && registeredCb != null && mUnregisterCb != null) {
            try {
                mUnregisterCb.invoke(svc, registeredCb);
            } catch (Throwable ignored) {
            }
            registeredCb = null;
        }
    }

    public static void main(String[] args) {
        Runtime.getRuntime().addShutdownHook(new Thread(SpatialBridge::cleanup, "spatial-cleanup"));
        final OutputStream out = System.out;
        final Object writeLock = new Object();

        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder b = (IBinder) sm.getMethod("getService", String.class).invoke(null, "audio");
            if (b == null) {
                writeLine(out, writeLock, "ERR no_audio_service\n");
                return;
            }
            Class<?> stub = Class.forName("android.media.IAudioService$Stub");
            Object svc = stub.getMethod("asInterface", IBinder.class).invoke(null, b);
            audioSvc = svc;

            Method mRecenter = findMethod(svc, "recenterHeadTracker", 0);
            mSetGlobalTransform = findMethod(svc, "setSpatializerGlobalTransform", 1);
            Method mRegCb = findMethod(svc, "registerHeadToSoundstagePoseCallback", 1);
            mUnregisterCb = findMethod(svc, "unregisterHeadToSoundstagePoseCallback", 1);

            if (mRegCb != null) {
                Binder rawCb = new Binder() {
                    @Override
                    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
                        if (code == IBinder.FIRST_CALL_TRANSACTION) {
                            data.enforceInterface(CB_DESC);
                            float[] pose = data.createFloatArray();
                            if (pose != null && pose.length >= 6) {
                                String line = String.format(Locale.ROOT, "P %.5f %.5f %.5f\n",
                                        pose[3], pose[4], pose[5]);
                                writeLine(out, writeLock, line);
                            }
                            return true;
                        }
                        return false;
                    }
                };
                Class<?> cbStub = Class.forName(CB_DESC + "$Stub");
                Object cbProxy = cbStub.getMethod("asInterface", IBinder.class).invoke(null, rawCb);
                mRegCb.invoke(svc, cbProxy);
                registeredCb = cbProxy;
            }

            writeLine(out, writeLock, "OK\n");

            BufferedReader br = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.US_ASCII));
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                char cmd = line.charAt(0);
                if (cmd == 'Q') {
                    break;
                } else if (cmd == 'R') {
                    if (mRecenter != null) {
                        try { mRecenter.invoke(svc); } catch (Throwable ignored) {}
                    }
                } else if (cmd == 'C') {
                    if (mSetGlobalTransform != null && transformDirty) {
                        try { mSetGlobalTransform.invoke(svc, (Object) ZERO_TRANSFORM); } catch (Throwable ignored) {}
                        transformDirty = false;
                    }
                } else if (cmd == 'G' && mSetGlobalTransform != null) {
                    String[] p = line.split("\\s+");
                    if (p.length >= 4) {
                        try {
                            float rx = clampRad(Float.parseFloat(p[1]));
                            float ry = clampRad(Float.parseFloat(p[2]));
                            float rz = clampRad(Float.parseFloat(p[3]));
                            float[] vec = new float[] { 0f, 0f, 0f, rx, ry, rz };
                            mSetGlobalTransform.invoke(svc, (Object) vec);
                            transformDirty = (rx != 0f || ry != 0f || rz != 0f);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        } catch (Throwable t) {
            writeLine(out, writeLock, "ERR " + t.getClass().getSimpleName() + "\n");
        } finally {
            cleanup();
        }
    }

    private static float clampRad(float v) {
        if (Float.isNaN(v) || Float.isInfinite(v)) return 0f;
        float lim = (float) Math.PI;
        return v < -lim ? -lim : Math.min(v, lim);
    }

    private static void writeLine(OutputStream out, Object lock, String s) {
        synchronized (lock) {
            try {
                out.write(s.getBytes(StandardCharsets.US_ASCII));
                out.flush();
            } catch (Throwable ignored) {
            }
        }
    }

    private static Method findMethod(Object obj, String name, int arity) {
        for (Method m : obj.getClass().getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == arity) return m;
        }
        return null;
    }
}
