package org.lunaris.dolby.info;

import android.app.NotificationChannel;
import android.os.IBinder;

/**
 * 由模块的后台小程序用 root 运行：把“杜比后台服务”这个通知类别关掉。
 * 必须记成“用户关的”，否则系统会因为前台服务把它重新打开。想要它时可以在系统的通知设置里打开。
 */
public final class QuietChannel {
    public static void main(String[] args) throws Exception {
        String pkg = "org.lunaris.dolby";
        int uid = Integer.parseInt(args[0]);
        IBinder b = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "notification");
        Object nm = Class.forName("android.app.INotificationManager$Stub").getMethod("asInterface", IBinder.class).invoke(null, b);
        Class<?> c = Class.forName("android.app.INotificationManager");
        NotificationChannel ch = (NotificationChannel) c.getMethod("getNotificationChannelForPackage", String.class, int.class, String.class, String.class, boolean.class)
                .invoke(nm, pkg, uid, "dolby_keepalive", null, false);
        if (ch == null) { System.out.println("none"); return; }
        if (ch.getImportance() != 0) {
            NotificationChannel.class.getMethod("lockFields", int.class).invoke(ch, 4);
            NotificationChannel.class.getMethod("setUserVisibleTaskShown", boolean.class).invoke(ch, true);
            ch.setImportance(0);
            c.getMethod("updateNotificationChannelForPackage", String.class, int.class, NotificationChannel.class).invoke(nm, pkg, uid, ch);
        }
        System.out.println("ok");
        System.exit(0);
    }
}
