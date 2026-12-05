package org.lunaris.dolby.info;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.MediaDataSource;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.system.Os;
import android.util.Log;
import java.io.FileDescriptor;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.lunaris.dolby.R;
import org.lunaris.dolby.service.DolbyEffectService;
import org.lunaris.dolby.service.DolbyStateStore;
import org.lunaris.dolby.ui.DolbyActivity;

/** 播放时在通知栏显示当前音频信息。只在开关打开、有声音在放、屏幕亮着时才去查。 */
public final class AudioInfo {
    private static final String TAG = "DolbyAudioInfo";
    private static final String PREF = "audio_info_notification";
    private static final String PREF_ASKED = "audio_info_asked";
    private static final String PREF_QUIET = "audio_info_keepalive_hidden";
    private static final String CHANNEL = "dolby_audio_info";
    private static final int ID = 3702;
    private static final long TICK = 5000;          // 亮屏时多久看一次
    private static final long TIMEOUT = 25000;      // 本程序意外退出时，通知多久后自己消失
    private static final long QUIET = 2500;         // 停止多久后收起通知，避免切歌时闪

    private static volatile AudioInfo running;

    public static boolean isEnabled(Context c) {
        return prefs(c).getBoolean(PREF, false);
    }

    private static SharedPreferences prefs(Context c) {
        return DolbyStateStore.INSTANCE.preferences(c);
    }

    /** 开关被点了一下。 */
    public static void setEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean(PREF, on).apply();
        if (on && !canNotify(c)) requestPermission(c);
        if (on) start(c);
        else stop();
        // 让后台服务按新的开关决定要不要留在前台
        DolbyEffectService.Companion.ensureRunning(c.getApplicationContext(), "audio-info", false);
    }

    public static boolean canNotify(Context c) {
        return c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                && c.getSystemService(NotificationManager.class).areNotificationsEnabled();
    }

    /** 第一次弹系统的询问框；已经问过还没允许，就打开系统的通知设置。 */
    private static void requestPermission(Context c) {
        Context a = c;
        while (!(a instanceof Activity) && a instanceof ContextWrapper) a = ((ContextWrapper) a).getBaseContext();
        try {
            if (a instanceof Activity && !prefs(c).getBoolean(PREF_ASKED, false)) {
                prefs(c).edit().putBoolean(PREF_ASKED, true).apply();
                ((Activity) a).requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, ID);
            } else {
                c.startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, c.getPackageName()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "request permission", e);
        }
    }

    /** 后台服务启动时调用。 */
    public static void start(Context c) {
        if (!isEnabled(c)) return;
        synchronized (AudioInfo.class) {
            if (running != null) return;
            AudioInfo a = new AudioInfo(c.getApplicationContext());
            try {
                a.open();
                running = a;
            } catch (RuntimeException e) {
                // 这个功能出错不能连累杜比后台服务
                Log.e(TAG, "start", e);
            }
        }
    }

    public static void stop() {
        synchronized (AudioInfo.class) {
            if (running != null) running.close();
            running = null;
        }
    }

    /** 从系统的通知询问框或设置回来时调用。 */
    public static void resumed() {
        synchronized (AudioInfo.class) {
            if (running != null) {
                running.h.post(running::hideKeepAlive);
                running.kick(300);
            }
        }
    }

    /** 杜比关着但本功能开着时，后台服务也要留在前台。 */
    public static boolean keep(Context c, boolean dolbyOn) {
        return dolbyOn || isEnabled(c);
    }

    private final Context ctx;
    private final AudioManager audio;
    private final NotificationManager nm;
    private final PowerManager power;
    private final HandlerThread thread = new HandlerThread("dolby-audio-info");
    private Handler h;
    private boolean closed, playing, shown;
    private long quietSince;
    private String lastKey, lastText;
    private long detailAt, btAt, btDevice, shownAt, failures, quietTries;
    private String codec, bt, appName;
    private AudioText.Source source, remote;
    private AudioFiles.Entry file;
    private List<AudioFiles.Entry> files = new ArrayList<>();

    private AudioInfo(Context c) {
        ctx = c;
        audio = c.getSystemService(AudioManager.class);
        nm = c.getSystemService(NotificationManager.class);
        power = c.getSystemService(PowerManager.class);
    }

    private final AudioManager.AudioPlaybackCallback playback = new AudioManager.AudioPlaybackCallback() {
        @Override public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
            update(configs);
        }
    };

    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { kick(0); }
    };

    private final Runnable tick = this::run;

    private void open() {
        NotificationChannel ch = new NotificationChannel(CHANNEL, zh() ? "当前音频信息" : "Current audio info", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        ch.setSound(null, null);
        ch.enableVibration(false);
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ch);
        thread.start();
        h = new Handler(thread.getLooper());
        audio.registerAudioPlaybackCallback(playback, h);
        ctx.registerReceiver(screen, new IntentFilter(Intent.ACTION_SCREEN_ON), null, h, Context.RECEIVER_NOT_EXPORTED);
        h.post(() -> update(audio.getActivePlaybackConfigurations()));
        Log.d(TAG, "started");
    }

    private void close() {
        closed = true;
        audio.unregisterAudioPlaybackCallback(playback);
        try { ctx.unregisterReceiver(screen); } catch (RuntimeException ignored) { }
        h.removeCallbacksAndMessages(null);
        h.post(() -> { nm.cancel(ID); thread.quitSafely(); });
        Log.d(TAG, "stopped");
    }

    private void update(List<AudioPlaybackConfiguration> configs) {
        boolean now = false;
        for (AudioPlaybackConfiguration c : configs) {
            int u = c.getAudioAttributes().getUsage();
            if (u == AudioAttributes.USAGE_MEDIA || u == AudioAttributes.USAGE_GAME || u == AudioAttributes.USAGE_UNKNOWN) now = true;
        }
        if (now) {
            quietSince = 0;
            playing = true;
            lastKey = null;         // 换了播放，重新查细节
            kick(300);
        } else if (playing) {
            if (quietSince == 0) quietSince = SystemClock.elapsedRealtime();
            kick(QUIET);
        }
    }

    private void kick(long delay) {
        if (closed) return;
        h.removeCallbacks(tick);
        h.postDelayed(tick, delay);
    }

    private void run() {
        if (closed) return;
        if (quietSince != 0) {
            if (SystemClock.elapsedRealtime() - quietSince >= QUIET - 50) {
                playing = false;
                hide();
                return;
            }
            kick(QUIET);
            return;
        }
        if (!playing) return;
        // 灭屏时不查、也不定时唤醒；亮屏的广播会再叫一次
        if (!power.isInteractive()) { hide(); return; }
        try {
            refresh();
        } catch (Throwable e) {
            Log.w(TAG, "refresh: " + e);
            problem();
        }
        kick(TICK);
    }

    private void hide() {
        if (shown) nm.cancel(ID);
        shown = false;
        lastText = null;
    }

    private void refresh() throws Exception {
        if (!canNotify(ctx)) return;
        AudioDump.Playing p = AudioDump.main(AudioDump.parse(InfoClient.ask("flinger").text));
        if (p == null) { hide(); return; }
        String key = p.pid + "/" + p.session + "/" + p.format + "/" + p.mask + "/" + p.rate + "/" + p.devices + "/" + p.threadType;
        long now = SystemClock.elapsedRealtime();
        if (!key.equals(lastKey) || now - detailAt > 15000) {
            List<String> names = AudioDump.codecs(InfoClient.ask("codecs").text, p.pid);
            codec = names.isEmpty() ? null : names.get(names.size() - 1);   // 有好几个时，刚建的在后面
            remote = AudioDump.extractor(InfoClient.ask("extractor").text, p.pid);
            appName = app(p.uid);
            lastKey = key;
            detailAt = now;
        }
        if (!AudioNames.bluetooth(p.devices)) bt = null;
        else if (btDevice != p.devices || now - btAt > 60000) {
            bt = AudioDump.bluetooth(InfoClient.ask("bluetooth").text);
            btAt = now;
        }
        btDevice = p.devices;
        findFile(p);
        boolean dolby = DolbyStateStore.INSTANCE.isEnabled(ctx);
        show(AudioText.of(p, codec, source != null ? source : remote, device(p.devices), bt, spat(), dolby, appName));
        failures = 0;
        hideKeepAlive();
    }

    /** 看播放的应用开着哪个音频文件，读它的格式；同一个文件只读一次。 */
    private void findFile(AudioDump.Playing p) throws IOException {
        List<AudioFiles.Entry> now = AudioFiles.parse(InfoClient.ask("files " + p.pid).text);
        AudioFiles.Entry e = AudioFiles.pick(now, files, file, p.pid);
        files = now;
        if (e == null) {
            source = null;
            file = null;
        } else if (file == null || file.inode != e.inode || file.size != e.size) {
            file = e;
            source = null;
            InfoClient.Answer a = InfoClient.ask("open " + e.pid + " " + e.fd + " " + e.inode);
            try {
                if (a.file != null) source = read(a.file, e.size);
            } finally {
                InfoClient.close(a.file);
            }
        }
    }

    private static MediaDataSource data(FileDescriptor fd, long size) {
        return new MediaDataSource() {
            @Override public int readAt(long pos, byte[] buf, int off, int len) throws IOException {
                if (len == 0) return 0;
                try {
                    int n = Os.pread(fd, buf, off, len, pos);
                    return n <= 0 ? -1 : n;
                } catch (android.system.ErrnoException e) {
                    throw new IOException(e);
                }
            }
            @Override public long getSize() { return size; }
            @Override public void close() { }
        };
    }

    private static AudioText.Source read(FileDescriptor fd, long size) {
        AudioText.Source s = new AudioText.Source();
        long us = 0;
        boolean video = false;
        MediaExtractor x = new MediaExtractor();
        try {
            x.setDataSource(data(fd, size));
            for (int i = 0; i < x.getTrackCount(); i++) {
                MediaFormat f = x.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime == null) continue;
                if (mime.startsWith("video/")) video = true;
                if (!mime.startsWith("audio/") || s.kind != null) continue;
                s.kind = AudioNames.mimeKind(mime);
                s.channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0);
                s.rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0);
                s.bits = f.getInteger("bits-per-sample", 0);
                if (s.bits <= 0) s.bits = pcmBits(f.getInteger(MediaFormat.KEY_PCM_ENCODING, 0));
                s.bitrate = f.getInteger(MediaFormat.KEY_BIT_RATE, 0);
                us = f.getLong(MediaFormat.KEY_DURATION, 0);
            }
        } catch (Exception e) {
            Log.d(TAG, "extractor: " + e);
        } finally {
            x.release();
        }
        if (!video) {
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try {
                r.setDataSource(data(fd, size));
                if (s.bits <= 0) s.bits = num(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE));
                if (s.rate <= 0) s.rate = num(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE));
                if (s.bitrate <= 0) s.bitrate = num(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE));
                if (us <= 0) us = num(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)) * 1000L;
                if (s.kind == null) s.kind = AudioNames.mimeKind(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE));
            } catch (Exception e) {
                Log.d(TAG, "retriever: " + e);
            } finally {
                try { r.release(); } catch (Exception ignored) { }
            }
            // 有视频的文件不能拿整个文件大小来算
            if (s.bitrate <= 0 && us > 0 && size > 0) {
                s.bitrate = size * 8000000L / us;
                s.average = true;
            }
        }
        return s.kind == null && s.bitrate <= 0 ? null : s;
    }

    private static int pcmBits(int encoding) {
        switch (encoding) {
            case 2: return 16;
            case 3: return 8;
            case 4: case 22: return 32;
            case 21: return 24;
            default: return 0;
        }
    }

    private static int num(String v) {
        try { return v == null ? 0 : Integer.parseInt(v.trim()); } catch (NumberFormatException e) { return 0; }
    }

    private String device(long d) {
        Object[] known = AudioNames.device(d);
        if (known == null) {
            // 同时往几个设备出声
            StringBuilder b = new StringBuilder();
            for (long bit = 1; bit <= 0x8000000L; bit <<= 1) {
                if ((d & bit) == 0 || AudioNames.device(bit) == null) continue;
                if (b.length() > 0) b.append(" + ");
                b.append(device(bit));
            }
            return b.length() > 0 ? b.toString() : "未知设备";
        }
        int type = (Integer) known[0];
        if (type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) return (String) known[1];
        for (AudioDeviceInfo i : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (i.getType() != type) continue;
            CharSequence n = i.getProductName();
            if (n != null && n.length() > 0 && !n.toString().equals(android.os.Build.MODEL)) return n.toString();
        }
        return (String) known[1];
    }

    private String app(int uid) {
        PackageManager pm = ctx.getPackageManager();
        String[] names = pm.getPackagesForUid(uid);
        if (names == null || names.length == 0) return null;
        try {
            return pm.getApplicationLabel(pm.getApplicationInfo(names[0], 0)).toString();
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    private static String spat() {
        try {
            return (String) Class.forName("android.os.SystemProperties").getMethod("get", String.class).invoke(null, "debug.mio.dolby.spat");
        } catch (ReflectiveOperationException e) {
            return "";
        }
    }

    /** 打开通知权限后，原来看不见的“杜比后台服务”通知会冒出来，请小程序把它关掉。只做一次。 */
    private void hideKeepAlive() {
        if (quietTries >= 3 || !canNotify(ctx) || prefs(ctx).getBoolean(PREF_QUIET, false)) return;
        quietTries++;
        try {
            if (InfoClient.ask("quiet").text.startsWith("ok")) prefs(ctx).edit().putBoolean(PREF_QUIET, true).apply();
        } catch (IOException e) {
            Log.w(TAG, "quiet: " + e);
        }
    }

    private void problem() {
        if (++failures < 2) return;      // 偶尔一次不算
        AudioText t = new AudioText();
        t.title = "读不到当前音频信息";
        t.summary = "模块的后台小程序没有回应";
        t.lines.add("请在 KernelSU 里点这个模块的“操作”，看“音频信息”一行。");
        show(t);
    }

    private void show(AudioText t) {
        long now = SystemClock.elapsedRealtime();
        String all = t.title + "\n" + t.summary + "\n" + String.join("\n", t.lines);
        // 内容没变也要隔一会儿再发一次，好把“自动消失”的时间往后推
        if (shown && all.equals(lastText) && now - shownAt < TIMEOUT / 2) return;
        lastText = all;
        PendingIntent pi = PendingIntent.getActivity(ctx, ID, new Intent(ctx, DolbyActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        nm.notify(ID, new Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(Icon.createWithResource(ctx, R.drawable.ic_dolby_qs))
                .setContentTitle(t.title)
                .setContentText(t.summary)
                .setStyle(new Notification.BigTextStyle().bigText(String.join("\n", t.lines)))
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_STATUS)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setTimeoutAfter(TIMEOUT)
                .build());
        shown = true;
        shownAt = now;
    }

    static boolean zh() {
        return "zh".equals(java.util.Locale.getDefault().getLanguage());
    }
}
